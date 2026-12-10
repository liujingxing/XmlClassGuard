package com.xml.guard.tasks

import com.xml.guard.entensions.GuardExtension
import com.xml.guard.utils.findPackage
import com.xml.guard.utils.findXmlDirs
import com.xml.guard.utils.insertImportXxxIfAbsent
import com.xml.guard.utils.manifestFiles
import com.xml.guard.utils.referenceDirs
import com.xml.guard.utils.replaceWords
import org.gradle.api.Project
import org.gradle.api.tasks.TaskAction
import java.io.File
import javax.inject.Inject

/**
 * 修改匹配模块的 namespace，更新所选源集中与原 namespace 关联的 XML 和生成类引用。
 * 类的声明包和源文件位置由各自的源码决定，任务保留组件原有的完整类名。
 *
 * User: ljx
 * Date: 2022/2/25
 * Time: 19:06
 */
abstract class PackageChangeTask @Inject constructor(
    private val guardExtension: GuardExtension,
) : VariantSourceTask() {

    // 兼容 Groovy 方法调用和两种 DSL 的赋值语法，最后一组仅捕获插件写在字面量旁的迁移来源。
    private val namespaceDeclaration = Regex(
        """\bnamespace(\s*=\s*|\s+)(['"])([^'"\r\n]+)\2(?:[ \t]*/\* XmlClassGuard original namespace: ([^\s*]+) \*/)?"""
    )

    /** 读取旧 namespace 到新 namespace 的映射，并在本次变体所涉及的每个模块内应用匹配项。 */
    @TaskAction
    fun execute() {
        val packageExtension = guardExtension.packageChange
        // 包名配置是可选项，没有映射就无需遍历项目依赖和源文件。
        if (packageExtension.isEmpty()) return
        for ((module, sourceSets) in projectSourceSets()) {
            module.changePackage(sourceSets, packageExtension)
        }
    }

    /**
     * 根据 [map] 判断当前模块是否需要迁移，更新其构建文件和 [sourceSets] 中的引用。
     * namespace 属于整个模块。若另一构建类型已改过它，本次仍需要处理之前未选中的渠道文件。
     */
    private fun Project.changePackage(sourceSets: Set<String>, map: Map<String, String>) {
        val namespace = findPackage()
        // 与源、目标 namespace 都无关的依赖模块无需扫描文件。
        if (namespace !in map && namespace !in map.values) return
        // 从前一次确实改写过的模块恢复源包。没有记录时，只有当前 namespace 命中源包才执行。
        val oldPackage = buildFile.recordedSourcePackage(namespace, map) ?: namespace
        val newPackage = map[oldPackage] ?: return
        manifestFiles(sourceSets).forEach { it.modifyManifestFile(oldPackage, newPackage) }
        // 变体共用一份构建文件，后续执行只需补齐引用。由根工程配置的模块可能没有自己的构建文件。
        if (namespace == oldPackage && oldPackage != newPackage && buildFile.isFile) {
            buildFile.modifyBuildGradleFile(oldPackage, newPackage)
        }
        files(findXmlDirs(sourceSets, "layout")).asFileTree.forEach { it.modifyLayoutXml(oldPackage) }

        // namespace 决定 R 等生成类所在的包，业务类自身的 package 声明和位置保持原样。
        val javaDirs = referenceDirs(sourceSets)
        val sourceFiles = files(javaDirs).asFileTree.matching { it.include("**/*.java", "**/*.kt") }
        sourceFiles.forEach { javaFile ->
            javaFile.updateText {
                it.replaceWords("$oldPackage.R", "$newPackage.R")
                    .replaceWords("$oldPackage.BR", "$newPackage.BR")
                    .replaceWords("$oldPackage.BuildConfig", "$newPackage.BuildConfig")
                    .replaceWords("$oldPackage.databinding", "$newPackage.databinding")
            }
        }

        // 原 namespace 直属包内可直接使用 R 等类的简单名，生成包变更后这些 Java、Kotlin 文件需要显式导入。
        val oldPackagePath = oldPackage.replace(".", File.separator)
        javaDirs.forEach { root ->
            File(root, oldPackagePath).listFiles { it.isFile && (it.extension == "kt" || it.extension == "java") }?.forEach { file ->
                file.insertImportXxxIfAbsent(newPackage)
            }
        }
    }

    /** 从当前模块的构建文件恢复已迁移的源包，来源和目标必须仍与 [map] 及实际 [namespace] 一致。 */
    private fun File.recordedSourcePackage(namespace: String, map: Map<String, String>): String? {
        // 初次迁移及没有自身构建文件的模块均不需要查找历史记录。
        if (namespace !in map.values || !isFile) return null
        return namespaceDeclaration.findAll(readText()).firstNotNullOfOrNull { declaration ->
            val origin = declaration.groups[4]?.value
            // 记录必须紧邻当前目标字面量，且当前规则仍把该源包映射到此目标，过期或无记录的声明直接跳过。
            origin?.takeIf { declaration.groupValues[3] == namespace && map[it] == namespace }
        }
    }

    /** 改写 [oldPackage] 的 namespace 声明并紧随字面量记录来源，块注释允许同一行继续包含其他 DSL 语句。 */
    private fun File.modifyBuildGradleFile(oldPackage: String, newPackage: String) = updateText {
        namespaceDeclaration.replace(it) { declaration ->
            // 包名需完整匹配，避免误改同一脚本下的其他 namespace 声明或前缀相同的包名。
            if (declaration.groupValues[3] != oldPackage) return@replace declaration.value
            // 赋值和 Groovy 方法调用保留各自的语法，同时替换整个已匹配的记录以免注释堆积。
            val value = if ('=' in declaration.groupValues[1]) """namespace = "$newPackage"""" else "namespace '$newPackage'"
            "$value /* XmlClassGuard original namespace: $oldPackage */"
        }
    }

    /** 将 Manifest 的旧 package 属性更新为 [newPackage]，同时按 [oldPackage] 展开相对组件名以指向原业务类。 */
    private fun File.modifyManifestFile(oldPackage: String, newPackage: String) = updateText {
        it.replaceWords("""package="$oldPackage"""", """package="$newPackage"""")
            .replaceWords("""android:name=".""", """android:name="$oldPackage.""")
    }

    /** 将布局中以点开头的预览上下文和 LayoutManager 类名按 [oldPackage] 补全，保留它们指向的原始类。 */
    private fun File.modifyLayoutXml(oldPackage: String) = updateText {
        it.replaceWords("""tools:context=".""", """tools:context="$oldPackage.""")
            .replaceWords("""app:layoutManager=".""", """app:layoutManager="$oldPackage.""")
    }

    /** 把当前文件全文交给 [transform]，只有文本发生变化才落盘，避免重复执行更新文件时间。 */
    private inline fun File.updateText(transform: (String) -> String) {
        val original = readText()
        val updated = transform(original)
        if (updated != original) writeText(updated)
    }
}
