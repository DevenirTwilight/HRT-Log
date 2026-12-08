package net.plainnotes.app.data

/** Failure location only, never proof that a key or medical data has been lost.
 * Codes contain no paths, aliases, identifiers, SQL or provider/exception messages.
 * No trusted-state cache and no change to the on-disk key or database format.
 */
enum class StorageOpenStage(val code:String) {
    UNKNOWN("ST00"), KEYSTORE_READ("KS01"), KEY_MISSING("KS02"), KEY_ALREADY_PRESENT("KS03"),
    WRAP_READ("KW01"), WRAP_FORMAT("KW02"), UNWRAP("KW03"), WRAP_MISSING("KW04"),
    DATABASE_OPEN("DB01"), DATABASE_FILE_UNAVAILABLE("DB02"), ROOT_PREPARE("DB03"),
    AUTHORITY_READ("LA01"), GENERATION_DIRECTORY("LG01"), GENERATION_DATABASE("LG02"),
    GENERATION_ORIGIN("LG03"), SCOPE_TRANSACTION("LS01"), SCOPE_IDENTITY("LS02"),
    SESSION_STATE("RT01"), SESSION_SOURCE("RT02"), SESSION_CALLBACK("RT03")
}

object StorageOpenDiagnostic {
    private class StageMarker(val stage:StorageOpenStage):RuntimeException(null,null,false,false)

    // Keep exception identity and type for the existing access-denial and cancellation paths.
    inline fun <T> at(stage:StorageOpenStage, block:()->T):T {
        try {
            return block()
        } catch(failure:Exception) {
            mark(failure,stage)
            throw failure
        }
    }

    @PublishedApi
    internal fun mark(failure:Exception, stage:StorageOpenStage) {
        if(failure is java.util.concurrent.CancellationException)return
        if(failure.suppressed.none {it is StageMarker})failure.addSuppressed(StageMarker(stage))
    }

    fun code(failure:Throwable):String {
        var stage=StorageOpenStage.UNKNOWN
        var fallback=StorageOpenStage.UNKNOWN
        var family="OTHER"
        var genericFamily="OTHER"
        var current:Throwable?=failure
        // Bound traversal: even a malformed/cyclic cause chain cannot hang the failure screen.
        repeat(8) {
            val cause=current ?: return@repeat
            if(cause is KeyRecoveryRequired && stage==StorageOpenStage.UNKNOWN)stage=cause.stage
            // Coroutine stack-trace recovery can wrap the original, already-tagged exception.
            fallback=cause.suppressed.firstNotNullOfOrNull {it as? StageMarker}?.stage ?: fallback
            // Allowlisted exception classes only; never render cause.message or toString().
            val known=if(cause is GenerationDirectoryRejected)cause.reason.name else when(cause.javaClass.name) {
                "javax.crypto.AEADBadTagException"->"TAG"
                "android.security.keystore.KeyPermanentlyInvalidatedException"->"INVALIDATED"
                "android.security.keystore.UserNotAuthenticatedException"->"AUTH"
                "android.security.KeyStoreException"->"KEYSTORE"
                "java.security.UnrecoverableKeyException"->"UNRECOVERABLE"
                "android.database.sqlite.SQLiteFullException"->"FULL"
                "android.database.sqlite.SQLiteDatabaseLockedException", "android.database.sqlite.SQLiteTableLockedException"->"BUSY"
                "android.database.sqlite.SQLiteCantOpenDatabaseException"->"CANTOPEN"
                "android.database.sqlite.SQLiteDatabaseCorruptException"->"CORRUPT"
                "android.database.sqlite.SQLiteDiskIOException"->"IO"
                "android.database.sqlite.SQLiteConstraintException"->"CONSTRAINT"
                "android.database.sqlite.SQLiteException"->"SQLITE"
                "net.zetetic.database.sqlcipher.SQLiteNotADatabaseException"->"NOTADB"
                "net.zetetic.database.sqlcipher.DatabaseObjectNotClosedException"->"CONNECTION"
                "android.database.CursorWindowAllocationException", "net.zetetic.database.CursorWindowAllocationException"->"CURSOR"
                "java.io.FileNotFoundException"->"FILE"
                "java.io.IOException"->"IO"
                "android.system.ErrnoException"->filesystemFamily(cause as android.system.ErrnoException)
                else->null
            }
            if(known!=null)family=known
            if(cause !is KeyRecoveryRequired) {
                genericFamily=when(cause) {
                    is SecurityException->"SECURITY"
                    is NullPointerException->"NULL"
                    is IllegalArgumentException->"ARGUMENT"
                    is IllegalStateException->"STATE"
                    else->genericFamily
                }
            }
            current=cause.cause
        }
        if(stage==StorageOpenStage.UNKNOWN && fallback!=StorageOpenStage.UNKNOWN) {
            stage=fallback
            if(family=="OTHER")family=genericFamily
        }
        return "HRT-${stage.code}-$family"
    }

    private fun filesystemFamily(failure:android.system.ErrnoException):String =
        when(failure.errno) {
            android.system.OsConstants.ENOENT->"FILE"
            android.system.OsConstants.EACCES, android.system.OsConstants.EPERM->"ACCESS"
            android.system.OsConstants.ENOSPC->"FULL"
            android.system.OsConstants.EIO->"IO"
            android.system.OsConstants.ELOOP, android.system.OsConstants.ENOTDIR->"DIRECTORY"
            else->"FS"
        }
}
