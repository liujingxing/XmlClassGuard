package com.xml.guard.tasks

import com.xml.guard.entensions.GuardExtension
import com.xml.guard.utils.aidlDirs
import com.xml.guard.utils.findPackage
import com.xml.guard.utils.findXmlDirs
import com.xml.guard.utils.insertImportXxxIfAbsent
import com.xml.guard.utils.manifestFiles
import com.xml.guard.utils.referenceDirs
import com.xml.guard.utils.replaceWords
import org.gradle.api.Project
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.file.Files
import javax.inject.Inject

/**
 * 按配置将 Java、Kotlin 和 AIDL 的源包目录移到新位置，同步修改所选源集中引用这些类的文件。
 *
 * User: ljx
 * Date: 2022/2/25
 * Time: 19:06
 */
abstract class MoveDirTask @Inject constructor(
    private val guardExtension: GuardExtension,
) : VariantSourceTask() {

    /** 读取扩展中的旧包到新包规则，按模块处理当前任务所选变体及其 Android 项目依赖。 */
    @TaskAction
    fun execute() {
        val moveFile = guardExtension.moveDir
        // 插件允许只启用其他改写功能，没有移动规则时无需读取源码。
        if (moveFile.isEmpty()) return
        projectSourceSets().forEach { (project, sourceSets) -> project.moveDir(moveFile, sourceSets) }
    }

    /**
     * 在当前模块的 [sourceSets] 中应用 [moveFile]。先在原文件位置更新引用，再按每个源码根目录
     * 下的相对路径移动文件，使同名渠道实现各自留在自己的源集中。资源和 Manifest 只更新文本。
     */
    private fun Project.moveDir(moveFile: Map<String, String>, sourceSets: Set<String>) {
        val manifestPackage = findPackage()  // 相对组件名和生成类导入均以模块原来的 namespace 为基准。
        // 枚举 Manifest 时保留文件身份，自定义文件名也能应用 Manifest 的相对类名规则。
        val xmlDirs = findXmlDirs(sourceSets, "layout", "navigation", "xml")
        val manifests = manifestFiles(sourceSets)
        val moveDirs = (aidlDirs(sourceSets) + referenceDirs(sourceSets)).distinct()
        files(xmlDirs, manifests, moveDirs).asFileTree.forEach {
            it.replaceText(moveFile, manifestPackage, it in manifests)
        }

        // 以包目录为根保留下级目录结构，同一项目可以声明多个 Java、Kotlin 或 AIDL 源码根。
        moveFile.forEach { (oldPath, newPath) ->
            val oldPackagePath = oldPath.replace(".", File.separator)
            val newPackagePath = newPath.replace(".", File.separator)
            for (root in moveDirs) {
                val oldDir = File(root, oldPackagePath)
                // 不同渠道可以只有部分包，原包与目标相同的规则也不需要执行文件移动。
                if (!oldDir.isDirectory || oldPath == newPath) {
                    continue
                }
                if (oldPath == manifestPackage) {
                    // 模块 namespace 下的直属源文件原先可以直接使用 R、BuildConfig。移动前按需补上原包导入。
                    oldDir.listFiles { f -> !f.isDirectory }?.forEach { file ->
                        file.insertImportXxxIfAbsent(oldPath)
                    }
                }
                val newDir = File(root, newPackagePath)
                oldDir.allFiles().forEach { file ->
                    // 只替换当前源根内的包前缀，路径中其余同名片段保持原样。目标冲突会由 Files.move 报错。
                    val target = newDir.resolve(file.relativeTo(oldDir))
                    target.parentFile.mkdirs()
                    Files.move(file.toPath(), target.toPath())
                }
            }
        }
    }

    /** 在移动开始前递归收集当前目录下的文件，使后续移动不会改变遍历范围。无法列出的目录不产生条目。 */
    private fun File.allFiles(): List<File> {
        val files = mutableListOf<File>()
        listFiles()?.forEach {
            // 目录仅用于递归，移动时根据文件相对路径创建目标目录，空目录没有待移动的文件。
            if (it.isDirectory) {
                files.addAll(it.allFiles())
            } else {
                files.add(it)
            }
        }
        return files
    }

    /**
     * 按 [map] 替换当前文件的包引用。[isManifest] 为真时使用 [manifestPackage] 处理相对组件名。
     * 移动源码目录不改变安装包标识和模块 namespace，因此分别保护 XML 中的 targetPackage 和源码中的生成类引用。
     */
    private fun File.replaceText(map: Map<String, String>, manifestPackage: String?, isManifest: Boolean) {
        val originalText = readText()
        var replaceText = originalText
        // XML 的 targetPackage 是 Intent 指定的安装包名，先记录带引号的完整属性，替换结束后按出现顺序恢复。
        val targetPackagePattern = Regex("""android:targetPackage\s*=\s*(["']).*?\1""")
        val targetPackages = if (extension == "xml") {
            targetPackagePattern.findAll(replaceText).map { it.value }.toList().iterator()
        } else null
        map.forEach { (oldPath, newPath) ->
            replaceText =
                if (isManifest && oldPath == manifestPackage) {
                    // 组件可以写成完整类名或 .Activity，两种形式都指向移动后的类，Manifest 自身的包声明仍保留。
                    replaceText.replaceWords("$oldPath.", "$newPath.")
                        .replaceWords("""android:name=".""", """android:name="${newPath}.""")
                } else {
                    // 其他源包或文件使用通常的包名替换，词边界避免碰到仅有相同前缀的标识符。
                    replaceText.replaceWords(oldPath, newPath)
                }
            if (name.endsWith(".kt") || name.endsWith(".java")) {
                // Gradle 继续在原 namespace 下生成 R、BR、BuildConfig 和数据绑定类，恢复源码中的对应引用。
                replaceText = replaceText.replaceWords("$newPath.R", "$oldPath.R")
                    .replaceWords("$newPath.BR", "$oldPath.BR")
                    .replaceWords("$newPath.BuildConfig", "$oldPath.BuildConfig")
                    .replaceWords("$newPath.databinding", "$oldPath.databinding")
            }
        }
        if (targetPackages != null) {
            // XML 才保存了属性快照，恢复后其他字段（例如同一 Intent 的 targetClass）仍使用移动后的类路径。
            replaceText = targetPackagePattern.replace(replaceText) { targetPackages.next() }
        }
        // 共享源集或重复执行可能已经完成替换，跳过相同内容可保留文件的修改时间。
        if (replaceText != originalText) writeText(replaceText)
    }

}
