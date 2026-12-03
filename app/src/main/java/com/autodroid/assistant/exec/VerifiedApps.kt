package com.autodroid.assistant.exec

/**
 * 安装包内的已验证应用清单。只读，没有运行时写入或界面编辑。
 * 新增应用要在这台手机上验证安装、启动和前台包后重新发版。
 */
object VerifiedApps {

    /** 时钟是系统应用，适合做启动和点击的设备检查；AutoDroid 随本应用一起安装。 */
    val packages: List<String> = listOf(
        "com.google.android.deskclock",
        "com.autodroid.assistant",
    )

    /** 只返回清单里的原字符串；不在清单返回 null，不做前缀或大小写比较。 */
    fun verifiedPackage(name: String): String? = packages.firstOrNull { it == name }
}
