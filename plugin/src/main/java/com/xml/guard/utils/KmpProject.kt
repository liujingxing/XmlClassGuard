package com.xml.guard.utils

import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import java.io.File

/** 仅在模块应用此插件时读取 KMP 模型，让普通 Android 工程可以独立使用 XmlClassGuard。 */
internal const val KMP_ANDROID_PLUGIN = "com.android.kotlin.multiplatform.library"

/**
 * 从当前 KMP 项目的 targets 获取 AGP 的 Android library target，供后续读取 namespace 和资源开关。
 * Kotlin Gradle API 的引用集中在本文件。调用方须先确认插件类型，且项目应恰有一个匹配的 target。
 */
internal fun Project.kmpAndroidTarget(): KotlinMultiplatformAndroidLibraryTarget =
    extensions.getByType(KotlinMultiplatformExtension::class.java).targets
        .filterIsInstance<KotlinMultiplatformAndroidLibraryTarget>().single()

/**
 * 查找 Android 编译使用的 Kotlin 源集。总是纳入 main compilation，也纳入名称匹配
 * [variantName] 的 compilation。allKotlinSourceSets 会展开 dependsOn，因此 commonMain
 * 和自定义中间源集也可以提供 Android XML 中引用的类。
 */
internal fun Project.kmpAndroidSourceSets(variantName: String): Set<KotlinSourceSet> {
    val kotlin = extensions.getByType(KotlinMultiplatformExtension::class.java)
    // JVM、Native 等其他 target 的专属类不会编进 Android，不能作为 XML 类名的发现来源。
    return kotlin.targets.filter { it.platformType == KotlinPlatformType.androidJvm }
        .flatMap { target ->
            target.compilations.filter {
                // 即使调用方传 Debug 等首字母大写的名称，也能匹配插件中的小写 compilation 名。
                it.name == "main" || it.name.equals(variantName, ignoreCase = true)
            }.flatMap { it.allKotlinSourceSets }
        }.toSet()
}

/**
 * 获取 [variantName] 的 Android 类声明搜索根。Kotlin 读取配置的 srcDirs，Java 补充
 * 各源集约定的 src/<源集名>/java。只返回存在的目录，并去除共享源集产生的重复项。
 */
internal fun Project.kmpJavaDirs(variantName: String): List<File> =
    (kmpAndroidSourceSets(variantName).flatMap { it.kotlin.srcDirs } +
        kmpAndroidSourceSets(variantName).map { file("src/${it.name}/java") }).filter { it.isDirectory }.distinct()

/** 读取 Android main compilation 默认源集的 res 路径，未启用 Android 资源或目录不存在时返回空列表。 */
internal fun Project.kmpResourceDirs(): List<File> {
    // KMP Android 库可以关闭资源支持，此时不扫描碰巧存在的同名目录。
    if (!kmpAndroidTarget().androidResources.enable) return emptyList()
    val sourceSet = kmpAndroidTarget().compilations.getByName("main").defaultSourceSet
    return listOf(file("src/${sourceSet.name}/res")).filter { it.isDirectory }
}

/**
 * 按 Android main compilation 默认源集的实际名称拼出约定的 Manifest 路径。
 * KMP 库允许不提供此文件，调用者需要在读取前检查是否存在。
 */
internal fun Project.kmpManifestFile(): File {
    val sourceSet = kmpAndroidTarget().compilations.getByName("main").defaultSourceSet
    return file("src/${sourceSet.name}/AndroidManifest.xml")
}

/**
 * 将请求的依赖作用域 [names] 转为 Android main 编译涉及的每个 Kotlin 源集的配置名。
 * 使用源集自身给出的名称，使从 commonMain 或自定义中间层声明的项目依赖也能被找到。
 */
internal fun Project.kmpDependencyConfigurations(names: List<String>): List<String> =
    kmpAndroidSourceSets("main").flatMap { sourceSet ->
        names.mapNotNull {
            when (it) {
                // api 声明可向使用方公开的依赖，implementation 声明该源集实现所需的依赖。
                "api" -> sourceSet.apiConfigurationName
                "implementation" -> sourceSet.implementationConfigurationName
                // 未支持的作用域不会构造猜测的配置名，mapNotNull 会丢弃该项。
                else -> null
            }
        }
    }.distinct()

/**
 * 收集模块内全部 Kotlin 源集的引用更新路径，包括其他平台和测试源集。
 * Android 可见的共享类型改名后，这些源集内的 import、expect/actual 声明也可能需要同步；
 * 它们作为改写范围，与用于发现 Android 类的 [kmpJavaDirs] 范围不同。
 */
internal fun Project.kmpReferenceDirs(): List<File> {
    val sourceSets = extensions.getByType(KotlinMultiplatformExtension::class.java).sourceSets
    return (sourceSets.flatMap { it.kotlin.srcDirs } +
        sourceSets.map { file("src/${it.name}/java") }).filter { it.isDirectory }.distinct()
}
