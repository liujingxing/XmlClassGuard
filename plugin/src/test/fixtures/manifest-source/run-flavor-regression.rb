require 'fileutils'
require 'open3'
require 'tmpdir'

repo = File.expand_path('../../../../..', __dir__)
jar = File.join(repo, 'plugin/build/libs/plugin.jar')
raise 'Run :plugin:jar first' unless File.file?(jar)

classes = {
  'main' => 'fixture.shared.CommonView',
  'debug' => 'fixture.debug.DebugView',
  'release' => 'fixture.release.ReleaseView',
  'playStore' => 'fixture.channel.StoreView',
  'appGallery' => 'fixture.channel.StoreView',
  'hidden' => 'fixture.hidden.HiddenView',
  'standardPlayStore' => 'fixture.combined.CombinedView',
  'standardPlayStoreDebug' => 'fixture.play.PlayDebugView',
  'standardAppGalleryDebug' => 'fixture.gallery.GalleryDebugView',
  'standardHiddenDebug' => 'fixture.disabled.DisabledView'
}
activities = {
  'standardPlayStoreDebug' => 'fixture.second.launch.EntryActivity',
  'release' => 'fixture.second.release.ReleaseActivity'
}

def write_file(path, text)
  FileUtils.mkdir_p(File.dirname(path))
  File.write(path, text)
end

def write_activity(root, manifest, name, manifest_name)
  write_file(manifest, <<~XML)
    <manifest xmlns:android="http://schemas.android.com/apk/res/android">
      <application><activity android:name="#{manifest_name}"/></application>
    </manifest>
  XML
  package, _, simple = name.rpartition('.')
  write_file(File.join(root, 'java', name.tr('.', '/') + '.java'),
    "package #{package};\npublic class #{simple} extends android.app.Activity {}\n")
end

def make_project(dir, classes, activities, guard)
  %w[settings.gradle build.gradle first lib second].each { |path| FileUtils.cp_r(File.join(__dir__, path), dir) }
  app = File.join(dir, 'second')
  build = File.join(app, 'build.gradle')
  File.write(build, File.read(build).sub('fixture.${project.name}', 'fixture.second'))
  packages = classes.values.map { |name| name.rpartition('.').first } + %w[fixture.second fixture.rpc fixture.library]
  move = packages.uniq.map { |package| "'#{package}': '#{package.sub('fixture.', 'moved.')}'" }
  File.open(build, 'a') do |file|
    file.puts <<~GRADLE
      android {
          defaultConfig { applicationId = "fixture.installed" }
          lint.checkReleaseBuilds = false
          buildFeatures.aidl = #{guard == 'moveDir'}
          flavorDimensions += ['edition', 'channel']
          productFlavors {
              standard { dimension 'edition' }
              playStore { dimension 'channel' }
              appGallery { dimension 'channel' }
              hidden { dimension 'channel' }
          }
      }
      androidComponents.beforeVariants(androidComponents.selector().withName('standardHiddenDebug')) { it.enable = false }
      dependencies { hiddenImplementation projects.lib }
      xmlClassGuard {
          moveDir = [#{move.join(', ')}]
          packageChange = [
              'fixture.second': 'updated.app',
              'fixture.library': 'updated.lib',
              'fixture.unrelated': 'updated.unrelated'
          ]
      }
    GRADLE
  end
  classes.each do |source_set, name|
    root = File.join(app, 'src', source_set)
    package, _, simple = name.rpartition('.')
    write_file(File.join(root, 'java', name.tr('.', '/') + '.java'), <<~JAVA)
      package #{package};
      public class #{simple} extends android.view.View {
          #{classes.fetch('main')} shared;
          int layout = fixture.second.R.layout.views;
          public #{simple}(android.content.Context context) { super(context); }
      }
    JAVA
    context = guard == 'packageChange' ? 'tools:context=".Screen"' : ''
    write_file(File.join(root, 'res/layout/views.xml'), <<~XML)
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          xmlns:tools="http://schemas.android.com/tools" #{context}>
        <#{name} android:id="@+id/local_view"/>
        <#{classes.fetch('main')} android:id="@+id/shared_view"/>
      </LinearLayout>
    XML
    if guard == 'moveDir'
      interface = "I#{source_set.capitalize}Service"
      write_file(File.join(root, "aidl/fixture/rpc/#{interface}.aidl"), "package fixture.rpc;\ninterface #{interface} {}\n")
    end
  end
  activities.each do |source_set, name|
    root = File.join(app, 'src', source_set)
    write_activity(root, File.join(root, 'AndroidManifest.xml'), name, name.delete_prefix('fixture.second'))
  end
  write_activity(File.join(dir, 'lib/src/main'), File.join(dir, 'lib/custom/main.xml'), 'fixture.library.LibraryActivity', '.LibraryActivity')
  File.open(File.join(dir, 'lib/build.gradle'), 'a') do |file|
    file.puts <<~GRADLE
      android {
          flavorDimensions += ['channel']
          productFlavors {
              hidden { dimension 'channel' }
          }
      }
    GRADLE
  end
  library_variant = File.join(dir, 'lib/src/hiddenRelease')
  write_activity(library_variant, File.join(library_variant, 'AndroidManifest.xml'),
    'fixture.library.release.LibReleaseActivity', '.release.LibReleaseActivity')
  prepare_xml_mapping(app) if guard == 'xmlClassGuard'
  prepare_unrelated_namespace(dir, build) if guard == 'packageChange'
  app
end

def prepare_unrelated_namespace(dir, app_build)
  File.open(File.join(dir, 'settings.gradle'), 'a') { |file| file.puts "\ninclude ':unrelated'" }
  File.open(app_build, 'a') { |file| file.puts "\ndependencies { implementation project(':unrelated') }" }
  library = File.join(dir, 'unrelated')
  write_file(File.join(library, 'build.gradle'), <<~GRADLE)
    apply plugin: 'com.android.library'
    android {
        namespace = 'updated.unrelated'
        compileSdk = 37
    }
  GRADLE
  root = File.join(library, 'src/main')
  write_activity(root, File.join(root, 'AndroidManifest.xml'), 'updated.unrelated.Screen', '.Screen')
  write_file(File.join(root, 'java/fixture/unrelated/Legacy.java'),
    "package fixture.unrelated;\npublic class Legacy {}\n")
end

def prepare_xml_mapping(app)
  root = File.join(app, 'src/main')
  %w[A Other].each do |name|
    write_file(File.join(root, "java/fixture/mapping/#{name}.java"),
      "package fixture.mapping;\npublic class #{name} {}\n")
  end
  write_file(File.join(root, 'res/layout/external.xml'), <<~XML)
    <external.views.LibraryView xmlns:android="http://schemas.android.com/apk/res/android"
        android:layout_width="match_parent" android:layout_height="match_parent"/>
  XML
  write_file(File.join(app, 'xml-class-mapping.txt'), <<~MAPPING)
    dir mapping:
        fixture.mapping -> x
        external.views -> y

    class mapping:
        fixture.mapping.A -> x.B
        fixture.mapping.Other -> x.A
        external.views.LibraryView -> y.C
  MAPPING
end

def verify_xml_mapping(app)
  root = File.join(app, 'src/main')
  %w[A B].each do |name|
    text = File.read(File.join(root, "java/x/#{name}.java"))
    raise "A historical mapping renamed x.#{name} again" unless text.include?("class #{name} ")
  end
  layout = File.read(File.join(root, 'res/layout/external.xml'))
  raise 'An external XML class was rewritten using an unavailable historical mapping' unless layout.include?('<external.views.LibraryView ')
end

def expected_name(original, guard, selected, mapping)
  return original unless selected
  case guard
  when 'xmlClassGuard' then mapping.fetch(original)
  when 'moveDir' then original.sub('fixture.', 'moved.')
  else original
  end
end

def verify_activity(root, manifest, original, namespace, guard, selected, mapping)
  name = expected_name(original, guard, selected, mapping)
  manifest_name = selected ? name : original.delete_prefix(namespace)
  raise "Incorrect #{manifest}" unless File.read(manifest).include?(%Q(android:name="#{manifest_name}"))
  raise "Missing Activity #{name}" unless File.file?(File.join(root, 'java', name.tr('.', '/') + '.java'))
end

def verify_sources(app, classes, activities, selected, guard)
  mapping = if guard == 'xmlClassGuard'
    File.read(File.join(app, 'xml-class-mapping.txt')).scan(/^\s*(\S+) -> (\S+)$/).to_h
  end
  classes.each do |source_set, original|
    transformed = selected.include?(source_set)
    name = expected_name(original, guard, transformed, mapping)
    shared = expected_name(classes.fetch('main'), guard, transformed, mapping)
    root = File.join(app, 'src', source_set)
    java = File.read(File.join(root, 'java', name.tr('.', '/') + '.java'))
    package, _, simple = name.rpartition('.')
    raise "Invalid declaration in #{source_set}" unless java.include?("package #{package};") && java.include?("class #{simple} ")
    raise "Stale shared reference in #{source_set}" unless java.include?("#{shared} shared;")
    namespace = guard == 'packageChange' && transformed ? 'updated.app' : 'fixture.second'
    raise "Invalid R reference in #{source_set}" unless java.include?("#{namespace}.R.layout.views")
    layout = File.read(File.join(root, 'res/layout', 'views.xml'))
    raise "Incorrect XML in #{source_set}" unless [name, shared].all? { |type| layout.include?("<#{type} ") }
    if guard == 'packageChange'
      context = transformed ? 'fixture.second.Screen' : '.Screen'
      raise "Incorrect layout context in #{source_set}" unless layout.include?(%Q(tools:context="#{context}"))
    elsif guard == 'moveDir'
      rpc = transformed ? 'moved.rpc' : 'fixture.rpc'
      path = File.join(root, 'aidl', rpc.tr('.', '/'), "I#{source_set.capitalize}Service.aidl")
      raise "Invalid AIDL package in #{source_set}" unless File.read(path).include?("package #{rpc};")
      raise "Original Java file left in #{source_set}" if transformed && File.exist?(File.join(root, 'java', original.tr('.', '/') + '.java'))
    end
  end
  activities.each do |source_set, original|
    root = File.join(app, 'src', source_set)
    verify_activity(root, File.join(root, 'AndroidManifest.xml'), original, 'fixture.second', guard, selected.include?(source_set), mapping)
  end
  lib = File.expand_path('../lib', app)
  verify_activity(File.join(lib, 'src/main'), File.join(lib, 'custom/main.xml'),
    'fixture.library.LibraryActivity', 'fixture.library', guard, selected.include?('hidden'), mapping)
  lib_variant = File.join(lib, 'src/hiddenRelease')
  verify_activity(lib_variant, File.join(lib_variant, 'AndroidManifest.xml'),
    'fixture.library.release.LibReleaseActivity', 'fixture.library', guard, selected.include?('hidden'), mapping)
  app_namespace = guard == 'packageChange' ? 'updated.app' : 'fixture.second'
  lib_namespace = guard == 'packageChange' && selected.include?('hidden') ? 'updated.lib' : 'fixture.library'
  [[app, app_namespace], [lib, lib_namespace]].each do |project, namespace|
    raise "Wrong namespace in #{project}" unless File.read(File.join(project, 'build.gradle')).match?(/namespace\s*=?\s*['"]#{Regexp.escape(namespace)}['"]/)
  end
  raise 'applicationId changed' unless File.read(File.join(app, 'build.gradle')).include?('applicationId = "fixture.installed"')
  verify_xml_mapping(app) if guard == 'xmlClassGuard'
  if guard == 'packageChange'
    unrelated = File.expand_path('../unrelated/src/main/AndroidManifest.xml', app)
    raise 'Unrelated module was treated as already migrated' unless File.read(unrelated).include?('android:name=".Screen"')
  end
  mapping
end

debug = %w[main debug playStore appGallery standardPlayStore standardPlayStoreDebug standardAppGalleryDebug]
release = %w[main release playStore appGallery hidden standardPlayStore]
single = %w[main debug playStore standardPlayStore standardPlayStoreDebug]
scenarios = [
  [['Debug', debug], ['Debug', debug], ['Release', debug | release]],
  [['StandardPlayStoreDebug', single]]
]
all_tasks = %w[xmlClassGuard moveDir packageChange]
tasks = ARGV.empty? ? all_tasks : ARGV
abort "Expected task names from #{all_tasks.join(', ')}" unless (tasks - all_tasks).empty?
tasks.product(scenarios).each do |guard, steps|
  Dir.mktmpdir('xmlguard-flavors-') do |dir|
    app = make_project(dir, classes, activities, guard)
    gradle = [File.join(repo, 'gradlew'), '-p', dir, "-PguardPluginJar=#{jar}", '--offline']
    previous_mappings = {}
    steps.each do |suffix, selected|
      task = ":second:#{guard}#{suffix}"
      output, status = Open3.capture2e(*gradle, task)
      raise "#{task} failed\n#{output}" unless status.success?
      mapping = verify_sources(app, classes, activities, selected, guard)
      raise "Mapping changed on repeat #{task}" if previous_mappings.key?(suffix) && previous_mappings[suffix] != mapping
      previous_mappings[suffix] = mapping
      if ENV['GUARD_VERIFY_ASSEMBLE'] == 'true'
        output, status = Open3.capture2e(*gradle, ":second:assemble#{suffix}")
        raise "Assembly after #{task} failed\n#{output}" unless status.success?
      end
      puts "PASS #{task}"
    end
  end
end
