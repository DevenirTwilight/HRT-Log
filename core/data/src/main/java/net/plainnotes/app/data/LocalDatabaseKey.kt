package net.plainnotes.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.room.withTransaction
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Existing local SQLCipher key wrapping, same bytes/algorithm. Fresh namespace aliases only. */
internal class LocalDatabaseKey(private val context:Context) {
    fun open(databaseFile:String,wrapFile:String,alias:String,allowCreate:Boolean=true,freshAlias:Boolean=false): ByteArray {
        val atomic=AtomicFile(File(context.noBackupFilesDir,wrapFile))
        val store=try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
        catch(e:Exception) { throw KeyRecoveryRequired(e,StorageOpenStage.KEYSTORE_READ) }
        val exists=atomic.baseFile.exists() || File(atomic.baseFile.path+".bak").exists()
        if(exists) {
            val key=try { store.getKey(alias,null) as? SecretKey }
                catch(e:Exception) { throw KeyRecoveryRequired(e,StorageOpenStage.KEYSTORE_READ) }
                ?: throw KeyRecoveryRequired(stage=StorageOpenStage.KEY_MISSING)
            val bytes=try { atomic.readFully() }
                catch(e:Exception) { throw KeyRecoveryRequired(e,StorageOpenStage.WRAP_READ) }
            if(bytes.size<12+16)throw KeyRecoveryRequired(stage=StorageOpenStage.WRAP_FORMAT)
            try {
                val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,bytes.copyOfRange(0,12)))
                return cipher.doFinal(bytes.copyOfRange(12,bytes.size)).also { require(it.size==32) }
            } catch(e:Exception) { throw KeyRecoveryRequired(e,StorageOpenStage.UNWRAP) }
        }
        if(!allowCreate || context.getDatabasePath(databaseFile).exists()) throw KeyRecoveryRequired(stage=StorageOpenStage.WRAP_MISSING)
        if(freshAlias && store.containsAlias(alias))throw KeyRecoveryRequired()
        val generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setUserAuthenticationRequired(false).build())
        val key=generator.generateKey();val raw=ByteArray(32).also { SecureRandom().nextBytes(it) }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key)
        val output=atomic.startWrite()
        try { output.write(cipher.iv+cipher.doFinal(raw));atomic.finishWrite(output) }
        catch(e:Exception) { atomic.failWrite(output);raw.fill(0);throw KeyRecoveryRequired(e) }
        return raw
    }
}
