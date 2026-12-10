package com.xml.guard.entensions

import java.io.File

/**
 * `xmlClassGuard` DSL。资源白名单默认关闭，源码改写任务由调用者显式执行。
 *
 * User: ljx
 * Date: 2022/3/2
 * Time: 12:46
 */
open class GuardExtension {

    /**
     * 扫描布局的 `constraint_referenced_ids` 并加入 AndResGuard 白名单。
     * 启用后对应变体必须提供 AndResGuard 的资源混淆任务。
     */
    var findAndConstraintReferencedIds = false

    /**
     * 扫描布局的 `constraint_referenced_ids` 并加入 AabResGuard 白名单。
     * 启用后对应变体必须提供 AabResGuard 的资源混淆任务。
     */
    var findAabConstraintReferencedIds = false

    /** 类名混淆的映射读写文件。省略时使用应用模块下的 `xml-class-mapping.txt`。 */
    var mappingFile: File? = null

    /** 从原 namespace 到目标 namespace 的映射，用于匹配和更新模块包配置及生成类引用。 */
    var packageChange = HashMap<String, String>()

    /** 从原源码包到目标包的映射，目录移动任务用它同步文件路径、包声明和引用。 */
    var moveDir = HashMap<String, String>()
}
