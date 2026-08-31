package coredevices.pebble.health

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeHeartRateExporterTest {
    @Test
    fun syncIdentifier_isStableForTheStoredPebbleSequence() {
        val firstAttempt = HeartRateExportSample(timestampSeconds = 1_725_000_000, beatsPerMinute = 61)
        val replay = HeartRateExportSample(timestampSeconds = 1_725_000_000, beatsPerMinute = 61)

        assertEquals(firstAttempt.syncIdentifier, replay.syncIdentifier)
        assertEquals(
            "coredevices.pebble.health.hr.v1.1725000000",
            firstAttempt.syncIdentifier,
        )
    }

    @Test
    fun rejectsInvalidSensorValuesBeforeTheyReachHealthKit() {
        assertFailsWith<IllegalArgumentException> {
            HeartRateExportSample(timestampSeconds = 1, beatsPerMinute = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            HeartRateExportSample(timestampSeconds = 1, beatsPerMinute = 301)
        }
        assertFailsWith<IllegalArgumentException> {
            HeartRateExportSample(timestampSeconds = 0, beatsPerMinute = 60)
        }
    }

    @Test
    fun workerRecordsUseTheirPersistentWorkoutAndSequenceIdentity() {
        val sample = HeartRateExportSample(
            timestampSeconds = 1_725_000_005,
            beatsPerMinute = 145,
            sourceRecordId = "health-capture-v1:1725000000:39",
        )

        assertEquals(
            "coredevices.pebble.health.hr.v1.health-capture-v1:1725000000:39",
            sample.syncIdentifier,
        )
    }

    @Test
    fun correctedWorkout_keepsIdentityAndRaisesVersion() {
        val original = workout(endEpochSeconds = 1_725_003_600, syncVersion = 1)
        val correction = workout(endEpochSeconds = 1_725_002_400, syncVersion = 2)

        assertEquals(original.syncIdentifier, correction.syncIdentifier)
        assertEquals(1, original.syncVersion)
        assertEquals(2, correction.syncVersion)
    }

    private fun workout(endEpochSeconds: Long, syncVersion: Int) = WorkoutHeartRateExport(
        sourceRecordId = "builtin-workout-v1:1725000000:6",
        type = WorkoutHeartRateExportType.Running,
        startEpochSeconds = 1_725_000_000,
        endEpochSeconds = endEpochSeconds,
        heartRateSamples = emptyList(),
        syncVersion = syncVersion,
    )
}
