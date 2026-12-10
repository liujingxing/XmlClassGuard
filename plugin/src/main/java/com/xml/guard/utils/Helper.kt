package com.xml.guard.utils

import java.io.File
import java.util.regex.Pattern

/**
 * User: ljx
 * Date: 2022/3/22
 * Time: 10:31
 */

/** 包名生成器可能产生的 Java/Kotlin 保留词；映射校验也使用相同集合。 */
private val packageNameBlackList = hashSetOf(
    "in", "is", "as", "if", "do", "by", "new", "try", "int", "for", "out", "var", "val", "fun",
    "byte", "void", "this", "else", "case", "open", "enum", "true", "false", "inner", "unit",
    "null", "char", "long", "super", "while", "break", "float", "final", "short", "const",
    "throw", "class", "catch", "return", "static", "import", "assert", "inline", "reified",
    "object", "sealed", "vararg", "suspend",
    "double", "native", "extends", "switch", "public", "package", "throws", "continue",
    "noinline", "lateinit", "internal", "companion",
    "default", "finally", "abstract", "private", "protected", "implements", "interface",
    "strictfp", "transient", "boolean", "volatile", "instanceof", "synchronized", "constructor"
)

/** Android 资源和 Data Binding 的生成类占用这些短名称，混淆用户类时须避开。 */
private val classNameBlackList = hashSetOf("R", "BR")


/** 检查候选简单类名是否与保留的生成类名完全相同，比较区分大小写。 */
fun String.inClassNameBlackList() = this in classNameBlackList

/** 检查候选包名字符串是否是列表中的完整保留词；不对点分包名逐段拆分。 */
fun String.inPackageNameBlackList() = this in packageNameBlackList


/** 找到源码文本中的 package 声明行，以便把新增 import 插入声明之后。 */
private val packagePattern = Pattern.compile("\\s*package\\s+(.*)")

/**
 * 在 Java/Kotlin 源文件中为仍使用简单名的 R、BR、BuildConfig 补上 [newPackage] 下的 import。
 * 移动源码包或修改 namespace 后，原先依赖同包可见性的引用需要显式导入。检测使用词边界，
 * 调用方应传入含 package 声明的源码；缺少声明时无法定位插入点。
 */
fun File.insertImportXxxIfAbsent(newPackage: String) {
    val text = readText()
    val importR = "import $newPackage.R"
    val importBR = "import $newPackage.BR"
    val importBuildConfig = "import $newPackage.BuildConfig"
    // R 的短名被使用且目标 import 尚不存在时才添加，防止重复执行生成相同 import。
    val needImportR = text.findWord("R.") != -1 && text.findWord(importR) == -1
    // BR 是 Data Binding 的独立生成类，是否需要导入要与 R 分别判断。
    val needImportBR = text.findWord("BR.") != -1 && text.findWord(importBR) == -1
    // 只在源码实际使用 BuildConfig 成员时引入该生成类。
    val needImportBuildConfig = text.findWord("BuildConfig.") != -1 &&
            text.findWord(importBuildConfig) == -1

    // 三种导入均无需补充时不重写文件，保留内容和时间戳。
    if (!needImportR && !needImportBR && !needImportBuildConfig) return
    val builder = StringBuilder()
    val matcher = packagePattern.matcher(text)
    // 只有找到 package 行才会填充 builder；若需要导入却无 package 行，末尾会写出空文本。
    if (matcher.find()) {
        val packageStatement = matcher.group()
        val packageIndex = text.indexOf(packageStatement)
        // 许可证、文件注解等可以位于 package 前，按原样保留此前缀。
        if (packageIndex > 0) {
            builder.append(text.substring(0, packageIndex))
        }
        builder.append(text.substring(packageIndex, packageIndex + packageStatement.length))
        builder.append("\n\n")
        // 各导入分别追加，文件可能同时使用 R、BR 和 BuildConfig。Java 导入需要分号。
        if (needImportR) {
            builder.append(importR)
            if (name.endsWith(".java")) {
                builder.append(";")
            }
            builder.append("\n")
        }

        // Data Binding 模块补 BR；未用到 BR 的普通模块不产生该依赖。
        if (needImportBR) {
            builder.append(importBR)
            if (name.endsWith(".java")) {
                builder.append(";")
            }
            builder.append("\n")
        }

        // 补齐 BuildConfig 后，原先的 import 和类声明仍在新导入之后。
        if (needImportBuildConfig) {
            builder.append(importBuildConfig)
            if (name.endsWith(".java")) {
                builder.append(";")
            }
            builder.append("\n")
        }
        builder.append(text.substring(packageIndex + packageStatement.length))
    }
    writeText(builder.toString())
}
