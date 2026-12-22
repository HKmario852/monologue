package io.hkmario.monologue.data

import android.content.SharedPreferences

/** Whether a song of [durationMs] passes 最短長度 ([minimum]); 0 means unknown (a file listed by name after a native read crash) and passes. */
fun meetsMinimumDuration(durationMs: Long, minimum: Long): Boolean = durationMs==0L || durationMs>=minimum

/** Durable record of native reads that were started; survives a process abort. */
interface AttemptLog {
    fun has(key: String): Boolean
    fun mark(key: String)
    fun clear(key: String)
}

/** SharedPreferences-backed log; [mark] uses commit() so the write is on disk before the native call. */
class PrefsAttemptLog(private val prefs: SharedPreferences): AttemptLog {
    override fun has(key: String)=prefs.contains(key)
    override fun mark(key: String) { prefs.edit().putBoolean(key,true).commit() }
    override fun clear(key: String) { prefs.edit().remove(key).apply() }
}

/**
 * Runs a native tag read at most once per key if it kills the process: the attempt is recorded
 * durably first, so a platform abort (uncatchable) is not retried on the next launch.
 * A throwing read leaves the marker too; the caller clears it for failures that are safe to retry.
 */
class NativeReadGuard(val log: AttemptLog) {
    fun has(key: String)=log.has(key)
    fun clear(key: String) = log.clear(key)
    /** Returns null without running [read] when [key] was already attempted. */
    inline fun <T> run(key: String, clearOnReturn: Boolean, read: () -> T): T? {
        if(log.has(key)) return null
        log.mark(key)
        val value=read()
        if(clearOnReturn) log.clear(key)
        return value
    }
    /**
     * Runs a read that the caller already knows has not been attempted: marks first, then clears the marker when the read
     * returns or fails with an [java.io.IOException] (network, retryable). Only a process abort mid-read leaves it set.
     */
    inline fun <T> attempt(key: String, read: () -> T): T {
        log.mark(key)
        try { val value=read(); log.clear(key); return value }
        catch(e: java.io.IOException) { log.clear(key); throw e }
    }
}
