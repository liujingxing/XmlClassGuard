package com.xml.guard.utils

import java.io.File

private val javaTypes = setOf("class", "interface", "enum", "record")
private val kotlinTypes = setOf("class", "interface", "object")
private val aidlTypes = setOf("interface", "parcelable", "union", "enum")

/**
 * 读取 Java、Kotlin 或 AIDL 文件，返回其中顶层类型的全限定名。默认包中的类型直接使用短名。
 * Kotlin 文件可以声明多个与文件名不同的类型。typealias 和编译器合成的文件类没有独立的源码类型声明。
 * 这里扫描源码文本，不解析符号或 Java 的 Unicode 转义预处理。其他扩展名返回空集合。
 */
internal fun File.declaredTypeNames(): Set<String> {
    val keywords = when (extension) {
        "java" -> javaTypes // @interface 的类型名同样跟在 interface 后。
        "kt" -> kotlinTypes // enum class、annotation class、fun interface 最终都以对应声明关键字引出名称。
        "aidl" -> aidlTypes // 同时覆盖 parcelable 的前置声明和带字段的定义。
        else -> return emptySet()
    }
    val tokens = readText().topLevelTokens(extension == "kt")
    val packageParts = mutableListOf<String>()
    var index = tokens.indexOf("package")
    if (index >= 0) {
        // Kotlin 包声明可以省略分号，只沿着“名称.名称”读取，避免把下一行声明误当成包名。
        while (true) {
            val part = tokens.getOrNull(index + 1)?.identifierName() ?: break
            packageParts.add(part)
            index += 2
            if (tokens.getOrNull(index) != ".") break
        }
    }
    val packageName = packageParts.joinToString(".")
    val result = linkedSetOf<String>()
    for ((position, token) in tokens.withIndex()) {
        if (token !in keywords) continue
        // Java 的 T.class 和 Kotlin 的 T::class 都是类字面量。匿名 object 后面的冒号也不能作为类型名。
        val previous = tokens.getOrNull(position - 1)
        if (previous == "." || previous == ":") continue
        val name = tokens.getOrNull(position + 1)?.identifierName() ?: continue
        // AIDL 允许 parcelable Outer.Inner 这种引用内部类型的前置声明，不能把 Outer 误报为顶层声明。
        if (extension == "aidl" && tokens.getOrNull(position + 2) == ".") continue
        result.add(if (packageName.isEmpty()) name else "$packageName.$name")
    }
    return result
}

/** 词法扫描已经划分标识符与标点。反引号名称取正文，用于还原 Kotlin 允许的特殊包名和类名。 */
private fun String.identifierName(): String? = when {
    startsWith('`') && endsWith('`') && length > 2 -> substring(1, lastIndex)
    Character.isJavaIdentifierStart(codePointAt(0)) -> this
    else -> null // 顶层代码中也可能出现 object : Type 等只有关键字、没有名字的表达式。
}

/** 只保留最外层的标识符与标点。作用域、参数及注解实参中的类型不属于文件的顶层声明。 */
private fun String.topLevelTokens(kotlin: Boolean): List<String> {
    val tokens = mutableListOf<String>()
    var index = 0
    while (index < length) {
        val char = this[index]
        val skipped = nonCodeEnd(index, kotlin)
        when {
            skipped > index -> {
                // 反引号标识符也必须整体跳过，其中的括号没有结构意义，但其原名仍可用于声明。
                if (kotlin && char == '`') tokens.add(substring(index, skipped))
                index = skipped
            }
            char == '{' || char == '(' || char == '[' -> {
                tokens.add(char.toString())
                index = groupEnd(index, kotlin)
            }
            Character.isJavaIdentifierStart(codePointAt(index)) -> {
                // 以 Unicode 码点越过完整标识符，补充平面字符在 JVM 字符串中占两个位置。
                val start = index
                do {
                    index += Character.charCount(codePointAt(index))
                } while (index < length && Character.isJavaIdentifierPart(codePointAt(index)))
                tokens.add(substring(start, index))
            }
            else -> {
                // 保留点号、冒号等分隔符以区别限定名和类字面量，空白仅用于分隔词。
                if (!char.isWhitespace()) tokens.add(char.toString())
                index++
            }
        }
    }
    return tokens
}

/** 返回注释、引号内容或反引号标识符的结束位置（不含）。普通代码返回原位置。 */
private fun String.nonCodeEnd(start: Int, kotlin: Boolean): Int = when {
    startsWith("//", start) -> indexOfAny(charArrayOf('\r', '\n'), start + 2).let { if (it < 0) length else it }
    startsWith("/*", start) -> blockCommentEnd(start, kotlin)
    this[start] == '"' || this[start] == '\'' -> quotedEnd(start, kotlin)
    kotlin && this[start] == '`' -> indexOf('`', start + 1).let { if (it < 0) length else it + 1 }
    else -> start
}

/** 跳过块注释。Kotlin 允许注释嵌套，Java 和 AIDL 以第一个结束标记为界。 */
private fun String.blockCommentEnd(start: Int, kotlin: Boolean): Int {
    var depth = 1
    var index = start + 2
    while (index < length) {
        when {
            kotlin && startsWith("/*", index) -> {
                depth++
                index += 2
            }
            startsWith("*/", index) -> {
                depth--
                index += 2
                if (depth == 0) return index
            }
            else -> index++
        }
    }
    return length // 未闭合的注释剩余部分不作为源码扫描。
}

/** 跳过字符、字符串和三引号文本。Kotlin 模板内允许出现带引号的表达式，要先越过整个插值。 */
private fun String.quotedEnd(start: Int, kotlin: Boolean): Int {
    val quote = this[start]
    val triple = startsWith("\"\"\"", start)
    var index = start + if (triple) 3 else 1
    while (index < length) {
        when {
            this[index] == '\\' && !(kotlin && triple) -> index += 2 // Kotlin 原始字符串保留反斜杠。
            kotlin && quote == '"' && startsWith("\${", index) -> index = groupEnd(index + 1, kotlin)
            triple && startsWith("\"\"\"", index) -> {
                // 原始字符串结尾可以紧邻正文中的引号，一并越过连续引号后再扫描代码。
                index += 3
                while (index < length && this[index] == '"') index++
                return index
            }
            !triple && this[index] == quote -> return index + 1
            else -> index++
        }
    }
    return length // 未闭合的文本不应产生尾部的伪声明。
}

/** 从已知左括号跳到其配对右括号之后，忽略字符串和注释中的括号。也用于跳过 Kotlin 模板表达式。 */
private fun String.groupEnd(start: Int, kotlin: Boolean): Int {
    val opening = this[start]
    val closing = when (opening) {
        '(' -> ')'
        '[' -> ']'
        else -> '}'
    }
    var depth = 1
    var index = start + 1
    while (index < length) {
        val skipped = nonCodeEnd(index, kotlin)
        if (skipped > index) {
            index = skipped
            continue
        }
        when (this[index++]) {
            opening -> depth++
            closing -> if (--depth == 0) return index
        }
    }
    return length // 不完整的源码没有可信的结束边界，避免把内层声明计入顶层。
}
