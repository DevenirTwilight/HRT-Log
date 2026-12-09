package net.plainnotes.app.data

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.DataInputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A portable, generated secret for the existing authenticated backup formats. */
class BackupRecoveryKey(private val context:Context) {
    private val preferences=context.getSharedPreferences("portable-backup-key",Context.MODE_PRIVATE)
    val available get()=preferences.contains("wrapped")

    fun save(destination:Uri) = synchronized(lock) {
        val previous=preferences.getString("wrapped",null)
        val secret=previous?.let(::unwrap) ?: ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            val wrapped=previous ?: wrap(secret)
            requireNotNull(context.contentResolver.openOutputStream(destination,"wt")).use {
                it.write(header)
                it.write(secret)
            }
            val saved=readSecret(destination)
            try {check(java.security.MessageDigest.isEqual(saved,secret))}finally {saved.fill(0)}
            if(previous==null)check(preferences.edit().putString("wrapped",wrapped).commit())
        } finally {secret.fill(0)}
    }

    fun clearLocalKey() = synchronized(lock) {
        if(!available)return@synchronized
        val store=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        if(store.containsAlias(alias))store.deleteEntry(alias)
        check(preferences.edit().clear().commit())
    }

    fun password():CharArray = synchronized(lock) {
        val secret=unwrap(requireNotNull(preferences.getString("wrapped",null)))
        try {password(secret)}finally {secret.fill(0)}
    }

    fun read(source:Uri):CharArray {
        val secret=readSecret(source)
        return try {password(secret)}finally {secret.fill(0)}
    }

    private fun readSecret(source:Uri):ByteArray {
        val secret=ByteArray(32)
        try {
            DataInputStream(requireNotNull(context.contentResolver.openInputStream(source))).use {input->
                val magic=ByteArray(header.size)
                input.readFully(magic)
                require(magic.contentEquals(header))
                input.readFully(secret)
                require(input.read()==-1)
            }
            return secret
        } catch(e:Throwable) {
            secret.fill(0)
            throw e
        }
    }

    private fun androidKey(create:Boolean):SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        (store.getKey(alias,null) as? SecretKey)?.let {return it}
        check(create && !store.containsAlias(alias))
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun wrap(secret:ByteArray):String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,androidKey(create=true))
        cipher.updateAAD(header)
        return Base64.encodeToString(cipher.iv+cipher.doFinal(secret),Base64.NO_WRAP)
    }

    private fun unwrap(value:String):ByteArray {
        val bytes=Base64.decode(value,Base64.NO_WRAP)
        require(bytes.size==60)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,androidKey(create=false),GCMParameterSpec(128,bytes,0,12))
        cipher.updateAAD(header)
        return cipher.doFinal(bytes,12,bytes.size-12)
    }

    companion object {
        private val lock=Any()
        private val header="PNKEY1".toByteArray(Charsets.US_ASCII)
        private const val alias="notes.backup.portable.wrap.v1"
        private fun password(secret:ByteArray):CharArray {
            val encoded=Base64.encode(secret,Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
            return try {CharArray(encoded.size){encoded[it].toInt().toChar()}} finally {encoded.fill(0)}
        }
    }
}
