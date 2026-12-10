package com.xml.guard.utils

/**
 * User: ljx
 * Date: 2023/2/4
 * Time: 20:16
 */
object AgpVersion {

    /**
     * 首次访问时反射读取当前构建实际加载的 AGP 版本并缓存。
     * 两个历史类名在不同发行版中可能只存在一个；两处均无对应类或字段时保留 null。
     */
    val agpVersion: String? by lazy {
        var version: String? = null
        try {
            val clazz = Class.forName("com.android.builder.Version")
            val field = clazz.getDeclaredField("ANDROID_GRADLE_PLUGIN_VERSION")
            field.setAccessible(true)
            version = field.get(null) as String
        } catch (ignore: ClassNotFoundException) {
            // 当前 AGP 没有这个版本类，继续尝试下方包名。
        } catch (ignore: NoSuchFieldException) {
            // 类存在但未暴露版本字段，也需要回退到另一个版本类。
        }
        // 已读到版本时跳过第二次反射，两个包同时存在时沿用第一个值。
        if (version == null) {
            try {
                val clazz = Class.forName("com.android.builder.model.Version")
                val field = clazz.getDeclaredField("ANDROID_GRADLE_PLUGIN_VERSION")
                field.setAccessible(true)
                version = field.get(null) as String
            } catch (ignore: ClassNotFoundException) {
                // 备用类也不存在，调用方将收到未知版本。
            } catch (ignore: NoSuchFieldException) {
                // 备用类缺少字段时同样保留 null。
            }
        }
        version
    }

    /**
     * 将运行时 AGP 版本与 [version2] 比较，返回正值、零或负值分别表示高于、等于或低于。
     * 读不到运行时版本时返回 -1，让依赖最低 AGP 版本的功能走兼容路径。
     */
    fun versionCompare(version2: String): Int {
        val agpVersion = agpVersion ?: return -1
        return versionCompare(agpVersion, version2)
    }

    /**
     * 按点号分段，忽略尾部空段，依次比较段长和文本。对于无前导零的数字段，
     * 长度优先能正确区分 10 与 9。带前导零或预发行后缀的输入也按文本规则处理。
     * 相同前缀的各段全部相等时，段数更多的版本较大，例如 1.0.0 大于 1.0。
     */
    private fun versionCompare(version1: String, version2: String): Int {
        val versionArr1 = version1.split("\\.".toRegex()).dropLastWhile { it.isEmpty() }
            .toTypedArray()
        val versionArr2 = version2.split("\\.".toRegex()).dropLastWhile { it.isEmpty() }
            .toTypedArray()
        val minLen = Math.min(versionArr1.size, versionArr2.size)
        var diff = 0
        for (i in 0 until minLen) {
            val v1 = versionArr1[i]
            val v2 = versionArr2[i]
            diff = v1.length - v2.length
            // 等长数字段的字典序就是数值顺序，也避免长数字转换为整型后溢出。
            if (diff == 0) {
                diff = v1.compareTo(v2)
            }
            // 高位段已分出先后，后续补丁位无需再参与比较。
            if (diff != 0) {
                break
            }
        }
        // 只有公共前缀完全相同才按段数区分，额外的 .0 也保留其顺序影响。
        diff = if (diff != 0) diff else versionArr1.size - versionArr2.size
        return diff
    }
}
