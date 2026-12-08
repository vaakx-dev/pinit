package app.pinit.mobile.net

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class DataSnapshot(
    val networkBytes: Long,
    val cacheHits: Int,
    val networkFetches: Int,
    val notModifiedCount: Int,
) {
    val totalRequests: Int get() = cacheHits + networkFetches
    val hitRatePercent: Int
        get() = if (totalRequests == 0) 0 else (cacheHits * 100) / totalRequests
}

class DataStats {
    private val bytes = AtomicLong(0L)
    private val hits = AtomicInteger(0)
    private val fetches = AtomicInteger(0)
    private val notModified = AtomicInteger(0)

    fun recordNetworkBytes(count: Long) {
        if (count > 0L) bytes.addAndGet(count)
    }

    fun recordCacheHit() {
        hits.incrementAndGet()
    }

    fun recordNetworkFetch() {
        fetches.incrementAndGet()
    }

    fun recordNotModified() {
        notModified.incrementAndGet()
        hits.incrementAndGet()
    }

    fun reset() {
        bytes.set(0L)
        hits.set(0)
        fetches.set(0)
        notModified.set(0)
    }

    fun snapshot(): DataSnapshot = DataSnapshot(
        networkBytes = bytes.get(),
        cacheHits = hits.get(),
        networkFetches = fetches.get(),
        notModifiedCount = notModified.get(),
    )
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> String.format("%.2f MB", bytes / 1_048_576.0)
    bytes >= 1_024L -> String.format("%.1f KB", bytes / 1_024.0)
    else -> "$bytes B"
}
