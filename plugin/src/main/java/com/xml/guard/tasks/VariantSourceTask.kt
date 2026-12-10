package com.xml.guard.tasks

import com.xml.guard.utils.androidProjects
import com.xml.guard.utils.sourceSetsForVariant
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional

/**
 * 为扫描或改写源码的任务提供变体范围，单渠道任务和按构建类型执行的任务都使用此范围。
 *
 * - Author: ljx
 * - Date: 2026-12-10
 * - Time: 11:03:48 (UTC+08:00)
 * - AI Tool: OpenAI Codex
 * - AI Model: `gpt-6.2-sol`
 */
abstract class VariantSourceTask : DefaultTask() {

    /** 同一任务中的变体共享构建类型；保留 Variant API 允许无构建类型的情况。 */
    @get:Optional
    @get:Input
    abstract val buildTypeName: Property<String>

    /** 每个启用变体保存一组“维度名到 flavor 名”的映射，供依赖模块按自己的维度顺序选源集。 */
    @get:Input
    abstract val variantFlavors: ListProperty<Map<String, String>>

    init {
        group = "guard"
    }

    /**
     * 将任务选中的变体转换成“模块到源集名称”的映射，供子类枚举实际文件。
     * 先按单个变体查找项目依赖，再在每个模块内合并名称，某个渠道专属的依赖只收集能访问它的变体。
     */
    protected fun projectSourceSets(): Map<Project, Set<String>> {
        val projectSourceSets = mutableMapOf<Project, MutableSet<String>>()
        for (flavors in variantFlavors.get()) {
            val moduleSources = mutableMapOf<Project, Set<String>>()
            /** 依赖遍历和文件枚举复用同一组本地源集，避免两者对组合变体的选择不一致。 */
            fun sourceSetsFor(module: Project): Set<String> = moduleSources.getOrPut(module) {
                module.sourceSetsForVariant(buildTypeName.orNull, flavors)
            }
            for (module in project.androidProjects(::sourceSetsFor)) {
                // 多个变体可能共享 main 或构建类型源集，集合可避免同一模块的源集被重复处理。
                projectSourceSets.getOrPut(module) { mutableSetOf() }.addAll(sourceSetsFor(module))
            }
        }
        return projectSourceSets
    }
}
