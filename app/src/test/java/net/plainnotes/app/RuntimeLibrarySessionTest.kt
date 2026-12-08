package net.plainnotes.app

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import net.plainnotes.app.data.*
import net.plainnotes.app.runtime.RuntimeLibrarySession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk=[28],application=android.app.Application::class)
class RuntimeLibrarySessionTest {
    @Test fun restoredUnknownDraftRefusesBeforeReadingOrBindingANewLibrary()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>();var touched=false
        val repo=NotesRepository(object:DatabaseAccess(context) {override fun get(space:Space):NotesDatabase {touched=true;error("Unknown draft must not read a library")}})
        val session=RuntimeLibrarySession(repo,SavedStateHandle(mapOf(RuntimeLibrarySession.RESTORED to true)))
        var denied=false;try {session.initialize()}catch(_:LibraryScopeMismatch) {denied=true}
        assertTrue(denied);assertFalse(touched)
        assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.library_scope_unknown),session.state.value)
    }
    @Test fun screenAndSavedDraftKeepOldIdentityWhileExplicitFreshOwnerCanUseNewLibrary()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        fun db()=syntheticLibrary(Room.inMemoryDatabaseBuilder(context,NotesDatabase::class.java).allowMainThreadQueries().addCallback(SchemaGuards).build())
        val first=db();val next=db()
        try {
            var selected=first;val source=NotesRepository(object:DatabaseAccess(context) {override fun get(space:Space)=selected})
            val saved=SavedStateHandle();val screen=RuntimeLibrarySession(source,saved);val scoped=screen.initialize()
            val original=(screen.state.value as RuntimeLibrarySession.State.Ready).scope
            val recreated=RuntimeLibrarySession(source,SavedStateHandle(mapOf(RuntimeLibrarySession.SAVED_SCOPE to original.encoded(),RuntimeLibrarySession.RESTORED to true)))
            recreated.initialize();assertEquals(original,(recreated.state.value as RuntimeLibrarySession.State.Ready).scope)
            selected=next
            var denied=false;try {screen.verify()}catch(_:LibraryScopeMismatch){denied=true};assertTrue(denied)
            try {scoped.saveAppointment(AppointmentEntity(type="ENDO",at_utc=1,at_zone="UTC",remind_minutes_before=0));fail("Old screen wrote new data")}catch(_:IllegalStateException){}
            assertTrue(next.dao().appointments().isEmpty());assertEquals(original.encoded(),saved.get<ArrayList<String>>(RuntimeLibrarySession.SAVED_SCOPE))
            val restored=RuntimeLibrarySession(source,SavedStateHandle(mapOf(RuntimeLibrarySession.SAVED_SCOPE to original.encoded(),RuntimeLibrarySession.RESTORED to true)))
            try {restored.initialize();fail("Old saved draft retagged")}catch(_:LibraryScopeMismatch){}
            val fresh=RuntimeLibrarySession(source,SavedStateHandle());val permitted=fresh.initialize()
            assertNotEquals(original,(fresh.state.value as RuntimeLibrarySession.State.Ready).scope)
            permitted.saveAppointment(AppointmentEntity(type="ENDO",at_utc=1,at_zone="UTC",remind_minutes_before=0))
            assertEquals(1,next.dao().appointments().size);assertTrue(first.dao().appointments().isEmpty())
            fresh.pause();try {permitted.deleteAppointment(1);fail("Locked owner wrote")}catch(_:LibraryRequestRevoked){}
            assertEquals(1,next.dao().appointments().size);fresh.resume();permitted.deleteAppointment(1);assertTrue(next.dao().appointments().isEmpty())
        } finally {first.close();next.close()}
    }
    @Test fun committedReplacementRemainsTerminalWhenOldVerificationArrivesLate() {
        val context=ApplicationProvider.getApplicationContext<Context>();var touched=false
        val source=NotesRepository(object:DatabaseAccess(context) {override fun get(space:Space):NotesDatabase {touched=true;error("Terminal owner must not reopen storage")}})
        val session=RuntimeLibrarySession(source,SavedStateHandle())
        session.invalidate(R.string.library_scope_changed)
        session.invalidate(R.string.library_change_committed)
        // Models an already-suspended verify() returning after the genuine COMMIT acknowledgement.
        session.invalidate(R.string.library_scope_changed)
        assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.library_change_committed),session.state.value)
        try {session.checkRequest();fail("Committed old owner regained write permission")}catch(_:LibraryRequestRevoked){}
        assertFalse(touched)
    }

    @Test fun openingFailureKeepsItsSafeStageAndNeverGrantsAccess()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val failure=KeyRecoveryRequired(IllegalStateException("synthetic private SQL"),StorageOpenStage.DATABASE_OPEN)
        val source=NotesRepository(object:DatabaseAccess(context) {override fun get(space:Space):NotesDatabase {throw failure}})
        val session=RuntimeLibrarySession(source,SavedStateHandle())
        try {session.initialize();fail("Opening must fail closed")}catch(actual:KeyRecoveryRequired){assertSame(failure,actual)}
        assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.storage_open_failed,"HRT-DB01-OTHER"),session.state.value)
        try {session.currentRepository();fail("Failed initialization granted a repository")}catch(_:LibraryRequestRevoked){}
    }
    @Test fun onlyActualAndroidCredentialLockRequestsDeviceUnlock() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val source=NotesRepository(object:DatabaseAccess(context) {override fun get(space:Space):NotesDatabase {error("No storage access required")}})
        val locked=RuntimeLibrarySession(source,SavedStateHandle())
        locked.invalidateFailure(DataLockedException())
        assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.storage_device_locked),locked.state.value)
        val key=RuntimeLibrarySession(source,SavedStateHandle())
        key.invalidateFailure(KeyRecoveryRequired(stage=StorageOpenStage.KEY_MISSING))
        assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.storage_open_failed,"HRT-KS02-OTHER"),key.state.value)
        key.invalidate(R.string.library_change_committed)
        key.invalidateFailure(KeyRecoveryRequired())
        assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.library_change_committed),key.state.value)
    }

    @Test fun scopeLookupAndInitializationCallbackHaveDifferentFailureCodes()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val db=syntheticLibrary(Room.inMemoryDatabaseBuilder(context,NotesDatabase::class.java).allowMainThreadQueries().addCallback(SchemaGuards).build())
        try {
            val failure=IllegalStateException("synthetic private initialization detail")
            val lookup=RuntimeLibrarySession(
                NotesRepository(object:DatabaseAccess(context) {override fun get(space:Space):NotesDatabase {throw failure}}),
                SavedStateHandle()
            )
            val propagated=runCatching {lookup.initialize()}.exceptionOrNull()
            assertTrue(propagated is IllegalStateException)
            // Coroutine stack-trace recovery may return a copy with the original as its cause.
            if(propagated!==failure)assertSame(failure,propagated?.cause)
            assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.storage_open_failed,"HRT-RT02-STATE"),lookup.state.value)

            val source=NotesRepository(object:DatabaseAccess(context) {override fun get(space:Space)=db})
            val callback=RuntimeLibrarySession(source,SavedStateHandle())
            val callbackFailure=IllegalArgumentException("synthetic private callback detail")
            assertSame(callbackFailure,runCatching {callback.initialize {throw callbackFailure}}.exceptionOrNull())
            assertEquals(RuntimeLibrarySession.State.Unavailable(R.string.storage_open_failed,"HRT-RT03-ARGUMENT"),callback.state.value)
            try {callback.currentRepository();fail("Initialization failure granted a repository")}catch(_:LibraryRequestRevoked){}
        } finally {db.close()}
    }

}
