package com.xml.guard.utils

import com.android.build.api.dsl.AndroidSourceSet
import com.android.build.api.dsl.CommonExtension
import com.android.builder.model.SourceProvider
import com.xml.guard.model.ClassInfo
import groovy.util.Node
import groovy.util.NodeList
import groovy.xml.XmlParser
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import java.io.File

/**
 * User: ljx
 * Date: 2022/3/6
 * Time: 22:54
 */

/** 这些布局容器、系统控件和库控件的标签名无需作为本地类查找。标签上的类名属性仍需扫描。 */
val whiteList = arrayListOf(
    "layout", "data", "merge", "ViewStub", "include",
    "LinearLayout", "RelativeLayout", "FrameLayout", "AbsoluteLayout",
    "Button", "TextView", "View", "ImageView", "EditText", "ProgressBar",
    "androidx.constraintlayout.widget.ConstraintLayout",
    "androidx.core.widget.NestedScrollView",
    "androidx.constraintlayout.widget.Group",
    "androidx.constraintlayout.widget.Guideline",
    "androidx.appcompat.widget.Toolbar",
    "com.google.android.material.button.MaterialButton",
    "GridLayout", "GridView",
)

/**
 * 读取模块的命名空间，用于展开 Manifest 或布局中的相对类名。
 * KMP 从 Android target 获取命名空间，普通 Android 模块优先读取 DSL，
 * 旧工程仍可从主 Manifest 的 package 属性获取。渠道的 applicationId 后缀不参与类名解析。
 */
fun Project.findPackage(): String {
    // KMP 的 namespace 属于 Android target；缺少配置时 requireNotNull 会指出取值失败。
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) return requireNotNull(kmpAndroidTarget().namespace)
    // 代码以 AGP 4.2 为分界；版本未知也会进入后面的 Manifest 路径。
    if (AgpVersion.versionCompare("4.2.0") >= 0) {
        val namespace = extensions.getByType(CommonExtension::class.java).namespace
        // 已配置的 DSL 值优先，主 Manifest 可以省略 package。
        if (namespace != null) {
            return namespace
        }
    }
    val rootNode = XmlParser(false, false).parse(manifestFile())
    return rootNode.attribute("package").toString()
}

/**
 * 取本模块已注册的源集。main 承载共享文件，总是保留；其余名称必须与 [sourceSetNames] 精确匹配。
 * 因此应用传来的渠道名如果在依赖模块中不存在，不会创建或猜测同名目录。
 */
private fun Project.androidSourceSets(sourceSetNames: Collection<String>): List<AndroidSourceSet> {
    val sourceSets = extensions.getByType(CommonExtension::class.java).sourceSets
    return sourceSets.names.filter { it == "main" || it in sourceSetNames }.map(sourceSets::getByName)
}

/**
 * 将应用变体的 [flavors]（维度名到 flavor 名）和 [buildType] 投影到当前模块的源集。
 * 库可能只声明应用的一部分维度，也可能用不同顺序组合维度。只匹配同维度的同名 flavor，
 * 无法直接匹配时保留已知的单独源集，不推断 matchingFallbacks 或 missingDimensionStrategy。
 */
internal fun Project.sourceSetsForVariant(buildType: String?, flavors: Map<String, String>): Set<String> {
    // KMP Android 库使用主 compilation，从它进一步读取共同参与编译的 Kotlin 源集。
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) return setOf("main")
    val android = extensions.getByType(CommonExtension::class.java)
    val dimensions = android.flavorDimensions
    val localBuildType = buildType?.takeIf { it in android.buildTypes.names }
    val localFlavors = dimensions.mapNotNull { dimension ->
        // 只接受本维度中实际声明的 flavor；在单维度 DSL 下 AGP 允许省略 flavor 的 dimension。
        val name = flavors[dimension] ?: return@mapNotNull null
        val flavor = android.productFlavors.findByName(name) ?: return@mapNotNull null
        name.takeIf { flavor.dimension == dimension || (flavor.dimension == null && dimensions.size == 1) }
    }
    return buildSet {
        add("main")
        localBuildType?.let(::add)
        addAll(localFlavors)
        // 只有模块自己的全部维度都已匹配，AGP 才存在该组合；未知维度不能通过拼接部分名称补齐。
        if (localFlavors.isNotEmpty() && localFlavors.size == dimensions.size) {
            val combined = localFlavors.first() + localFlavors.drop(1).joinToString("") {
                it.replaceFirstChar { first -> first.uppercaseChar() }
            }
            add(combined)
            // 无对应构建类型时，不能把应用的构建类型后缀套到库的组合源集上。
            if (localBuildType != null) add(combined + localBuildType.replaceFirstChar { it.uppercaseChar() })
        }
    }
}

/**
 * 将旧接口收到的单个变体名按驼峰分成小写片段，例如 FreeDebug 得到 free、debug。
 * 非 Android 项目没有对应变体，返回空列表。持有精确源集名的调用者可直接使用集合重载。
 */
private fun Project.variantSourceSetNames(variantName: String): List<String> =
    if (isAndroidProject()) variantName.splitWords() else emptyList()

/** 按单个 [variantName] 查找可用于定位类声明的源码根。KMP 需要原始变体名匹配 compilation。 */
fun Project.javaDirs(variantName: String): List<File> {
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) return kmpJavaDirs(variantName)
    return javaDirs(variantSourceSetNames(variantName))
}

/**
 * 查找 [sourceSetNames] 能提供的 Java 和 Kotlin 源码根，包括 DSL 自定义路径。
 * 仅返回已存在的目录，共享根只返回一次，避免移动同一文件两次。
 */
fun Project.javaDirs(sourceSetNames: Collection<String>): List<File> {
    // KMP Android 库从 main compilation 及其共享源集提供类，不使用应用的渠道源集名。
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) return kmpJavaDirs("main")
    return androidSourceSets(sourceSetNames).flatMap { it.java.directories + it.kotlin.directories }
        .map { file(it) }.filter { it.isDirectory }.distinct()
}

/**
 * 单变体任务用于替换源码引用的目录。普通模块限于变体，KMP 还要同步其他 target
 * 和测试中引用共享类型的文件。选作引用范围并不代表其中每个类都参与混淆。
 */
fun Project.referenceDirs(variantName: String): List<File> =
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) kmpReferenceDirs() else javaDirs(variantName)

/**
 * 获取选中源集的引用更新范围。普通模块使用与类查找相同的根；
 * KMP 的 common 源码可能同时被多个 target 使用，所以扫描其全部源码根。
 */
fun Project.referenceDirs(sourceSetNames: Collection<String>): List<File> =
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) kmpReferenceDirs() else javaDirs(sourceSetNames)

/** 单变体入口，按 [variantName] 拆出的源集名定位移动包目录时需要同步的 AIDL 接口文件。 */
fun Project.aidlDirs(variantName: String): List<File> = aidlDirs(variantSourceSetNames(variantName))

/** 收集 main 和选中源集已存在的 AIDL 根目录。多个源集配置同一路径时只处理一次。 */
fun Project.aidlDirs(sourceSetNames: Collection<String>): List<File> {
    // 当前 KMP Android 集成没有提供 AIDL 源目录，返回空集合即可跳过这一步。
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) return emptyList()
    return androidSourceSets(sourceSetNames).flatMap { it.aidl.directories }
        .map { file(it) }.filter { it.isDirectory }.distinct()
}

/** 为约束布局 ID 扫描定位 [variantName] 的 layout 资源，包含 layout-land 等限定符目录。 */
fun Project.findLayoutDirs(variantName: String) = findXmlDirs(variantName, "layout")

/** 单变体资源查询入口，把变体名转换为源集名后，在各个 res 根下匹配 [dirName] 前缀。 */
fun Project.findXmlDirs(variantName: String, vararg dirName: String): ArrayList<File> =
    findXmlDirs(variantSourceSetNames(variantName), *dirName)

/**
 * 从选中源集的 res 根直接列出名称以 [dirName] 中任一前缀开头的子项，例如 xml 和 xml-v25。
 * 返回可变列表，调用者可补充其他输入。某个根无法列目录时，该根没有结果。
 */
fun Project.findXmlDirs(sourceSetNames: Collection<String>, vararg dirName: String): ArrayList<File> {
    return resDirs(sourceSetNames).flatMapTo(ArrayList()) { dir ->
        dir.listFiles { file, name ->
            // FilenameFilter 的 file 是父目录；前缀判断使用子项的 name，以覆盖资源限定符。
            file.isDirectory && dirName.any { name.startsWith(it) }
        }?.toList() ?: emptyList()
    }
}

/** 按传统变体名查询 res 根。一个模块可能同时从 main、渠道和构建类型读取资源。 */
fun Project.resDirs(variantName: String): List<File> = resDirs(variantSourceSetNames(variantName))

/** 读取选中普通 Android 源集声明的 res 根并去重，只保留可访问的目录。 */
private fun Project.resDirs(sourceSetNames: Collection<String>): List<File> {
    // KMP 是否启用 Android 资源由 target 单独配置，不能直接读取普通 Android 源集。
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) return kmpResourceDirs()
    return androidSourceSets(sourceSetNames).flatMap { it.res.directories }
        .map { file(it) }.filter { it.isDirectory }.distinct()
}

/**
 * 定位主源集声明的 Manifest，供需要单一主文件的调用者使用。即使配置了附加的变体 Manifest，
 * 也只返回主路径。KMP 通过主 Android compilation 的默认源集定位；返回路径并不保证文件存在。
 */
fun Project.manifestFile(): File {
    if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) return kmpManifestFile()
    return manifestFile(extensions.getByType(CommonExtension::class.java).sourceSets.getByName("main"))
}

/**
 * 从 AGP 的 SourceProvider 读取 [sourceSet] 实际声明的路径，包括 manifest.srcFile 的自定义位置。
 * 源集无法提供此模型时报告项目和源集类型，避免用默认路径修改错误的文件。
 */
private fun Project.manifestFile(sourceSet: AndroidSourceSet): File {
    val sourceProvider = sourceSet as? SourceProvider
        ?: error("Cannot read the ${sourceSet.name} Manifest for $path: unsupported source set ${sourceSet.javaClass.name}")
    return sourceProvider.manifestFile
}

/**
 * 为源码改写收集 main 和选中渠道、构建类型、组合源集各自声明的 Manifest。
 * 没有 Manifest 的源集会被过滤，共用同一文件的源集只产生一个结果。
 */
fun Project.manifestFiles(sourceSetNames: Collection<String>): Set<File> {
    // KMP 仅检查主 Android Manifest；普通 Android 模块逐个解析已注册源集。
    val manifests = if (plugins.hasPlugin(KMP_ANDROID_PLUGIN)) {
        listOf(kmpManifestFile())
    } else {
        androidSourceSets(sourceSetNames).map { manifestFile(it) }
    }
    return manifests.filterTo(linkedSetOf()) { it.isFile }
}

/**
 * 将直接和传递的本地 Android 项目依赖追加到 [projects]，保留已有条目。
 * [names] 指定从当前项目开始查找的配置名。此入口只使用公共配置，不追加渠道专属配置。
 */
fun Project.findDependencyAndroidProject(
    projects: MutableList<Project>,
    names: List<String> = mutableListOf("api", "implementation")
) {
    collectDependencyAndroidProjects(projects, names) { emptySet() }
}

/**
 * 按 [sourceSetsFor] 为各模块提供的本地源集遍历 Android 项目依赖。
 * 例如应用使用 standardPlayDebug、库使用 playDebug 时，递归到库会读取它的 playDebugImplementation。
 */
internal fun Project.androidProjects(sourceSetsFor: (Project) -> Collection<String>): List<Project> {
    val projects = mutableListOf(this)
    collectDependencyAndroidProjects(projects, listOf("api", "implementation"), sourceSetsFor)
    return projects
}

/**
 * 沿项目依赖递归填充 [projects]，只访问当前构建中受支持的 Android 模块。
 * 已有条目和起始项目先记为已访问，同一依赖经多条路径出现或形成环时不会再次展开。
 */
private fun Project.collectDependencyAndroidProjects(
    projects: MutableList<Project>,
    names: List<String>,
    sourceSetsFor: (Project) -> Collection<String>,
) {
    val visited = projects.toMutableSet().apply { add(this@collectDependencyAndroidProjects) }
    /** 从 [current] 的 [scopes] 读取直接依赖；后续模块按共同的 api 和 implementation 规则递归。 */
    fun collect(current: Project, scopes: List<String>) {
        // KMP 依赖声明在 Kotlin 源集配置上，普通模块使用基础配置和带源集名的配置。
        val configurations = if (current.plugins.hasPlugin(KMP_ANDROID_PLUGIN)) {
            current.kmpDependencyConfigurations(scopes)
        } else {
            // main 已由 api、implementation 覆盖。其他源集要按 Gradle 的驼峰配置名查找。
            scopes + sourceSetsFor(current).filter { it != "main" }.flatMap { sourceSet ->
                scopes.map { scope -> sourceSet + scope.replaceFirstChar { it.uppercaseChar() } }
            }
        }
        // 依赖模块可能没有应用的某个渠道，缺失配置视为空；外部 AAR/JAR 没有本地源码可改写。
        configurations.flatMap { current.configurations.findByName(it)?.dependencies.orEmpty() }
            .filterIsInstance<ProjectDependency>()
            .mapNotNull { current.rootProject.findProject(it.path) }
            .filter { it.isAndroidProject() && visited.add(it) }
            .forEach {
                projects.add(it)
                collect(it, listOf("api", "implementation"))
            }
    }
    collect(this, names)
}

/** 判断本插件能遍历的模块类型，覆盖 Android 应用、普通库和新版 KMP Android 库。 */
fun Project.isAndroidProject() =
    plugins.hasPlugin("com.android.application")
            || plugins.hasPlugin("com.android.library") || plugins.hasPlugin(KMP_ANDROID_PLUGIN)

/**
 * 将点分包名 [dir] 转成相对路径，在 [variantName] 的源码根里寻找所属项目。
 * 当前模块优先，然后按依赖遍历顺序返回第一个含有该路径的模块。全部未命中则返回 null。
 */
fun Project.findLocationProject(dir: String, variantName: String): Project? {
    val packageName = dir.replace(".", File.separator)
    val javaDirs = javaDirs(variantName)
    // 本地即能匹配时返回当前项目，避免同包依赖抢先被选中。
    if (javaDirs.any { File(it, packageName).exists() }) {
        return this
    }
    val dependencyProjects = mutableListOf<Project>()
    findDependencyAndroidProject(dependencyProjects)
    dependencyProjects.forEach {
        val project = it.takeIf { candidate -> candidate.javaDirs(variantName).any { root -> File(root, packageName).exists() } }
        // 多个依赖可以使用相同包名；此单项目查询保留首先命中的结果。
        if (project != null) return project
    }
    return null
}

/**
 * 遍历布局或 xml 资源的元素，从类名属性、自定义标签和 Data Binding 类型声明中收集候选类。
 * [packageName] 用于展开以点开头的属性值。这里只提取文本，候选类是否属于项目由调用方判断。
 */
fun findClassByLayoutXml(text: String, packageName: String): List<ClassInfo> {
    val classInfoList = mutableListOf<ClassInfo>()
    val childrenList = XmlParser(false, false).parseText(text).breadthFirst()
    val destAttributes =
        mutableListOf("tools:context", "app:layout_behavior", "app:layoutManager", "android:name", "android:targetClass")
    for (children in childrenList) {
        // 广度遍历的结果可能包含非元素内容，只有 Node 才能读取标签名和属性。
        val childNode = children as? Node ?: continue
        destAttributes.forEach { attributeName ->
            val attributeValue = childNode.attribute(attributeName)?.toString()
            // 缺省或空属性没有类名；相对值按模块命名空间展开，完整值直接保留。
            if (!attributeValue.isNullOrBlank()) {
                val classname =
                    if (attributeValue.startsWith(".")) "$packageName$attributeValue" else attributeValue
                classInfoList.add(ClassInfo(classname))
            }
        }
        val nodeName = childNode.name().toString()
        // 白名单仅排除标签本身，前面提取的 layoutManager 等属性值仍然有效。
        if (nodeName !in whiteList) {
            // Data Binding 把类写在 type 属性；import 还可能在表达式中引入短类名，需要单独标记。
            if (nodeName == "variable" || nodeName == "import") {
                val typeValue = childNode.attribute("type").toString()
                classInfoList.add(ClassInfo(typeValue, fromImportNode = nodeName == "import"))
            } else {
                // 自定义 View 常把完整类名直接用作元素名。
                classInfoList.add(ClassInfo(nodeName))
            }
        }
    }
    return classInfoList
}

/**
 * 从 navigation XML 根节点的直接子元素中提取 fragment 的 android:name。
 * 同时记录 fragment 是否有子内容，供 Safe Args 处理 Directions 引用时使用；这里不校验子元素是否为 action。
 */
fun findFragmentInfoList(text: String): List<ClassInfo> {
    val classInfoList = mutableListOf<ClassInfo>()
    val rootNode = XmlParser(false, false).parseText(text)
    for (children in rootNode.children()) {
        // 文本节点没有可读取的目的地属性。
        val childNode = children as? Node ?: continue
        val childName = childNode.name()
        // activity、include 等其他导航节点不走 Fragment 和 Safe Args 的处理逻辑。
        if ("fragment" == childName) {
            val classPath = childNode.attribute("android:name").toString()
            classInfoList.add(ClassInfo(classPath, childNode.children().isNotEmpty()))
        }
    }
    return classInfoList
}

/**
 * 收集 Manifest 中的自定义 Application 及其四类直接组件。相对类名以 [packageName] 为基准展开。
 * 允许仅覆盖其他属性的渠道 Manifest 不含 application 节点，此时没有组件可返回。
 */
fun findClassByManifest(text: String, packageName: String): List<ClassInfo> {
    val classInfoList = mutableListOf<ClassInfo>()
    val rootNode = XmlParser(false, false).parseText(text)
    // 只检查第一个 application 元素；不存在或不是可读元素时保持结果为空。
    val nodeList = rootNode.get("application") as? NodeList ?: return classInfoList
    val applicationNode = nodeList.firstOrNull() as? Node ?: return classInfoList
    val application = applicationNode.attribute("android:name")?.toString()
    // 未声明 android:name 时使用系统 Application，不会生成本地类候选。
    if (application != null) {
        val classPath = if (application.startsWith(".")) "$packageName$application" else application
        classInfoList.add(ClassInfo(classPath))
    }
    for (children in applicationNode.children()) {
        // 跳过非元素内容；meta-data、intent-filter 等也不属于四大组件声明。
        val childNode = children as? Node ?: continue
        val childName = childNode.name()
        if ("activity" == childName || "service" == childName ||
            "receiver" == childName || "provider" == childName
        ) {
            val name = childNode.attribute("android:name").toString()
            // 以点开头的组件名依赖命名空间补全；其余写法按原值交给调用方。
            val classPath = if (name.startsWith(".")) "$packageName$name" else name
            classInfoList.add(ClassInfo(classPath))
        }
    }
    return classInfoList
}
