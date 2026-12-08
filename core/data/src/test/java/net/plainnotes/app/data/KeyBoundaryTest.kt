package net.plainnotes.app.data
import android.content.Context
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class) @Config(sdk=[28]) class KeyBoundaryTest {
    @Test fun lockedBootCannotOpenCredentialDatabase(){
        val context=ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(false)
        try{DatabaseAccess(context).get();fail("Expected locked storage")}catch(_:DataLockedException){}
        assertFalse(context.getDatabasePath("notes.db").exists())
    }
    @Test fun existingDatabaseWithoutKeyIsNeverReplaced(){
        val context=ApplicationProvider.getApplicationContext<Context>();shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        val file=context.getDatabasePath("notes.db");file.parentFile!!.mkdirs();val original=byteArrayOf(1,2,3,4);file.writeBytes(original)
        try{DatabaseAccess(context).get();fail("Expected recovery error")}catch(_:Exception){}
        assertArrayEquals(original,file.readBytes())
    }
    @Test fun retainedWrapWithoutDatabaseNeverCreatesAnEmptyReplacement(){
        val context=ApplicationProvider.getApplicationContext<Context>()
        val database=context.getDatabasePath("missing-synthetic.db")
        val wrapped=java.io.File(context.noBackupFilesDir,"retained-synthetic.wrap")
        val original=ByteArray(60){it.toByte()};wrapped.writeBytes(original)
        repeat(2) {
            try{LocalDatabaseKey(context).open("missing-synthetic.db","retained-synthetic.wrap","synthetic-unused");fail("Must refuse an empty replacement")}
            catch(e:KeyRecoveryRequired){assertEquals(StorageOpenStage.DATABASE_FILE_UNAVAILABLE,e.stage)}
            assertFalse(database.exists());assertArrayEquals(original,wrapped.readBytes())
        }
        database.parentFile!!.mkdirs();database.writeBytes(byteArrayOf())
        try{LocalDatabaseKey(context).open("missing-synthetic.db","retained-synthetic.wrap","synthetic-unused");fail("Must retain zero-length evidence")}
        catch(e:KeyRecoveryRequired){assertEquals(StorageOpenStage.DATABASE_FILE_UNAVAILABLE,e.stage)}
        assertEquals(0L,database.length());assertArrayEquals(original,wrapped.readBytes())
    }

}
