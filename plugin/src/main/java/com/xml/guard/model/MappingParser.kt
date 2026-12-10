package com.xml.guard.model

import com.xml.guard.utils.inClassNameBlackList
import com.xml.guard.utils.inPackageNameBlackList
import com.xml.guard.utils.to26Long
import java.io.File
import java.util.regex.Pattern

/**
 * 读取插件的两段式映射文本，恢复目录和类的映射，以及下次自动命名的起始状态。
 *
 * User: ljx
 * Date: 2022/3/25
 * Time: 11:15
 */
object MappingParser {

    private val MAPPING_PATTERN: Pattern = Pattern.compile("\\s+(.*)->(.*)")
    private val UPPERCASE_PATTERN: Pattern = Pattern.compile("^[A-Z]+$")
    private val LOWER_PATTERN: Pattern = Pattern.compile("^[a-z]+$")

    /**
     * 按文件中的段落和缩进映射行读取 [mappingFile]。首次运行时文件可以不存在。
     * 自动命名使用已读取的最大序号，避免新生成的名称与历史名称重合。
     *
     * @throws IllegalArgumentException 目标名称不符合包名或类名规则，或类的目标包与已有目录规则冲突。
     */
    fun parse(mappingFile: File): Mapping {
        val mapping = Mapping()
        var isDir = true
        // 空映射使用默认的 -1 索引，让首次混淆从 a 和 A 开始。
        if (!mappingFile.exists()) return mapping
        var classIndex = -1L
        var packageNameIndex = -1L
        mappingFile.forEachLine { line ->
            val mat = MAPPING_PATTERN.matcher(line)
            // 只有包含缩进和箭头的行携带映射，段标题和分隔行在下面的 else 分支处理。
            if (mat.find()) {
                val rawName = mat.group(1).trim()
                val obfuscateName = mat.group(2).trim()
                if (isDir) {
                    // 目录映射右侧将用作源码包名，先拦截会生成非法包声明的关键字。
                    if (obfuscateName.inPackageNameBlackList()) {
                        throw IllegalArgumentException("`${line.trim()}` is illegal, $obfuscateName is a keyword")
                    }
                    mapping.dirMapping[rawName] = obfuscateName
                    // 只有纯小写字母才能还原为自动命名序号，自定义的多级包名仍原样保存。
                    if (LOWER_PATTERN.matcher(obfuscateName).matches()) {
                        val index = obfuscateName.to26Long()
                        packageNameIndex = packageNameIndex.coerceAtLeast(index)
                    }
                } else {
                    // 类映射右侧同时包含包名和类短名，按最后一个点号切分以支持多级包。
                    val index = obfuscateName.lastIndexOf(".")
                    if (index == -1) {
                        // 缺少包名时无法确定类文件移动后的目录。
                        throw IllegalArgumentException("`$obfuscateName` is illegal, must have a package name")
                    }
                    val obfuscateClassPath = obfuscateName.substring(0, index) //混淆后的包名
                    val obfuscateClassName = obfuscateName.substring(index + 1) //混淆后的类名

                    // Android 会生成 R、BR 等类，同名的混淆类会与之冲突。
                    if (obfuscateClassName.inClassNameBlackList()) {
                        throw IllegalArgumentException("`$obfuscateName` is illegal, It cannot be defined as a class name")
                    }
                    if (!UPPERCASE_PATTERN.matcher(obfuscateClassName).find()) {
                        // 类序号由纯大写字母反推，空名称以及混入小写或数字的名称都无法参与续号。
                        throw IllegalArgumentException("`$obfuscateName` is illegal, Obfuscation class name must be capitalized")
                    }
                    val dirMapping = mapping.dirMapping
                    // 自定义文件可能只列出类映射。目录段没有出现这个目标包时，尝试由类名补出包映射。
                    if (!dirMapping.containsValue(obfuscateClassPath)) {
                        val rawClassPath = rawName.substring(0, rawName.lastIndexOf(".")) //原始包名
                        if (dirMapping.containsKey(rawClassPath)) {
                            // 原包已指定不同目标。继续补写会覆盖用户的目录规则，所以报告期望的类路径。
                            throw IllegalArgumentException("$rawName -> $obfuscateName is illegal should be\n$rawName -> ${dirMapping[rawClassPath]}.$obfuscateClassName")
                        }
                        dirMapping[rawClassPath] = obfuscateClassPath
                    }
                    val num = obfuscateClassName.to26Long()
                    classIndex = classIndex.coerceAtLeast(num)
                    mapping.classMapping[rawName] = obfuscateName
                }
            } else {
                // 只有目录段标题会开启目录模式。类段标题和两段之间的空行都会使后续行按类映射读取。
                isDir = line == Mapping.DIR_MAPPING
            }
        }
        mapping.classIndex = classIndex
        mapping.packageNameIndex = packageNameIndex
        return mapping
    }
}
