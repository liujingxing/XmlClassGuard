package com.xml.guard.tasks

import com.xml.guard.entensions.GuardExtension
import com.xml.guard.model.ClassInfo
import com.xml.guard.model.Mapping
import com.xml.guard.model.MappingParser
import com.xml.guard.utils.androidProjects
import com.xml.guard.utils.findClassByLayoutXml
import com.xml.guard.utils.findClassByManifest
import com.xml.guard.utils.findFragmentInfoList
import com.xml.guard.utils.findPackage
import com.xml.guard.utils.findXmlDirs
import com.xml.guard.utils.getDirPath
import com.xml.guard.utils.javaDirs
import com.xml.guard.utils.manifestFiles
import com.xml.guard.utils.referenceDirs
import com.xml.guard.utils.removeSuffix
import com.xml.guard.utils.replaceWords
import org.gradle.api.Project
import org.gradle.api.tasks.TaskAction
import java.io.File
import javax.inject.Inject

// Kotlin 的别名导入保留 as 后的本地名称。通配导入则让原包中的类短名直接可见。
private val sourceImport = Regex("""(?:^|[;\r\n])[ \t]*import\s+([\w.$*]+)(?:[ \t]+as[ \t]+([\w`]+))?""")

/**
 * 从所选 Android 变体的 Manifest 和资源 XML 识别工程内的类，改写源码、XML 及相应的类名映射。
 * 同一任务中的渠道共享一份映射，因此公共类在不同源集中使用相同的混淆名。
 *
 * User: ljx
 * Date: 2022/2/25
 * Time: 19:06
 */
abstract class XmlClassGuardTask @Inject constructor(
    guardExtension: GuardExtension,
) : VariantSourceTask() {

    // 优先使用用户指定的映射文件，省略时存放在应用模块根目录。
    private val mappingFile = guardExtension.mappingFile ?: project.file("xml-class-mapping.txt")
    // 推迟到任务执行时读取，以便后续任务取得同一构建中前一个任务刚写出的映射。
    private val mapping by lazy { MappingParser.parse(mappingFile) }
    // Safe Args 有 Java 和 Kotlin 两个插件入口，任一入口都会为带 action 的 Fragment 生成 Directions 类。
    private val hasNavigationPlugin = project.plugins.hasPlugin("androidx.navigation.safeargs") ||
        project.plugins.hasPlugin("androidx.navigation.safeargs.kotlin")
    private val fragmentsWithActions = mutableSetOf<String>()

    /**
     * 在本次任务覆盖的模块和源集中，依次发现 XML 类引用、移动源码、改写引用并保存映射。
     * 先合并各渠道的文件范围再分配新名字，可使共享类和各渠道的同名实现采用同一条映射。
     */
    @TaskAction
    fun execute() {
        val projectSourceSets = projectSourceSets()
        val javaRoots = projectSourceSets.mapValues { (module, names) -> module.javaDirs(names) }
        // XML 可以引用本模块及其依赖中的类，检索范围限制在这些模块对当前任务可见的源码根内。
        for ((module, names) in projectSourceSets) {
            val visibleRoots = module.androidProjects { projectSourceSets[it].orEmpty() }.flatMap { javaRoots[it].orEmpty() }.distinct()
            handleResDir(module, names, visibleRoots)
        }
        // 收集完各源集的 XML 后统一移动类文件，返回后续替换所需的类、顶层声明等名称映射。
        val replacements = mapping.obfuscateAllClass(projectSourceSets)
        // 没有使用 Safe Args action 的 Fragment 时，没有需要补充的 Directions 引用。
        if (fragmentsWithActions.isNotEmpty()) {
            for ((original, obfuscated) in mapping.classMapping) {
                // 增量执行遇到的导航资源可能已写入混淆名，匹配原名或新名均可追溯到同一对 Directions 类。
                if (original in replacements.names && (original in fragmentsWithActions || obfuscated in fragmentsWithActions)) {
                    replacements.names["${original}Directions"] = "${obfuscated}Directions"
                }
            }
        }
        // 没有可替换的名称时跳过整棵源码树的文本扫描。
        if (replacements.names.isNotEmpty()) {
            projectSourceSets.forEach { (module, names) -> replaceJavaText(module, names, replacements) }
        }
        // 名称分配和各模块内的改写完成后统一保存，供其他渠道、构建类型或之后的增量执行使用。
        mapping.writeMappingToFile(mappingFile)
    }

    /** 从 [project] 的 [sourceSets] 中枚举主清单、变体清单和支持的资源目录，用 [javaRoots] 判定类所在的源码范围。 */
    private fun handleResDir(project: Project, sourceSets: Set<String>, javaRoots: List<File>) {
        val packageName = project.findPackage()
        // 按源集取得实际的 Manifest 文件，用文件身份识别清单可支持自定义名称和路径。
        val xmlDirs = project.findXmlDirs(sourceSets, "layout", "navigation", "xml")
        val manifests = project.manifestFiles(sourceSets)
        project.files(xmlDirs, manifests).asFileTree.forEach { xmlFile ->
            guardXml(xmlFile, xmlFile in manifests, packageName, javaRoots)
        }
    }

    /**
     * 按 [isManifest] 和资源目录类型解析 [xmlFile]，替换源包位于 [javaRoots] 或已记录在映射中的类。
     * [packageName] 用于展开当前模块的相对类名。Data Binding 导入和 Safe Args action 还需同步派生引用。
     */
    private fun guardXml(xmlFile: File, isManifest: Boolean, packageName: String, javaRoots: List<File>) {
        val originalText = xmlFile.readText()
        var xmlText = originalText
        val classInfoList = mutableListOf<ClassInfo>()
        val parentName = xmlFile.parentFile.name
        when {

            isManifest -> {
                // Manifest 的 Application 和组件允许 .Activity 写法，解析时需要模块包名。
                findClassByManifest(xmlText, packageName).let { classInfoList.addAll(it) }
            }
            parentName.startsWith("navigation") -> {
                // 导航解析器从 Fragment 目的地收集类名，同时返回供 Safe Args 使用的 hasAction 标记。
                findFragmentInfoList(xmlText).let { classInfoList.addAll(it) }
            }

            listOf("layout", "xml").any { parentName.startsWith(it) } -> {
                // 布局和通用 XML 的节点名、属性都可能包含类，前缀匹配也覆盖 layout-v24 等限定符目录。
                findClassByLayoutXml(xmlText, packageName).let { classInfoList.addAll(it) }
            }
        }
        for (classInfo in classInfoList) {
            val classPath = classInfo.classPath
            val outerClass = classPath.substringBefore('$')
            // XML 已含目标类名时无需再为其分配新名字，否则重复执行会反复混淆同一类。
            if (mapping.isObfuscated(classPath)) {
                // 已改名的本地 Fragment 仍需处理其他源码中尚未更新的 Directions 引用。
                if (hasNavigationPlugin && classInfo.hasAction && javaRoots.hasSourceFile(outerClass)) {
                    fragmentsWithActions.add(classPath)
                }
                continue
            }
            val previous = mapping.classMapping[outerClass]
            if (previous != null) {
                // 同一全名在另一渠道可能来自二进制依赖。原文件和历史目标文件都不可见时，保留 XML 中的名称。
                if (!javaRoots.hasSourceFile(outerClass) && !javaRoots.hasSourceFile(previous)) continue
            } else {
                // 首次发现时沿用包目录检查，允许 Kotlin 文件包含与文件名不同的声明。
                val dirPath = classPath.getDirPath().replace('.', File.separatorChar)
                if (javaRoots.none { File(it, dirPath).isDirectory }) continue
            }
            // 新渠道 XML 可以仍用原名引用已移动的 Fragment，需从原名补出 Directions 映射。
            if (hasNavigationPlugin && classInfo.hasAction) fragmentsWithActions.add(classPath)
            val obfuscatePath = mapping.obfuscatePath(classPath)
            xmlText = xmlText.replaceWords(classPath, obfuscatePath)
            // 本模块类可能在 XML 中省略包名前缀，如 .MainActivity，需要同时替换相对写法。
            if (classPath.startsWith(packageName)) {
                xmlText =
                    xmlText.replaceWords(classPath.substring(packageName.length), obfuscatePath)
            }
            if (classInfo.fromImportNode) {
                // Data Binding 的 <import> 可以在表达式中使用简单类名访问成员，改动导入的全名后还需更新这些调用。
                var classStartIndex = classPath.indexOfLast { it == '.' }
                // 原名或目标名缺少包名分隔符时不执行简单名改写，保留已完成的全名替换。
                if (classStartIndex == -1) continue
                val rawClassName = classPath.substring(classStartIndex + 1)
                classStartIndex = obfuscatePath.indexOfLast { it == '.' }
                if (classStartIndex == -1) continue
                val obfuscateClassName = obfuscatePath.substring(classStartIndex + 1)
                xmlText = xmlText.replaceWords("${rawClassName}.", "${obfuscateClassName}.")
            }
        }
        // 重复扫描公共资源时可能已无待替换文本，只写入有变化的 XML。
        if (xmlText != originalText) xmlFile.writeText(xmlText)
    }


    /** 在这些源码根中查找原始或已改名的外部类文件，定位依据是完整包路径和类短名。 */
    private fun List<File>.hasSourceFile(classPath: String): Boolean {
        val path = classPath.replace('.', File.separatorChar)
        return any { root -> File(root, "$path.kt").isFile || File(root, "$path.java").isFile }
    }

    /** 将 [replacements] 应用到选中源码。以文件改写前的 import 判定短名来源，区分已迁移和刚移动的声明。 */
    private fun replaceJavaText(project: Project, sourceSets: Set<String>, replacements: Mapping.SourceReplacements) {
        val javaDirs = project.referenceDirs(sourceSets)
        // 先读入文本，让每项映射基于前一次替换的结果继续处理同一文件中的其他引用。
        project.files(javaDirs).asFileTree.forEach { javaFile ->
            val originalText = javaFile.readText()
            val imports = sourceImport.findAll(originalText).filter { it.groups[2] == null }
                .map { it.groupValues[1] }.toSet()
            val moved = javaFile in replacements.movedFiles
            var replaceText = originalText
            replacements.names.forEach {
                replaceText = replaceText(javaFile, replaceText, it.key, it.value, moved, imports)
            }
            // 与映射无关的文件保留原内容和修改时间。
            if (replaceText != originalText) javaFile.writeText(replaceText)
        }
    }

    /**
     * 对 [rawText] 应用一对全限定名 [rawPath] 和 [obfuscatePath]，返回替换后的文本。
     * [rawFile] 使用移动后的路径，借此区分被改名类自身、新包内的其他文件，以及经 import 或全名访问它的文件。
     */
    private fun replaceText(
        rawFile: File,
        rawText: String,
        rawPath: String,
        obfuscatePath: String,
        moved: Boolean,
        imports: Set<String>,
    ): String {
        val rawIndex = rawPath.lastIndexOf(".")
        val rawPackage = rawPath.substring(0, rawIndex)
        val rawName = rawPath.substring(rawIndex + 1)

        val obfuscateIndex = obfuscatePath.lastIndexOf(".")
        val obfuscatePackage = obfuscatePath.substring(0, obfuscateIndex)
        val obfuscateName = obfuscatePath.substring(obfuscateIndex + 1)

        var replaceText = rawText
        when {
            moved && rawFile.absolutePath.removeSuffix()
                .endsWith(obfuscatePath.replace(".", File.separator)) -> {
                // 当前文件已经移到新类路径，原包声明、类自身的简单名以及对自身的完整引用需要同时更新。
                replaceText = replaceText
                    .replaceWords("package $rawPackage", "package $obfuscatePackage")
                    .replaceWords(rawPath, obfuscatePath)
                    .replaceWords(rawName, obfuscateName)
            }

            moved && rawFile.parent.endsWith(obfuscatePackage.replace(".", File.separator)) -> {
                // 同包源文件能直接使用简单名，也可能用完整类名访问内部类型，两种写法都要更新。
                replaceText = replaceText.replaceWords(rawPath, obfuscatePath)
                    .replaceWords(rawName, obfuscateName)
            }

            else -> {
                // 其他包先处理全名和通配导入，再决定是否有依据改写简单名，减少误改无关同名类。
                replaceText = replaceText.replaceWords(rawPath, obfuscatePath)
                    .replaceWords("$rawPackage.*", "$obfuscatePackage.*")
                // 原始显式或通配导入能证明简单名的来源。仅出现目标包名不足以认定已混淆的短名还需替换。
                if (rawPath in imports || "$rawPackage.*" in imports) {
                    replaceText = replaceText.replaceWords(rawName, obfuscateName)
                }
            }
        }
        return replaceText
    }
}
