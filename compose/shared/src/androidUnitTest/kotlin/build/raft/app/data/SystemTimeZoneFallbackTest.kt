package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class SystemTimeZoneFallbackTest {
    @Test
    fun aLegacyThreeLetterDefaultZoneKeepsTheRightLocalTime() {
        val original = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("PST"))
            invalidateCachedSystemTimeZone()

            val zone = cachedSystemDefaultTimeZone()

            // Pacific time, daylight saving included.
            assertEquals(-8 * 3600, zone.offsetAt(Instant.parse("2026-01-15T12:00:00Z")).totalSeconds)
            assertEquals(-7 * 3600, zone.offsetAt(Instant.parse("2026-07-15T12:00:00Z")).totalSeconds)
        } finally {
            java.util.TimeZone.setDefault(original)
            invalidateCachedSystemTimeZone()
        }
    }
}
