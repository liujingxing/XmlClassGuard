package com.xml.guard.tasks

import com.xml.guard.utils.aidlDirs
import com.xml.guard.utils.declaredTypeNames
import com.xml.guard.utils.javaDirs
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * 报告同一 Android 变体及其本地依赖中短名相同、全限定名不同的顶层类型。
 * 结果列出所有声明的位置，供混淆前检查容易混淆的导入。任务本身只读取源码。
 *
 * Author: debug
 * Date: 2025/01/15
 * Time: 13:06
 */
abstract class FindDuplicateFileTask : VariantSourceTask() {

    /** AGP 的完整变体名，作为报告标题区分同一构建类型下的不同渠道。 */
    @get:Input
    abstract val variantName: Property<String>

    /** 跨模块按类型短名分组，按全限定名和源码相对路径输出每组冲突。 */
    @TaskAction
    fun execute() {
        val rootDir = project.rootProject.projectDir.canonicalFile
        val groups = sortedMapOf<String, MutableMap<String, MutableSet<String>>>()
        for (file in sourceFiles()) {
            val path = file.relativeToOrSelf(rootDir).invariantSeparatorsPath
            for (qualifiedName in file.declaredTypeNames()) {
                val shortName = qualifiedName.substringAfterLast('.')
                val declarations = groups.getOrPut(shortName) { sortedMapOf() }
                declarations.getOrPut(qualifiedName) { sortedSetOf() }.add(path)
            }
        }

        // 同一全限定名可能由 Parcelable 的 AIDL 声明与 Java 实现共同提供，
        // 只报告存在不同全限定名的分组。
        val duplicates = groups.filterValues { it.size > 1 }
        logger.lifecycle("变体 ${variantName.get()}:")
        if (duplicates.isEmpty()) {
            // 聚合运行时也列出无冲突的变体，便于确认实际扫描的渠道范围。
            logger.lifecycle("未发现相同名字的类。")
            return
        }

        logger.lifecycle("发现相同名字的类:")
        for ((shortName, declarations) in duplicates) {
            logger.lifecycle("  $shortName:")
            for ((qualifiedName, paths) in declarations) {
                for (path in paths) {
                    logger.lifecycle("    $qualifiedName — $path")
                }
            }
        }
    }

    /** 枚举变体可见的 Java、Kotlin 与 AIDL 文件，按实际物理路径去重。 */
    private fun sourceFiles(): Set<File> {
        val files = linkedSetOf<File>()
        for ((module, sourceSets) in projectSourceSets()) {
            val roots = module.javaDirs(sourceSets) + module.aidlDirs(sourceSets)
            module.files(roots).asFileTree.matching { it.include("**/*.java", "**/*.kt", "**/*.aidl") }
                .forEach { files.add(it.canonicalFile) }
        }
        return files
    }
}
