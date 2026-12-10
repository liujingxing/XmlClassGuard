package com.xml.guard.utils

import java.io.File
import java.util.regex.Pattern


private val classPattern = Pattern.compile("class\\s+([_a-zA-Z-0-9]+)[\\s(]")
private val funPattern = Pattern.compile("(fun|fun\\s.*)\\s([._a-zA-Z0-9]+)\\s*\\(")
private val fieldPattern = Pattern.compile("va[lr]\\s+([._a-zA-Z0-9]+)[\\s:]+")
private val jvmFileNamePattern = Pattern.compile("@file\\s*:\\s*JvmName\\s*[(]\\s*\"(.+)\\s*\"[)]")
private val docOrCommentPattern = Pattern.compile("(/[*][\\s\\S]*?[*]/)|(//.*\n)")

/**
 * 从 Kotlin 源码文本中提取改包时需要同步更新的顶层声明和 JVM 文件类名称。
 *
 * @param file 待扫描的源码文件。Java 文件跳过解析，保留空结果。
 * @param filename 文件内主类当前使用的短名。在磁盘已改名而声明尚未改写时，应传入声明中的旧名。
 *
 * User: ljx
 * Date: 2023/6/24
 * Time: 16:27
 *
 * 这里用正则和大括号计数处理源码。字符串里的注释标记、括号或声明关键字也可能被识别为语法。
 */
class KtFileParser(file: File, filename: String) {

    private val topClassNames = mutableListOf<String>()
    val topFunNames = mutableListOf<String>()
    val topFieldNames = mutableListOf<String>()
    var jvmName: String? = null

    init {
        // Java 代码没有这里需要追踪的 Kotlin 顶层声明，同一个调用入口可以处理两种源码文件。
        if (file.name.endsWith("kt")) {
            try {
                var content = file.readText()
                val matcher = jvmFileNamePattern.matcher(content)
                // 有文件级 JvmName 时，Java 调用方使用注解给定的名称。缺少注解时保留 null。
                if (matcher.find()) {
                    jvmName = matcher.group(1).trim()
                }
                content = content.removeAllDocsAndComments()
                content = content.removeAllBody()

                topClassNames.addAll(content.findClassNames())
                topFunNames.addAll(content.findFunNames())
                topFieldNames.addAll(content.findFieldNames())
                // 与文件同名的主类由类映射处理，避免将它误列为“只迁移包名”的顶层声明。
                topClassNames.remove(filename)
            } catch (t: Throwable) {
                // 将文件路径附到异常上，便于在多个渠道源码根之间定位无法解析的文件。
                throw IllegalArgumentException("$file parser fail", t)
            }
        }
    }

    /** 按类、函数、属性的顺序返回收集到的顶层短名，供调用方为它们建立包名替换。 */
    fun getTopClassOrFunOrFieldNames(): List<String> {
        val answers = mutableListOf<String>()
        answers.addAll(topClassNames)
        answers.addAll(topFunNames)
        answers.addAll(topFieldNames)
        return answers;
    }
}


/** 从已去掉注释和声明体的文本中提取正则能识别的类名，返回可移除主类名的列表。 */
private fun String.findClassNames(): MutableList<String> {
    val classNames = mutableListOf<String>()
    var index = 0
    while (true) {
        val matcher = classPattern.matcher(this)
        // 从上一个声明结尾继续查找，避免同一个类被反复收集。扫描到结尾时退出。
        if (matcher.find(index)) {
            val classname = matcher.group(1)
            classNames.add(classname)
            index = matcher.end()
        } else {
            break
        }
    }
    return classNames
}

/** 从已精简的顶层声明中收集函数名。扩展函数只保留最后一段函数名，去掉接收者类型。 */
private fun String.findFunNames(): List<String> {
    val funNames = mutableListOf<String>()
    var index = 0
    while (true) {
        val matcher = funPattern.matcher(this)
        // 找到声明后移到匹配末尾，下次从后续文本继续。没有后续匹配时返回已收集的名称。
        if (matcher.find(index)) {
            val names = matcher.group(2).split('.')  //拆分扩展方法
            funNames.add(names.last())
            index = matcher.end()
        } else {
            break
        }
    }
    return funNames
}

/** 收集顶层 val 和 var 的短名，扩展属性使用接收者类型之后的那一段名称。 */
private fun String.findFieldNames(): List<String> {
    val fieldNames = mutableListOf<String>()
    var index = 0
    while (true) {
        val matcher = fieldPattern.matcher(this)
        // 每次成功匹配只消费一个声明。再也找不到 val 或 var 声明时结束。
        if (matcher.find(index)) {
            val names = matcher.group(1).split('.') //拆分扩展属性
            fieldNames.add(names.last())
            index = matcher.end()
        } else {
            break
        }
    }
    return fieldNames
}


/** 逐段删除正则匹配的块注释和行注释，避免注释中的示例声明进入后续的顶层名字表。 */
private fun String.removeAllDocsAndComments(): String {
    var content = this
    var index = 0
    while (true) {
        val matcher = docOrCommentPattern.matcher(content)
        // 删除会使后面的文本向前移动，从删除位置重新查找，避免错过相邻注释。
        if (matcher.find(index)) {
            index = matcher.start()
            content = content.removeRange(index, matcher.end())
        } else {
            break
        }
    }
    return content
}

/** 删除成对大括号包围的代码块，让后续正则主要看到顶层声明。输入需要包含配对的大括号。 */
private fun String.removeAllBody(): String {
    var content = this
    var index = 0
    while (true) {
        val newIndex = content.indexOf('{', index)
        // 剩余文本没有新的左括号时，当前文本已经可以交给声明提取器。
        if (newIndex == -1) break
        content = content.removeBody(newIndex)
        index = newIndex
    }
    return content
}

/** 从 [startIndex] 处的左大括号开始，删除整个嵌套代码块（含两端括号）。负下标返回原文本。 */
private fun String.removeBody(startIndex: Int): String {
    if (startIndex < 0) return this
    var endIndex = -1
    var level = 0
    val charArray = toCharArray()
    for (i in startIndex until charArray.size) {
        val char = charArray[i]
        // 嵌套层次由左右括号共同维护。中间层的右括号只关闭内层代码块。
        if (char == '{') {
            level++
        } else if (char == '}') {
            level--
        }
        // 第一次回到零时才遇到与起始左括号配对的右括号，记录它并停止扫描。
        if (level == 0) {
            endIndex = i
            break
        }
    }
    return removeRange(startIndex, endIndex + 1)
}
