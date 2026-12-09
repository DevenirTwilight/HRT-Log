package net.plainnotes.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/** Snapshot payloads enter the outbox in the same commit as the protected records. */
class AutomaticBackup(private val context:Context) {
    private val prefs=context.getSharedPreferences("automatic-backup",Context.MODE_PRIVATE)
    val enabled get()=prefs.contains("tree")

    fun enable(tree:Uri) = synchronized(destinationLock) {
        require(BackupRecoveryKey(context).available)
        require(DocumentsContract.isTreeUri(tree))
        require(tree.authority in setOf("com.android.externalstorage.documents","com.android.providers.downloads.documents"))
        context.contentResolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        check(prefs.edit().putString("tree",tree.toString()).commit())
        wake()
    }

    fun disable() = synchronized(destinationLock) {
        check(prefs.edit().remove("tree").commit())
    }

    fun clearLocalSettings() = synchronized(destinationLock) {
        check(prefs.edit().clear().commit())
    }

    internal fun seed(db:SupportSQLiteDatabase) {
        if(!tableExists(db,"backup_outbox_state"))capture(db)
    }

    internal fun capture(db:SupportSQLiteDatabase,passwordProvider:()->CharArray=BackupRecoveryKey(context)::password):Boolean {
        check(db.inTransaction())
        val json=RawData.dump(db)
        val stable=json.toString().toByteArray(Charsets.UTF_8)
        val digest=try {MessageDigest.getInstance("SHA-256").digest(stable)}finally {stable.fill(0)}
        db.execSQL("CREATE TABLE IF NOT EXISTS backup_outbox (id TEXT PRIMARY KEY NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS backup_outbox_chunk (id TEXT NOT NULL, part INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(id,part))")
        db.execSQL("CREATE TABLE IF NOT EXISTS backup_outbox_state (singleton INTEGER PRIMARY KEY, digest BLOB NOT NULL)")
        val previous=db.query("SELECT digest FROM backup_outbox_state WHERE singleton=1").use {
            if(it.moveToFirst())it.getBlob(0) else null
        }
        if(previous?.contentEquals(digest)==true)return false

        val now=Instant.now()
        val plain=JSONObject().put("format",BackupCodec.FORMAT_VERSION).put("schema",RecordBackupCompatibility.exportSchema(db))
            .put("created",now.toString()).put("tables",json).toString().toByteArray(Charsets.UTF_8)
        val encrypted=try {
            val password=passwordProvider()
            try {BackupCodec.encrypt(plain,password)} finally {password.fill('\u0000')}
        } finally {plain.fill(0)}
        try {
            val id=UUID.randomUUID().toString()
            db.execSQL("INSERT INTO backup_outbox VALUES (?,?)",arrayOf(id,now.toEpochMilli()))
            for(offset in encrypted.indices step CHUNK_BYTES) {
                val chunk=encrypted.copyOfRange(offset,minOf(offset+CHUNK_BYTES,encrypted.size))
                try {db.execSQL("INSERT INTO backup_outbox_chunk VALUES (?,?,?)",arrayOf(id,offset/CHUNK_BYTES,chunk))}
                finally {chunk.fill(0)}
            }
            val superseded="SELECT id FROM backup_outbox ORDER BY rowid DESC LIMIT -1 OFFSET $KEEP_LATEST"
            db.execSQL("DELETE FROM backup_outbox_chunk WHERE id IN ($superseded)")
            db.execSQL("DELETE FROM backup_outbox WHERE id IN ($superseded)")
            db.execSQL("INSERT OR REPLACE INTO backup_outbox_state VALUES (1,?)",arrayOf(digest))
            return true
        } finally {encrypted.fill(0)}
    }

    internal data class Pending(val id:String,val created:Long,val bytes:ByteArray)

    internal fun pending(db:SupportSQLiteDatabase):Pending? {
        if(!tableExists(db,"backup_outbox"))return null
        val head=db.query("SELECT id,created FROM backup_outbox ORDER BY rowid LIMIT 1").use {
            if(it.moveToFirst())it.getString(0) to it.getLong(1) else null
        } ?: return null
        val output=ByteArrayOutputStream()
        var part=0
        while(true) {
            val bytes=db.query("SELECT bytes FROM backup_outbox_chunk WHERE id=? AND part=?",arrayOf(head.first,part)).use {
                if(it.moveToFirst())it.getBlob(0) else null
            } ?: break
            require(output.size()+bytes.size<=BackupLimits.MAX_FILE_BYTES)
            output.write(bytes)
            bytes.fill(0)
            part++
        }
        check(part>0)
        return Pending(head.first,head.second,output.toByteArray())
    }

    private fun tableExists(db:SupportSQLiteDatabase,name:String):Boolean =
        db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",arrayOf(name)).use {it.moveToFirst()}

    internal fun acknowledge(db:SupportSQLiteDatabase,id:String) {
        db.execSQL("DELETE FROM backup_outbox_chunk WHERE id=?",arrayOf(id))
        db.execSQL("DELETE FROM backup_outbox WHERE id=?",arrayOf(id))
    }

    internal fun publish(pending:Pending):Boolean = synchronized(destinationLock) {
        val tree=prefs.getString("tree",null)?.let(Uri::parse) ?: return false
        val resolver=context.contentResolver
        val parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
        val name="notes-auto-${pending.created}-${pending.id}.pnbak"
        val key="copy.${pending.id}.$tree"
        val recorded=prefs.getString(key,null)
        val target=recorded?.let(Uri::parse) ?: requireNotNull(DocumentsContract.createDocument(
            resolver,parent,"application/octet-stream",name
        )).also {check(prefs.edit().putString(key,it.toString()).commit())}
        val indexKey="published.$tree"
        val saved=JSONArray(prefs.getString(indexKey,"[]"))
        val copies=(0 until saved.length()).map(saved::getString).toMutableList()
        if(target.toString() !in copies) {
            try {
                if(!verified(target,pending.bytes)) {
                    requireNotNull(resolver.openOutputStream(target,"wt")).use {it.write(pending.bytes)}
                    check(verified(target,pending.bytes))
                }
            } catch(e:Exception) {
                if(runCatching {DocumentsContract.deleteDocument(resolver,target)}.getOrDefault(false)) {
                    prefs.edit().remove(key).commit()
                }
                throw e
            }
            copies.add(target.toString())
            check(prefs.edit().putString(indexKey,JSONArray(copies).toString()).commit())
        }
        while(copies.size>KEEP_LATEST) {
            val old=Uri.parse(copies.first())
            val deleted=try {DocumentsContract.deleteDocument(resolver,old)}
                catch(_:java.io.FileNotFoundException) {true}
            check(deleted)
            copies.removeAt(0)
            check(prefs.edit().putString(indexKey,JSONArray(copies).toString()).commit())
        }
        true
    }

    private fun verified(target:Uri,bytes:ByteArray):Boolean = try {
        val digest=MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(target)?.use {input->
            val buffer=ByteArray(CHUNK_BYTES)
            var total=0
            while(true) {
                val count=input.read(buffer)
                if(count<0)break
                total+=count
                if(total>bytes.size)return@use false
                digest.update(buffer,0,count)
            }
            total==bytes.size && MessageDigest.isEqual(digest.digest(),MessageDigest.getInstance("SHA-256").digest(bytes))
        } ?: false
    } catch(_:java.io.FileNotFoundException) {false}

    internal fun forgetPendingDestination(id:String) {
        synchronized(destinationLock) {
            val editor=prefs.edit()
            prefs.all.keys.filter {it.startsWith("copy.$id.")}.forEach(editor::remove)
            editor.apply()
        }
    }

    companion object {
        const val KEEP_LATEST=5
        private const val CHUNK_BYTES=128*1024
        private val destinationLock=Any()
        private val mutable=MutableSharedFlow<Unit>(extraBufferCapacity=1,onBufferOverflow=BufferOverflow.DROP_OLDEST)
        val changes=mutable.asSharedFlow()
        internal fun wake() {mutable.tryEmit(Unit)}

        internal fun changes(db:SupportSQLiteDatabase):Long=db.query("SELECT total_changes()").use {
            check(it.moveToFirst())
            it.getLong(0)
        }
    }
}
