package coredevices.pebble.ui

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HealthExportStatusScreenTest {

    @Test
    fun correctedEnd_usesWorkoutStartDate() {
        val start = epoch(2026, 8, 29, 10, 0)
        val recordedEnd = epoch(2026, 8, 29, 12, 0)

        assertEquals(
            epoch(2026, 8, 29, 11, 30),
            resolveCorrectedWorkoutEnd(start, recordedEnd, 11, 30, TimeZone.UTC),
        )
    }

    @Test
    fun correctedEnd_rollsPastMidnight() {
        val start = epoch(2026, 8, 29, 23, 30)
        val recordedEnd = epoch(2026, 8, 30, 1, 0)

        assertEquals(
            epoch(2026, 8, 30, 0, 15),
            resolveCorrectedWorkoutEnd(start, recordedEnd, 0, 15, TimeZone.UTC),
        )
    }

    @Test
    fun correctedEnd_rejectsTimeAfterRecordedStop() {
        val start = epoch(2026, 8, 29, 10, 0)
        val recordedEnd = epoch(2026, 8, 29, 12, 0)

        assertNull(resolveCorrectedWorkoutEnd(start, recordedEnd, 12, 1, TimeZone.UTC))
    }
}

private fun epoch(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
    LocalDateTime(year, month, day, hour, minute).toInstant(TimeZone.UTC).epochSeconds
