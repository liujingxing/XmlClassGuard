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

def scan(gradle, variant)
  task = ":second:findDuplicateFile#{variant}"
  output, status = Open3.capture2e(*gradle, task)
  raise "#{task} failed\n#{output}" unless status.success?
  output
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
          }
          buildFeatures.aidl = true
      }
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
  output = scan(gradle, 'StandardPlayStoreDebug')
  header = '发现相同名字的类:'
  lines = output.lines.map(&:rstrip)
  raise "Missing duplicate report\n#{output}" unless lines.include?(header)
  report = lines.drop(lines.index(header) + 1).take_while { |line| line.start_with?('  ') }
  expected = {
    'Book' => { 'reader.Book' => app_types, 'catalog.Book' => lib_types },
    'Badge' => { 'reader.Badge' => app_types, 'catalog.Badge' => lib_types },
    'Remote' => { 'rpc.Remote' => api, 'catalog.Remote' => lib_types }
  }
  actual = {}
  group = nil
  report.each do |line|
    if (heading = line.match(/^  (\w+):$/))
      group = heading[1]
      raise "Repeated group #{group}" if actual.key?(group)
      actual[group] = {}
    elsif group && (entry = line.match(/^    (\S+)\s+—\s+(.+)$/))
      name, path = entry.captures
      raise "Repeated entry #{name}" if actual[group].key?(name)
      actual[group][name] = path.tr('\\', '/')
    else
      raise "Unexpected duplicate report line: #{line}"
    end
  end
  raise "Incorrect duplicate groups: #{actual.inspect}" unless actual == expected
  raise 'Unselected channel dependency scanned' if scan(gradle, 'StandardAppGalleryDebug').include?(header)
  raise 'Scanning modified project files' unless source_snapshot(dir) == before
  puts 'PASS duplicate groups, variant source sets and dependencies, read-only execution'
end
