package com.autodroid.assistant.data

import java.security.KeyStore

/** 按别名删除 Keystore 条目。 */
interface KeystoreAliasEraser {
    /**
     * 删除这个别名。
     * 别名本来没有也返回 true。删完仍在，或 Keystore 打不开，返回 false。
     */
    fun erase(alias: String): Boolean
}

/** 通过系统 AndroidKeyStore 删除别名。 */
class AndroidKeystoreAliasEraser : KeystoreAliasEraser {
    override fun erase(alias: String): Boolean {
        return try {
            val keystore = KeyStore.getInstance("AndroidKeyStore")
            keystore.load(null)
            if (!keystore.containsAlias(alias)) {
                true
            } else {
                keystore.deleteEntry(alias)
                // 再查一次，确认条目已经消失。
                !keystore.containsAlias(alias)
            }
        } catch (e: Exception) {
            false
        }
    }
}
