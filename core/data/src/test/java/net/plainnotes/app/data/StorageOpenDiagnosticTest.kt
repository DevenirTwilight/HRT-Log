package net.plainnotes.app.data

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import javax.crypto.AEADBadTagException

class StorageOpenDiagnosticTest {
    @Test fun databaseOpenFailureIsNotReportedAsAnUnwrapFailure() {
        val cause=IllegalStateException("synthetic private SQL must not reach UI")
        val failure=KeyRecoveryRequired(cause,StorageOpenStage.DATABASE_OPEN)
        assertSame(cause,failure.cause)
        assertEquals("HRT-DB01-OTHER",StorageOpenDiagnostic.code(failure))
    }
    @Test fun authenticatedUnwrapAndFileReadHaveDifferentCodes() {
        assertEquals("HRT-KW03-TAG",StorageOpenDiagnostic.code(KeyRecoveryRequired(AEADBadTagException("synthetic secret"),StorageOpenStage.UNWRAP)))
        assertEquals("HRT-KW01-IO",StorageOpenDiagnostic.code(KeyRecoveryRequired(IOException("synthetic private path"),StorageOpenStage.WRAP_READ)))
    }
    @Test fun unknownExceptionTextAndIdentifiersNeverEnterTheCode() {
        val failure=KeyRecoveryRequired(IllegalArgumentException("synthetic UUID alias medical SQL"))
        assertEquals("HRT-ST00-OTHER",StorageOpenDiagnostic.code(failure))
        assertEquals("HRT-KS02-OTHER",StorageOpenDiagnostic.code(KeyRecoveryRequired(stage=StorageOpenStage.KEY_MISSING)))
    }
    @Test fun causeCyclesAreBounded() {
        val first=IllegalStateException("first");val second=IllegalStateException("second")
        first.initCause(second);second.initCause(first)
        assertEquals("HRT-ST00-OTHER",StorageOpenDiagnostic.code(first))
    }

    @Test fun unclassifiedOpenPreservesTheOriginalExceptionAndInnermostStage() {
        val failure=IllegalStateException("synthetic private generation path")
        val actual=runCatching {
            StorageOpenDiagnostic.at(StorageOpenStage.SESSION_SOURCE) {
                StorageOpenDiagnostic.at(StorageOpenStage.GENERATION_DIRECTORY) { throw failure }
            }
        }.exceptionOrNull()
        assertSame(failure,actual)
        assertEquals("HRT-LG01-STATE",StorageOpenDiagnostic.code(failure))
    }

    @Test fun explicitKeyFailureKeepsPriorityThroughAnOuterOpenStage() {
        val failure=KeyRecoveryRequired(AEADBadTagException("synthetic private bytes"),StorageOpenStage.UNWRAP)
        val actual=runCatching {
            StorageOpenDiagnostic.at(StorageOpenStage.GENERATION_DATABASE) { throw failure }
        }.exceptionOrNull()
        assertSame(failure,actual)
        assertEquals("HRT-KW03-TAG",StorageOpenDiagnostic.code(failure))
    }

    @Test fun aRecoveredExceptionRetainsTheOriginalDiagnosticStage() {
        val original=runCatching {
            StorageOpenDiagnostic.at(StorageOpenStage.GENERATION_DIRECTORY) {error("synthetic original")}
        }.exceptionOrNull()!!
        val recovered=IllegalStateException("synthetic recovery",original)
        runCatching {StorageOpenDiagnostic.at(StorageOpenStage.SESSION_SOURCE) {throw recovered}}
        assertEquals("HRT-LG01-STATE",StorageOpenDiagnostic.code(recovered))
    }

    @Test fun deviceAndInodeMismatchesRemainRejectedWithSeparateFixedReasons() {
        fun diagnostic(device:Boolean,inode:Boolean,recorded:Boolean):String {
            val failure=runCatching {
                StorageOpenDiagnostic.at(StorageOpenStage.GENERATION_DIRECTORY) {
                    LibraryGenerationContext.requireIdentity(device,inode,recorded)
                }
            }.exceptionOrNull() ?: error("A changed identity was accepted")
            return StorageOpenDiagnostic.code(failure)
        }

        LibraryGenerationContext.requireIdentity(deviceMatches=true,inodeMatches=true,recorded=true)
        assertEquals("HRT-LG01-RECORDED_DEVICE",diagnostic(device=false,inode=true,recorded=true))
        assertEquals("HRT-LG01-RECORDED_INODE",diagnostic(device=true,inode=false,recorded=true))
        assertEquals("HRT-LG01-RECORDED_BOTH",diagnostic(device=false,inode=false,recorded=true))
        assertEquals("HRT-LG01-HELD_DEVICE",diagnostic(device=false,inode=true,recorded=false))
        assertEquals("HRT-LG01-HELD_INODE",diagnostic(device=true,inode=false,recorded=false))
        assertEquals("HRT-LG01-HELD_BOTH",diagnostic(device=false,inode=false,recorded=false))
    }
}
