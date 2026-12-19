package com.sneha.videotracker.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * Limits page requests per host: at most [PER_HOST] at a time and [GAP_MS] between starts, so a network refresh
 * (many sub-sites on one server) doesn't look like a burst and get rate-limited (HTTP 429).
 */
object HostGate {
    const val PER_HOST = 2
    const val GAP_MS = 300L
    @PublishedApi internal class Gate { val sem = Semaphore(PER_HOST, true); @Volatile var lastStart = 0L }
    @PublishedApi internal val gates = ConcurrentHashMap<String, Gate>()

    /** Registrable-ish key: the last two labels, so images.x.com and x.com share a gate. */
    @PublishedApi internal fun key(host: String) = host.lowercase().removePrefix("www.").split('.').takeLast(2).joinToString(".")

    inline fun <T> run(host: String, block: () -> T): T {
        val g = gates.getOrPut(key(host)) { Gate() }
        g.sem.acquire()
        try {
            synchronized(g) {
                val wait = g.lastStart + GAP_MS - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                g.lastStart = System.currentTimeMillis()
            }
            return block()
        } finally { g.sem.release() }
    }
}
