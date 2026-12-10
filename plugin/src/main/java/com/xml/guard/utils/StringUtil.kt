package com.xml.guard.utils

import java.util.regex.Pattern
import kotlin.math.pow

/**
 * User: ljx
 * Date: 2022/3/1
 * Time: 17:31
 */

/** 去掉最后一个点及其后缀，例如将 MainActivity.kt 转为 MainActivity。没有点号时保留整个名称。 */
fun String.removeSuffix(): String {
    val index = lastIndexOf(".")
    return if (index == -1) this else substring(0, index)
}

/** 返回包含最后一个点的后缀，例如 .kt。没有点号时返回空字符串。 */
fun String.getSuffix(): String {
    val index = lastIndexOf(".")
    return if (index == -1) "" else substring(index)
}

/** 取限定类名最后一个点之前的部分作为包路径。没有点号时保留传入的名称。 */
fun String.getDirPath(): String {
    val index = lastIndexOf(".")
    return if (index == -1) this else substring(0, index)
}


/**
 * 返回首次通过 [isWord] 边界检查的 [word] 起始位置，找不到时返回 -1。
 * [word] 需非空。[ignoreCase] 影响子串匹配，标识符边界继续按相邻字符判断。
 */
fun String.findWord(
    word: String,
    ignoreCase: Boolean = false
): Int {
    var occurrenceIndex: Int = indexOf(word, 0, ignoreCase)
    // 连普通子串都不存在时，无需逐个检查标识符边界。
    if (occurrenceIndex < 0) return -1

    val oldValueLength = word.length
    val searchStep = oldValueLength.coerceAtLeast(1)

    do {
        // 例如查找 R. 时跳过 SomeR.，从下一个候选位置继续搜索。
        if (isWord(occurrenceIndex, word)) {
            return occurrenceIndex
        }
        // 到达末尾后没有更靠后的起点，后面会统一返回未找到。
        if (occurrenceIndex >= length) break
        occurrenceIndex = indexOf(word, occurrenceIndex + searchStep, ignoreCase)
    } while (occurrenceIndex > 0)
    return -1
}

/**
 * 将全文中符合 [isWord] 边界的非空 [oldValue] 替换为 [newValue]，更长标识符中的同名片段原样保留。
 * 遍历原字符串中的候选位置，因此新写入的字符不会再次参与本次替换。
 */
fun String.replaceWords(
    oldValue: String,
    newValue: String,
    ignoreCase: Boolean = false
): String {
    var occurrenceIndex: Int = indexOf(oldValue, 0, ignoreCase)
    // 类名或包名通常只在少数文件中出现。完全不匹配时直接返回原字符串，省去缓冲区分配。
    if (occurrenceIndex < 0) return this

    val oldValueLength = oldValue.length
    val searchStep = oldValueLength.coerceAtLeast(1)
    val newLengthHint = length - oldValueLength + newValue.length
    // 按第一次替换预估构造器容量。负数表示长度计算溢出，结果无法用这个容量表示。
    if (newLengthHint < 0) throw OutOfMemoryError()
    val stringBuilder = StringBuilder(newLengthHint)

    var i = 0
    do {
        // i 指向尚未复制的原文。边界合格时复制前缀并写新值，否则连同原候选一并复制。
        if (isWord(occurrenceIndex, oldValue)) {
            stringBuilder.append(this, i, occurrenceIndex).append(newValue)
        } else {
            stringBuilder.append(this, i, occurrenceIndex + oldValueLength)
        }
        i = occurrenceIndex + oldValueLength
        // 已到末尾时结束。其余情况从旧匹配之后继续，保留最后一个匹配之后的尾部文本。
        if (occurrenceIndex >= length) break
        occurrenceIndex = indexOf(oldValue, occurrenceIndex + searchStep, ignoreCase)
    } while (occurrenceIndex > 0)
    return stringBuilder.append(this, i, length).toString()
}

/**
 * 判断已在 [index] 匹配的非空 [oldValue] 是否可以作为独立的类名、包名或引用片段使用。
 * 左边的点号保护限定名，右边的点号允许接成员名。字母、数字、下划线和美元符号按下述 ASCII 范围判断。
 */
fun String.isWord(index: Int, oldValue: String): Boolean {
    val firstChar = oldValue[0].code
    // 候选以字母或下划线开头且前面有字符时，检查它会不会只是更长标识符的一部分。
    if (index > 0 && (firstChar in 65..90 || firstChar == 95 || firstChar in 97..122)) {
        val prefix = get(index - 1).code
        // 前邻美元符号、点、数字、字母或下划线时拒绝匹配，例如不将 other.pkg.View 中的 pkg 当作独立包。
        if (prefix == 36 || prefix == 46 || prefix in 48..57 || prefix in 65..90 || prefix == 95 || prefix in 97..122) {
            return false
        }
    }
    val endChar = oldValue[oldValue.lastIndex].code
    // 候选以标识符字符结束时才需要检查右边界。本身以点号等分隔符结束的片段可直接通过。
    if (endChar == 36 || endChar in 48..57 || endChar in 65..90 || endChar == 95 || endChar in 97..122) {

        val suffix = getOrNull(index + oldValue.length)?.code
        // 后邻标识符字符意味着名称尚未结束。末尾或后邻点号均允许，例如允许 View.someMethod。
        if (suffix == 36 || suffix in 48..57 || suffix in 65..90 || suffix == 95 || suffix in 97..122) {
            return false
        }
    }
    return true
}

/** 将非负序号转为生成类名用的大写字母串，与包名编码共用相同的 26 进制位值。 */
fun Long.toUpperLetterStr(): String {
    return toLetterStr(true)
}

/**
 * 将非负序号按 26 进制编码为字母串。[upperCase] 选择大写类名或小写包名。
 * 最低位从 A 或 a 表示 0 开始，因此 25 对应 Z 或 z，26 对应 BA 或 ba。
 */
fun Long.toLetterStr(upperCase: Boolean = false): String {
    val size = 26
    // 字母连续排列，用所选字母表的首字符编码加上 0 到 25 的余数生成一位。
    val offSize = if (upperCase) 65 else 97
    val sb = StringBuilder()
    var num = this
    // 至少执行一次以编码零。除法先取出低位，最后反转才是高位在前的名称。
    do {
        val char = (num % size + offSize).toInt().toChar()
        sb.append(char)
        num /= size
    } while (num > 0)
    return sb.reverse().toString()
}

/**
 * 将统一大小写的 ASCII 字母串还原为序号，供映射解析器恢复下次命名的位置。
 * 输入必须非空。混合大小写、数字或其他字符无法用同一字母表解码。
 */
fun String.to26Long(): Long {
    val regexLowercase = "^[a-z]+$"
    val regexUppercase = "^[A-Z]+$"
    val isLowercase = Pattern.matches(regexLowercase, this)
    // 已经是纯小写时大小写类型已确定，否则检查是否完全由大写字母构成。
    val isUppercase = if (isLowercase) false else Pattern.matches(regexUppercase, this)
    // 两种格式都不匹配时立即报错，避免非法名称参与最大序号的计算。
    if (!isLowercase && !isUppercase) {
        throw IllegalArgumentException("string must be uppercase or lowercase but it was $this")
    }
    // 两个字母表均从零计数，按对应首字符取偏移后乘以从右向左的 26 的幂。
    val offSize = if (isUppercase) 65 else 97
    val length = length
    var num = 0L
    for (i in 0 until length) {
        val c = get(i)
        num += ((c.code - offSize) * 26.0.pow((length - 1 - i).toDouble())).toLong()
    }
    return num
}

/**
 * 将驼峰名称拆为小写片段。边界包括小写到大写的转换，以及连续大写字母与后续单词的交界，
 * 例如 XMLParserDebug 会得到 xml、parser 和 debug。
 */
internal fun String.splitWords(): List<String> {
    val regex = Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
    return split(regex).map { it.lowercase() }
}
