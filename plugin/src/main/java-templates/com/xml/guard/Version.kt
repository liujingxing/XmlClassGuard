@file:JvmName("Version")

package com.xml.guard

/**
 * 插件启动日志使用的版本常量。`copyJavaTemplates` 以 `gradle.properties` 中的
 * `plugin_version` 展开占位符，再将生成的 Kotlin 源码加入编译。
 *
 * User: ljx
 * Date: 2022/03/27
 * Time: 21:29
 */
const val version = "$projectVersion"
