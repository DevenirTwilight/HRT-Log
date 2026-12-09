package net.plainnotes.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class AutomaticBackupTest {
    private val context get()=ApplicationProvider.getApplicationContext<Context>()
    private fun testKey()="synthetic recovery key for tests".toCharArray()

    @Test fun keepsFiveCommittedSnapshotsAndSkipsUnchangedOrRolledBackRecords() {
        val room=Room.inMemoryDatabaseBuilder(context,NotesDatabase::class.java).allowMainThreadQueries()
            .addCallback(SchemaGuards).build()
        try {
            val raw=room.openHelper.writableDatabase
            val backups=AutomaticBackup(context)
            for(revision in 1..7)raw.transaction {
                raw.execSQL("INSERT OR REPLACE INTO day_note VALUES ('2026-01-02',?)",arrayOf("revision $revision"))
                assertTrue(backups.capture(raw,::testKey))
            }
            raw.transaction {
                assertFalse(backups.capture(raw) {error("Unchanged state should not request the key")})
            }
            raw.transaction(commit=false) {
                raw.execSQL("UPDATE day_note SET text='rolled back'")
                assertTrue(backups.capture(raw,::testKey))
            }
            for(revision in 3..7)raw.transaction {
                val pending=checkNotNull(backups.pending(raw))
                val plain=BackupCodec.decrypt(pending.bytes,testKey()).toString(Charsets.UTF_8)
                val notes=JSONObject(plain).getJSONObject("tables").getJSONArray("day_note")
                assertEquals("revision $revision",notes.getJSONObject(0).getString("text"))
                backups.acknowledge(raw,pending.id)
            }
            assertNull(backups.pending(raw))
        } finally {room.close()}
    }

    @Test fun verifiedCopiesRotateAndFailedPublicationLeavesPriorCopiesAndManualFile() {
        val folder=File(context.cacheDir,"automatic-provider").apply {mkdirs()}
        File(folder,"manual.pnbak").writeText("manual backup")
        val provider=BackupDocuments(folder)
        provider.attachInfo(context,ProviderInfo().apply {authority="backup.test";exported=true})
        ShadowContentResolver.registerProviderInternal("backup.test",provider)
        val tree=Uri.parse("content://backup.test/tree/local")
        context.getSharedPreferences("automatic-backup",Context.MODE_PRIVATE).edit().putString("tree",tree.toString()).commit()
        val backups=AutomaticBackup(context)
        fun copy(id:Int)=AutomaticBackup.Pending(id.toString(),id.toLong(),byteArrayOf(id.toByte()))
        for(id in 1..5)assertTrue(backups.publish(copy(id)))
        provider.failWrites=true
        assertTrue(runCatching {backups.publish(copy(6))}.isFailure)
        for(id in 1..5)assertTrue(File(folder,"notes-auto-$id-$id.pnbak").isFile)
        provider.failWrites=false
        assertTrue(backups.publish(copy(6)))
        assertTrue(backups.publish(copy(6)))
        assertEquals((2..6).map {"notes-auto-$it-$it.pnbak"},folder.list()!!.filter {it.startsWith("notes-auto-")}.sorted())
        assertEquals("manual backup",File(folder,"manual.pnbak").readText())
    }

    private fun SupportSQLiteDatabase.transaction(commit:Boolean=true,action:()->Unit) {
        beginTransaction()
        try {
            action()
            if(commit)setTransactionSuccessful()
        } finally {endTransaction()}
    }

    private class BackupDocuments(private val folder:File):ContentProvider() {
        var failWrites=false
        override fun onCreate()=true
        override fun call(method:String,arg:String?,extras:Bundle?):Bundle = when(method) {
            "android:createDocument"-> {
                val name=checkNotNull(extras?.getString("_display_name"))
                File(folder,name).createNewFile()
                Bundle().apply {putParcelable("uri",Uri.parse("content://backup.test/tree/local/document/$name"))}
            }
            "android:deleteDocument"-> {
                val uri=checkNotNull(extras?.getParcelable<Uri>("uri"))
                if(!File(folder,checkNotNull(uri.lastPathSegment)).delete())throw FileNotFoundException()
                Bundle()
            }
            else->error("unexpected provider call $method")
        }
        override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
            if(failWrites && mode!="r")throw FileNotFoundException()
            return ParcelFileDescriptor.open(File(folder,checkNotNull(uri.lastPathSegment)),ParcelFileDescriptor.parseMode(mode))
        }
        override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
        override fun getType(uri:Uri)="application/octet-stream"
        override fun insert(uri:Uri,values:ContentValues?):Uri?=null
        override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
        override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=0
    }
}
