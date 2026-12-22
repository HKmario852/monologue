package io.hkmario.monologue

import io.hkmario.monologue.data.AttemptLog
import io.hkmario.monologue.data.NativeReadGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeReadGuardTest {
    private class Memory: AttemptLog {
        val keys=mutableSetOf<String>()
        override fun has(key: String)=key in keys
        override fun mark(key: String) { keys+=key }
        override fun clear(key: String) { keys-=key }
    }

    @Test fun marksBeforeReading() {
        val log=Memory(); var markedWhenRan=false
        NativeReadGuard(log).run("a|1",clearOnReturn=false) { markedWhenRan=log.has("a|1"); 5 }
        assertTrue(markedWhenRan)
    }
    @Test fun abortingReadLeavesMarkerAndNextRunSkips() {
        val log=Memory(); var runs=0
        try { NativeReadGuard(log).run("a|1",clearOnReturn=true) { runs++; throw IllegalStateException("simulated abort") } } catch(_: IllegalStateException) {}
        assertTrue(log.has("a|1"))
        assertNull(NativeReadGuard(log).run("a|1",clearOnReturn=true) { runs++; 1 })
        assertEquals(1,runs)
    }
    @Test fun successKeepsOrClearsAsAsked() {
        val log=Memory()
        assertEquals(7,NativeReadGuard(log).run("k",clearOnReturn=true) { 7 }); assertFalse(log.has("k"))
        assertEquals(7,NativeReadGuard(log).run("k",clearOnReturn=false) { 7 }); assertTrue(log.has("k"))
    }
    @Test fun newFileVersionIsNotSkipped() {
        val log=Memory(); log.mark("a|1")
        assertEquals(2,NativeReadGuard(log).run("a|2",clearOnReturn=false) { 2 })
    }
    @Test fun attemptClearsMarkerOnNormalReturnAndIoFailure() {
        val log=Memory(); val g=NativeReadGuard(log)
        assertNull(g.attempt("k") { null }); assertFalse(log.has("k"))
        try { g.attempt("k") { throw java.io.IOException("net") } } catch(_: java.io.IOException) {}
        assertFalse(log.has("k"))
    }
    @Test fun attemptKeepsMarkerOnOtherFailureAndMarksBeforeRunning() {
        val log=Memory(); var marked=false
        try { g(log).attempt("k") { marked=log.has("k"); throw IllegalStateException("abort") } } catch(_: IllegalStateException) {}
        assertTrue(marked); assertTrue(log.has("k"))
    }
    @Test fun aFileListedWithoutItsDurationIsNotDroppedByTheMinimum() {
        // Listed by file name after a native read crash: its duration is unknown (0), so 最短長度 can't judge it.
        assertTrue(io.hkmario.monologue.data.meetsMinimumDuration(0,30_000))
        assertTrue(io.hkmario.monologue.data.meetsMinimumDuration(45_000,30_000))
        assertFalse(io.hkmario.monologue.data.meetsMinimumDuration(10_000,30_000))
    }
    private fun g(log: AttemptLog)=NativeReadGuard(log)
}
