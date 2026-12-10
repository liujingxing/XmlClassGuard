package com.xml.guard.tasks

import com.bytedance.android.plugin.extensions.AabResGuardExtension
import com.tencent.gradle.AndResGuardExtension
import com.xml.guard.model.aabResGuard
import com.xml.guard.model.andResGuard
import com.xml.guard.utils.findLayoutDirs
import com.xml.guard.utils.findXmlDirs
import com.xml.guard.utils.isAndroidProject
import groovy.util.Node
import groovy.xml.XmlParser
import org.gradle.api.DefaultTask
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.Collections
import javax.inject.Inject

/**
 * 收集约束布局按名称引用的 ID，使资源混淆器保留这些名称。
 * [variantName] 决定要扫描的布局目录，[extensionName] 决定要写入的资源插件及白名单格式。
 *
 * User: ljx
 * Date: 2022/4/3
 * Time: 20:17
 */
open class FindConstraintReferencedIdsTask @Inject constructor(
    private val extensionName: String,
    private val variantName: String,
) : DefaultTask() {

    init {
        group = "guard"
    }

    /** 从根工程的 Android 子模块收集 ID，合并到当前应用的资源混淆白名单，保留用户已有条目。 */
    @TaskAction
    fun execute() {
        val layoutDirs = mutableListOf<File>()
        project.rootProject.subprojects {
            // 只有 Android 模块能提供该变体的 res/layout 目录，普通 JVM 模块无需参与。
            if (it.isAndroidProject()) {
                layoutDirs.addAll(it.findLayoutDirs(variantName))
            }
        }
        val set = findReferencedIds(layoutDirs)
        println("ids size is ${set.size} \n$set")
        val extension = project.extensions.getByName(extensionName)
        // 两个资源插件各自定义了扩展类型，同时核对名称和类型才能写入对应白名单。
        val whiteList =
            if (andResGuard == extensionName && extension is AndResGuardExtension) {
                extension.whiteList
            } else if (aabResGuard == extensionName && extension is AabResGuardExtension) {
                extension.whiteList
            } else {
                // 开启集成后拿到意外的扩展类型时立即失败，避免打包时静默丢掉 ID。
                throw IllegalArgumentException("extensionName is $extensionName")
            }
        (whiteList as MutableCollection<String>).addAll(set)
    }

    /** 遍历 [layoutDirs] 下的布局 XML，将不同模块、资源限定符目录里重复出现的 ID 合并为一项。 */
    private fun findReferencedIds(layoutDirs: List<File>): Collection<String> {
        val set = HashSet<String>()
        layoutDirs
            .flatMap {
                val listFiles: Array<File>? = it.listFiles { file -> file.name.endsWith(".xml") }
                // 目录不存在或无法列出时没有候选文件，其余目录继续扫描。
                listFiles?.toMutableList() ?: Collections.emptyList()
            }.forEach { layoutFile ->
                set.addAll(layoutFile.findReferencedIds())
            }
        return set
    }

    /** 提取当前布局所有层级的 `app:constraint_referenced_ids`，将逗号分隔的名称转换为白名单条目。 */
    private fun File.findReferencedIds(): Set<String> {
        val set = HashSet<String>()
        val childrenList = XmlParser(false, false).parse(this).breadthFirst()
        for (children in childrenList) {
            // 遍历结果可能包含文本，只有 XML 元素有待查询的属性。
            val childNode = children as? Node ?: continue
            val ids = childNode.attribute("app:constraint_referenced_ids")?.toString()
            // 大多数 View 没有此属性，空属性同样不会引用任何 ID。
            if (ids.isNullOrBlank()) continue
            ids.split(",").forEach {
                val id = it.trim()
                // 忽略尾随逗号或连续逗号产生的空项，避免生成没有资源名的规则。
                if (id.isNotEmpty()) {
                    // AabResGuard 用通配符匹配包前缀，AndResGuard 接受以 R.id 开头的资源名。
                    set.add(if (aabResGuard == extensionName) "*.R.id.${id}" else "R.id.${id}")
                }
            }
        }
        return set
    }
}



