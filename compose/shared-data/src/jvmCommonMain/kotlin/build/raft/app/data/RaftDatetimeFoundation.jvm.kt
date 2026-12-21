package build.raft.app.data

import java.time.ZoneId
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone

internal actual fun ensurePlatformSystemTimeZoneChangeObserver(onChanged: () -> Unit) {
    platformSystemTimeZoneFallback = ::javaDefaultTimeZone
}

/** Java's default zone: the full zone behind a legacy id (`PST`), else its offset right now. */
private fun javaDefaultTimeZone(): TimeZone {
    val zone = java.util.TimeZone.getDefault()
    return ZoneId.SHORT_IDS[zone.id]?.let { TimeZoneContext.System.getOrNull(it) }
        ?: UtcOffset(seconds = zone.getOffset(System.currentTimeMillis()) / 1_000).asTimeZone()
}
