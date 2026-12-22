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
}
