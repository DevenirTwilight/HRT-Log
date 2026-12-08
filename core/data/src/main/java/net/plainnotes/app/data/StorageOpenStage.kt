package net.plainnotes.app.data

/** Failure location only, never proof that a key or medical data has been lost.
 * Codes contain no paths, aliases, identifiers, SQL or provider/exception messages.
 * No trusted-state cache and no change to the on-disk key or database format.
 */
enum class StorageOpenStage(val code:String) {
    UNKNOWN("ST00"), KEYSTORE_READ("KS01"), KEY_MISSING("KS02"), KEY_ALREADY_PRESENT("KS03"),
    WRAP_READ("KW01"), WRAP_FORMAT("KW02"), UNWRAP("KW03"), WRAP_MISSING("KW04"),
    DATABASE_OPEN("DB01"), DATABASE_FILE_UNAVAILABLE("DB02")
}

object StorageOpenDiagnostic {
    fun code(failure:Throwable):String {
        var stage=StorageOpenStage.UNKNOWN
        var family="OTHER"
        var current:Throwable?=failure
        // Bound traversal: even a malformed/cyclic cause chain cannot hang the failure screen.
        repeat(8) {
            val cause=current ?: return@repeat
            if(cause is KeyRecoveryRequired && stage==StorageOpenStage.UNKNOWN)stage=cause.stage
            // Allowlisted class names only; never render cause.message or toString().
            val known=when(cause.javaClass.name) {
                "javax.crypto.AEADBadTagException"->"TAG"
                "android.security.keystore.KeyPermanentlyInvalidatedException"->"INVALIDATED"
                "android.security.keystore.UserNotAuthenticatedException"->"AUTH"
                "android.security.KeyStoreException"->"KEYSTORE"
                "java.security.UnrecoverableKeyException"->"UNRECOVERABLE"
                "android.database.sqlite.SQLiteFullException"->"FULL"
                "android.database.sqlite.SQLiteDatabaseLockedException"->"BUSY"
                "android.database.sqlite.SQLiteCantOpenDatabaseException"->"CANTOPEN"
                "android.database.sqlite.SQLiteDatabaseCorruptException"->"SQLITE"
                "android.database.sqlite.SQLiteException", "net.zetetic.database.sqlcipher.SQLiteException"->"SQLITE"
                "java.io.FileNotFoundException"->"FILE"
                "java.io.IOException"->"IO"
                else->null
            }
            if(known!=null)family=known
            current=cause.cause
        }
        return "HRT-${stage.code}-$family"
    }
}
