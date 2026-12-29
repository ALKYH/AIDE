package com.alky.aide

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class GitHubConnection(context: Context) :
    EncryptedConnection(context, "github-connection", "studio-github-token")

internal open class EncryptedConnection(context: Context, storeName: String, private val alias: String) {
    private val prefs=context.getSharedPreferences(storeName,Context.MODE_PRIVATE)
    val name:String get()=prefs.getString("account","").orEmpty()
    fun save(name:String,token:String){
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,appSecretKey(alias))
        prefs.edit().putString("account",name).putString("iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP))
            .putString("token",Base64.encodeToString(cipher.doFinal(token.toByteArray()),Base64.NO_WRAP)).apply()
    }
    fun read():String {
        val data=prefs.getString("token",null) ?: return ""
        return runCatching {
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,appSecretKey(alias),GCMParameterSpec(128,Base64.decode(prefs.getString("iv",""),Base64.DEFAULT)))
            String(cipher.doFinal(Base64.decode(data,Base64.DEFAULT)),Charsets.UTF_8)
        }.getOrElse {clear();""}
    }
    fun clear() {prefs.edit().clear().apply()}
}

internal fun appSecretKey(alias: String):SecretKey {
    val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getKey(alias,null) as? SecretKey)?.let {return it}
    return KeyGenerator.getInstance("AES","AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
    }.generateKey()
}
