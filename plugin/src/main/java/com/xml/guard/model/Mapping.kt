package com.xml.guard.model

import com.xml.guard.utils.KtFileParser
import com.xml.guard.utils.javaDirs
import com.xml.guard.utils.findPackage
import com.xml.guard.utils.getDirPath
import com.xml.guard.utils.inClassNameBlackList
import com.xml.guard.utils.inPackageNameBlackList
import com.xml.guard.utils.insertImportXxxIfAbsent
import com.xml.guard.utils.referenceDirs
import com.xml.guard.utils.toLetterStr
import com.xml.guard.utils.toUpperLetterStr
import org.gradle.api.Project
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.Writer
import java.nio.file.Files


/**
 * 持有原包名、原类名到混淆名称的对应关系。新类接续已有映射的序号分配名称。
 *
 * User: ljx
 * Date: 2022/3/16
 * Time: 22:02
 */
class Mapping {

    companion object {
        internal const val DIR_MAPPING = "dir mapping:"
        internal const val CLASS_MAPPING = "class mapping:"
    }

    internal val dirMapping = mutableMapOf<String, String>()
    internal val classMapping = mutableMapOf<String, String>()

    // 保存上一次分配的序号。初值为 -1，首次前置递增后序号为 0，生成类名 A。
    internal var classIndex = -1L

    // 包名独立计数，首次分配得到 a。读取历史映射后从文件中的最大序号继续。
    internal var packageNameIndex = -1L

    /**
     * 将本次改名的文件与历史名称映射一并交给源码改写器。
     *
     * - Author: ljx
     * - Date: 2026-12-10
     * - Time: 11:21:26 (UTC+08:00)
     * - AI Tool: OpenAI Codex
     * - AI Model: `gpt-6.2-sol`
     *
     * @property names 当前可见的类和顶层声明映射，包含历史任务已移动的文件。
     * @property movedFiles 本次刚改名、内容中仍保留原声明的文件。只有这批文件需要改写自身类名。
     */
    class SourceReplacements(val names: MutableMap<String, String>, val movedFiles: Set<File>)

    /**
     * 在每个模块选定的源码根内移动已配置包的直属 Java/Kotlin 文件，子包由各自的规则处理。
     * 同一原类在不同渠道中的实现保留各自的源码根，共用相同的目标包名和文件名。
     *
     * @param projectSourceSets 本次任务涉及的模块及其参与构建的源集名称。
     * @return 能在所选源码根中找到目标文件的引用映射，以及这次实际移动过的文件。
     */
    fun obfuscateAllClass(
        projectSourceSets: Map<Project, Set<String>>,
    ): SourceReplacements {
        val javaRoots = projectSourceSets.mapValues { (project, names) -> project.javaDirs(names) }
        val referenceRoots = projectSourceSets.mapValues { (project, names) -> project.referenceDirs(names).distinct() }
        val renamedFiles = mutableSetOf<File>()
        for (rawDir in dirMapping.keys) {
            val dirPath = rawDir.replace(".", File.separator)
            for (project in projectSourceSets.keys) {
                // 先以 Android 编译用源码根确认包属于此模块，再到引用根同步处理 KMP 的其他实现。
                if (javaRoots.getValue(project).none { File(it, dirPath).isDirectory }) continue
                val manifestPackage = project.findPackage()
                for (root in referenceRoots.getValue(project)) {
                    // 目录下只选直属源码文件。此根没有该包或无法列出目录时，继续检查下一源码根。
                    val files = File(root, dirPath).listFiles { file ->
                        file.isFile && (file.extension == "java" || file.extension == "kt")
                    } ?: continue
                    for (file in files) {
                        val rawClassPath = "$rawDir.${file.nameWithoutExtension}"
                        // 源集可能与上次任务重叠。类路径已是映射目标时直接保留文件。
                        if (isObfuscated(rawClassPath)) continue
                        // 原本与 R、BuildConfig 同包的类移动后需要显式导入，才能继续引用生成类。
                        if (rawDir == manifestPackage) file.insertImportXxxIfAbsent(manifestPackage)
                        val targetPath = obfuscatePath(rawClassPath).replace('.', File.separatorChar)
                        val target = File(root, "$targetPath.${file.extension}")
                        target.parentFile.mkdirs()
                        Files.move(file.toPath(), target.toPath())
                        renamedFiles.add(target)
                    }
                }
            }
        }

        // 公共类可能已被上次任务移走。重新查看所选源码根中的目标文件，
        // 才能更新这次新选渠道中对这些类及其 Kotlin 顶层声明的引用。
        val replacements = mutableMapOf<String, String>()
        val roots = referenceRoots.values.flatten().distinct()
        for ((original, mapped) in classMapping) {
            val path = mapped.replace('.', File.separatorChar)
            for (root in roots) {
                val kotlinFile = File(root, "$path.kt")
                // 文件可能只存在于别的渠道，只为当前能定位到的类生成替换项。
                if (!kotlinFile.isFile && !File(root, "$path.java").isFile) continue
                replacements[original] = mapped
                // Java 的类名替换已经登记。只有 Kotlin 文件还需查找顶层声明和 JVM 文件类。
                if (!kotlinFile.isFile) continue
                val originalName = original.substringAfterLast('.')
                // 刚改名的文件内容尚未改写，主类仍用原名。此前处理过的文件用现名排除主类。
                val declaredName = if (kotlinFile in renamedFiles) originalName else kotlinFile.nameWithoutExtension
                val parser = KtFileParser(kotlinFile, declaredName)
                val rawDir = original.getDirPath()
                val mappedDir = mapped.getDirPath()
                val jvmName = parser.jvmName
                // 显式指定、且与原文件名不同的 JVM 名称只迁移包名，保留注解确定的类名。
                if (jvmName != null && jvmName != originalName) {
                    replacements["$rawDir.$jvmName"] = "$mappedDir.$jvmName"
                } else if (jvmName == null && (parser.topFunNames.isNotEmpty() || parser.topFieldNames.isNotEmpty())) {
                    // 没有显式名称的顶层函数和属性由“文件名 + Kt”承载，文件改名后 Java 引用也要更新。
                    replacements["${original}Kt"] = "${mapped}Kt"
                }
                parser.getTopClassOrFunOrFieldNames().forEach { name ->
                    replacements["$rawDir.$name"] = "$mappedDir.$name"
                }
            }
        }
        return SourceReplacements(replacements, renamedFiles)
    }

    /** 判断类路径是否已经是映射目标。对内部类取第一个美元符号前的外部类名进行查找。 */
    fun isObfuscated(rawClassPath: String) = classMapping.containsValue(rawClassPath.substringBefore('$'))

    /**
     * 为给定的类路径取得稳定的混淆全名。内部类复用外部类的映射，保留第一个内部类名。
     * 首次遇到外部类时分配名称并写入映射，后续渠道引用同一个类时复用该名称。
     */
    fun obfuscatePath(classPath: String): String {
        var innerClassName: String? = null //内部类类名
        val rawClassPath = if (isInnerClass(classPath)) {
            // 表中的一行对应外部类文件。拆下内部类名，等外部类名称确定后再拼回。
            val arr = classPath.split("$")
            innerClassName = arr[1]
            arr[0]
        } else {
            // 普通类的全名可直接作为类映射的键。
            classPath
        }
        var obfuscateClassPath = classMapping[rawClassPath]
        // 自定义映射和历史映射都优先，只有查不到时才消耗下一个类序号。
        if (obfuscateClassPath == null) {
            val rawPackage = rawClassPath.getDirPath()
            val obfuscatePackage = obfuscatePackage(rawPackage)
            obfuscateClassPath = "$obfuscatePackage.${generateObfuscateClassName()}"
            classMapping[rawClassPath] = obfuscateClassPath
        }
        // XML 里的内部类需要保持 JVM 的美元符号分隔形式，普通类直接使用映射值。
        return if (innerClassName != null) "$obfuscateClassPath\$$innerClassName" else obfuscateClassPath
    }


    /** 用当前完整映射覆盖 [mappingFile]，先写目录段，再写类段，供下次任务按相同格式恢复。 */
    fun writeMappingToFile(mappingFile: File) {
        val writer: Writer = BufferedWriter(FileWriter(mappingFile, false))

        writer.write("$DIR_MAPPING\n")
        for ((key, value) in dirMapping) {
            writer.write(String.format("\t%s -> %s\n", key, value))
        }
        writer.write("\n")
        writer.flush()

        writer.write("$CLASS_MAPPING\n")
        for ((key, value) in classMapping.entries) {
            writer.write(String.format("\t%s -> %s\n", key, value))
        }
        writer.flush()

        writer.close()
    }

    /** 查找原包名对应的目标包。包内后续类共享目标包，仅首次出现的包分配新名称。 */
    private fun obfuscatePackage(rawPackage: String): String {
        var obfuscatePackage = dirMapping[rawPackage]
        if (obfuscatePackage == null) {
            obfuscatePackage = generateObfuscatePackageName()
            dirMapping[rawPackage] = obfuscatePackage
        }
        return obfuscatePackage
    }

    /** 从上次包名序号继续生成小写名称，跳过不能作为包名的关键字。 */
    private fun generateObfuscatePackageName(): String {
        while (true) {
            val obfuscatePackage = (++packageNameIndex).toLetterStr()
            if (!obfuscatePackage.inPackageNameBlackList()) // 命中黑名单的候选也消耗序号，继续尝试下一个。
                return obfuscatePackage
        }
    }

    /** 从上次类名序号继续生成大写名称，避开 Android 生成类使用的保留名称。 */
    private fun generateObfuscateClassName(): String {
        while (true) {
            val obfuscateClassName = (++classIndex).toUpperLetterStr()
            if (!obfuscateClassName.inClassNameBlackList()) // 跳过 R、BR，避免与资源和数据绑定代码冲突。
                return obfuscateClassName
        }
    }

    /** 路径中美元符号两侧均含字母、数字或下划线时，将其识别为 JVM 内部类引用。 */
    private fun isInnerClass(classPath: String): Boolean {
        return classPath.contains("[a-zA-Z0-9_]+\\$[a-zA-Z0-9_]+".toRegex())
    }
}
