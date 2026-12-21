package app.finlet.android.library

import java.util.concurrent.ConcurrentHashMap

/**
 * One in-memory answer per key with a time to live — the app's copy of
 * `MemoCache` (ContentCache.swift). For data that doesn't carry watch state;
 * cleared on every session change.
 */
class MemoCache<V : Any>(
    private val ttlMillis: Long = 300_000L,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Entry<V>(val value: V, val storedAt: Long)

    private val entries = ConcurrentHashMap<String, Entry<V>>()

    fun get(key: String): V? = entries[key]?.takeIf { nowMillis() - it.storedAt < ttlMillis }?.value

    fun put(key: String, value: V) {
        entries[key] = Entry(value, nowMillis())
    }

    fun clear() = entries.clear()
}
