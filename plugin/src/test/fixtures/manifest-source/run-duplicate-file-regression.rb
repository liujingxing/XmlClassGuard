require 'fileutils'
require 'open3'
require 'tmpdir'

repo = File.expand_path('../../../../..', __dir__)
jar = File.join(repo, 'plugin/build/libs/plugin.jar')
raise 'Run :plugin:jar first' unless File.file?(jar)

def write_file(dir, path, text)
  file = File.join(dir, path)
  FileUtils.mkdir_p(File.dirname(file))
  File.write(file, text)
end

def source_snapshot(dir)
  Dir.glob('**/*', File::FNM_DOTMATCH, base: dir).filter_map do |path|
    next unless (path.split('/') & %w[build .gradle .kotlin]).empty?
    file = File.join(dir, path)
    [path, File.binread(file)] if File.file?(file)
  end.to_h
end

def parse_groups(lines)
  groups = {}
  group = nil
  lines.each do |line|
    if (heading = line.match(/^  (\w+):$/))
      group = heading[1]
      raise "Repeated group #{group}" if groups.key?(group)
      groups[group] = {}
    elsif group && (entry = line.match(/^    (\S+)\s+—\s+(.+)$/))
      name, path = entry.captures
      raise "Repeated entry #{name}" if groups[group].key?(name)
      groups[group][name] = path.tr('\\', '/')
    else
      raise "Unexpected duplicate report line: #{line}"
    end
  end
  groups
end

def verify_scan(gradle, tasks, expected)
  tasks = Array(tasks)
  output, status = Open3.capture2e(*gradle, *tasks)
  raise "#{tasks.join(' ')} failed\n#{output}" unless status.success?
  reports = {}
  lines = output.lines.map(&:rstrip)
  lines.each_with_index do |line, i|
    heading = line.match(/^变体 (\S+):$/)
    next unless heading
    variant = heading[1]
    raise "Repeated report for #{variant}" if reports.key?(variant)
    case lines[i + 1]
    when '未发现相同名字的类。'
      reports[variant] = {}
    when '发现相同名字的类:'
      reports[variant] = parse_groups(lines.drop(i + 2).take_while { |entry| entry.start_with?('  ') })
      raise "Missing groups for #{variant}" if reports[variant].empty?
    else
      raise "Missing scan result for #{variant}\n#{output}"
    end
  end
  raise "Incorrect reports for #{tasks.join(' ')}: #{reports.inspect}\n#{output}" unless reports == expected
end

Dir.mktmpdir('xmlguard-duplicate-') do |dir|
  %w[settings.gradle build.gradle first lib second].each { |path| FileUtils.cp_r(File.join(__dir__, path), dir) }
  File.open(File.join(dir, 'second/build.gradle'), 'a') do |file|
    file.puts <<~GRADLE
      android {
          flavorDimensions += ['edition', 'channel']
          productFlavors {
              standard { dimension 'edition' }
              playStore { dimension 'channel' }
              appGallery { dimension 'channel' }
              hidden { dimension 'channel' }
          }
          buildFeatures.aidl = true
      }
      androidComponents.beforeVariants(androidComponents.selector().withName('standardHiddenDebug')) { it.enable = false }
      dependencies { playStoreImplementation projects.lib }
    GRADLE
  end
  File.open(File.join(dir, 'lib/build.gradle'), 'a') do |file|
    file.puts <<~GRADLE
      android {
          flavorDimensions += ['channel']
          productFlavors { playStore { dimension 'channel' } }
      }
    GRADLE
  end
  app_types = 'second/src/standardPlayStoreDebug/kotlin/reader/Models.kt'
  lib_types = 'lib/src/playStoreDebug/java/catalog/Types.java'
  api = 'second/src/main/aidl/rpc/Remote.aidl'
  release_types = 'second/src/standardPlayStoreRelease/kotlin/reader/ReleaseTypes.kt'
  lib_release_types = 'lib/src/playStoreRelease/java/catalog/ReleaseTypes.java'
  gallery_ticket = 'second/src/standardAppGalleryRelease/kotlin/gallery/store/Ticket.kt'
  gallery_pass = 'second/src/standardAppGalleryRelease/java/gallery/pass/Ticket.java'
  write_file(dir, app_types, <<~KOTLIN)
    package reader
    class Book
    object Badge
    // class Ghost
    /* nested /* comment */ class Ghost */
    val example = """class Ghost"""
    class Holder { class Ghost }
  KOTLIN
  write_file(dir, lib_types, <<~JAVA)
    package catalog;
    class Book {}
    interface Badge {}
    interface Remote {}
    class Ghost {}
  JAVA
  write_file(dir, api, "package rpc;\ninterface Remote {}\n")
  write_file(dir, 'second/src/standardAppGalleryDebug/kotlin/other/Book.kt', "package other\nclass Book\n")
  write_file(dir, release_types, "package reader\nclass Ticket\n")
  write_file(dir, lib_release_types, "package catalog;\nclass Ticket {}\n")
  write_file(dir, gallery_ticket, "package gallery.store\nclass Ticket\n")
  write_file(dir, gallery_pass, "package gallery.pass;\nclass Ticket {}\n")
  %w[playStore appGallery].each do |channel|
    write_file(dir, "second/src/#{channel}/kotlin/#{channel}/Channel.kt", "package #{channel}\nclass ChannelOnly\n")
  end
  write_file(dir, 'second/src/main/java/rpc/ParcelData.java', <<~JAVA)
    package rpc;
    public class ParcelData implements android.os.Parcelable {
        public int describeContents() { return 0; }
        public void writeToParcel(android.os.Parcel destination, int flags) {}
        public static final Creator<ParcelData> CREATOR = new Creator<ParcelData>() {
            public ParcelData createFromParcel(android.os.Parcel in) { return new ParcelData(); }
            public ParcelData[] newArray(int size) { return new ParcelData[size]; }
        };
    }
  JAVA
  write_file(dir, 'second/src/main/aidl/rpc/ParcelData.aidl', "package rpc;\nparcelable ParcelData;\n")
  %w[second lib].each do |project|
    write_file(dir, "#{project}/src/main/java/notes.txt", "package #{project};\nclass Noise {}\n")
  end

  before = source_snapshot(dir)
  gradle = [File.join(repo, 'gradlew'), '-p', dir, "-PguardPluginJar=#{jar}", '--offline', '--console=plain']
  play_debug = {
    'Book' => { 'reader.Book' => app_types, 'catalog.Book' => lib_types },
    'Badge' => { 'reader.Badge' => app_types, 'catalog.Badge' => lib_types },
    'Remote' => { 'rpc.Remote' => api, 'catalog.Remote' => lib_types }
  }
  play_release = { 'Ticket' => { 'reader.Ticket' => release_types, 'catalog.Ticket' => lib_release_types } }
  gallery_release = { 'Ticket' => { 'gallery.store.Ticket' => gallery_ticket, 'gallery.pass.Ticket' => gallery_pass } }
  release_reports = { 'standardPlayStoreRelease' => play_release, 'standardAppGalleryRelease' => gallery_release,
    'standardHiddenRelease' => {} }
  verify_scan(gradle, ':second:findDuplicateFileStandardPlayStoreDebug', 'standardPlayStoreDebug' => play_debug)
  verify_scan(gradle, ':second:findDuplicateFileStandardAppGalleryDebug', 'standardAppGalleryDebug' => {})
  verify_scan(gradle, ':second:findDuplicateFileDebug', 'standardPlayStoreDebug' => play_debug, 'standardAppGalleryDebug' => {})
  verify_scan(gradle, ':second:findDuplicateFileRelease', release_reports)
  verify_scan(gradle, %w[:second:findDuplicateFileRelease :second:findDuplicateFileStandardAppGalleryRelease], release_reports)
  verify_scan(gradle, ':first:findDuplicateFileDebug', 'debug' => {})
  raise 'Scanning modified project files' unless source_snapshot(dir) == before
  puts 'PASS independent build-type reports, single variants, unflavored project and read-only scanning'
end
