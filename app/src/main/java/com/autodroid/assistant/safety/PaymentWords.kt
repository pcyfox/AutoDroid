package com.autodroid.assistant.safety

/**
 * 支付字样词表。取架构「安全与隐私」列出的十个词作为最小表，新增词要先同步架构。
 * 只扫屏幕文字，不扫 resourceId 或包名，避免把内部命名和支付应用本身当成支付界面。
 */
internal val PAYMENT_WORDS = listOf(
    "支付", "付款", "银行卡", "钱包", "转账", "验证码",
    "Pay", "Payment", "Checkout", "Wallet",
)

/** 子串匹配、忽略大小写；null 和空串不算命中。 */
internal fun isPaymentText(value: String?): Boolean {
    if (value.isNullOrEmpty()) return false
    return PAYMENT_WORDS.any { word -> value.contains(word, ignoreCase = true) }
}
