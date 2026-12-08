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
}
