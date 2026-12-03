package com.autodroid.assistant.data

/** 本机数据的固定名字。写入和删除必须用这里的常量，换一个名字就会删漏。 */
object LocalData {
    /** Keystore 里 API 密钥的别名。 */
    const val KEYSTORE_ALIAS = "autodroid_api_key"

    /** 应用 files 目录下的日志文件夹。 */
    const val LOGS_DIR = "logs"

    /** 操作日志文件名，放在日志文件夹里。 */
    const val OPS_LOG_FILE = "ops.jsonl"

    /** 密钥文件目录。 */
    const val SECRETS_DIR = "secrets"

    /** 加密后的密钥文件名，放在密钥目录里。删除时用同一常量拼路径。 */
    const val API_KEY_FILE = "api_key.bin"

    /** 已验证说法目录。 */
    const val SKILLS_DIR = "skills"

    /** 已验证说法文件名，放在说法目录里。 */
    const val VERIFIED_PHRASES_FILE = "verified_phrases.json"

    /** 无障碍确认结果目录。 */
    const val A11Y_DIR = "a11y"

    /** 无障碍确认文件名，放在确认目录里。 */
    const val CONFIRMATION_FILE = "confirmation.json"
}
