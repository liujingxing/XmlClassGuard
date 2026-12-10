package com.xml.guard.model

/**
 * 记录从一个 XML 节点识别出的类引用，供更新 XML 和生成源码替换表时使用。
 *
 * @property classPath 类路径。Manifest 中以点开头的名称由调用方先补齐包名。
 * @property hasAction 导航中的 Fragment 含有子节点时置为 true，用于追踪 Safe Args 的 Directions 类。
 * @property fromImportNode 引用来自数据绑定的 import 时置为 true，同时更新表达式里的类短名。
 *
 * User: ljx
 * Date: 2023/6/16
 * Time: 11:28
 */
class ClassInfo(
    val classPath: String,
    val hasAction: Boolean = false,
    val fromImportNode: Boolean = false
)
