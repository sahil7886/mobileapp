package io.rebble.libpebblecommon.health

import io.rebble.libpebblecommon.health.parsers.parseOverlayData
import io.rebble.libpebblecommon.services.groupSleepSessions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val OVERLAY_RECORD_SIZE = 26

private data class WireOverlay(
    val version: Int = 3,
    val rawType: Int,
    val offsetUtc: Long = 0,
    val start: Long,
    val duration: Long,
    val steps: Int = 0,
    val restingKcal: Int = 0,
    val activeKcal: Int = 0,
    val distanceCm: Int = 0,
)

private fun List<WireOverlay>.encode(): ByteArray {
    val bytes = ByteArray(size * OVERLAY_RECORD_SIZE)
    var cursor = 0

    fun putU16(value: Int) {
        bytes[cursor++] = value.toByte()
        bytes[cursor++] = (value ushr 8).toByte()
    }

    fun putU32(value: Long) {
        repeat(4) { shift -> bytes[cursor++] = (value ushr (shift * 8)).toByte() }
    }

    forEach { record ->
        putU16(record.version)
        putU16(OVERLAY_RECORD_SIZE)
        putU16(record.rawType)
        putU32(record.offsetUtc)
        putU32(record.start)
        putU32(record.duration)
        putU16(record.steps)
        putU16(record.restingKcal)
        putU16(record.activeKcal)
        putU16(record.distanceCm)
    }
    return bytes
}

private fun debugDump(records: List<WireOverlay>, parsed: Any): String =
    "wireRecords=${records.joinToString()}\nparsed=$parsed"

class OverlayPipelineTest {
    @Test
    fun firmwareV3WalkRecord_decodesEveryField() {
        val wire = listOf(
            WireOverlay(
                rawType = OverlayType.Walk.value,
                offsetUtc = 14_400,
                start = 1_725_084_000,
                duration = 901,
                steps = 1_337,
                restingKcal = 12,
                activeKcal = 44,
                distanceCm = 58_765,
            ),
        )
        val parsed = parseOverlayData(wire.encode(), OVERLAY_RECORD_SIZE.toUShort())
        val debug = debugDump(wire, parsed)

        assertEquals(1, parsed.size, debug)
        assertEquals(OverlayType.Walk.value, parsed.single().type, debug)
        assertEquals(14_400, parsed.single().offsetUTC, debug)
        assertEquals(1_725_084_000L, parsed.single().startTime, debug)
        assertEquals(901L, parsed.single().duration, debug)
        assertEquals(1_337, parsed.single().steps, debug)
        assertEquals(12, parsed.single().restingKiloCalories, debug)
        assertEquals(44, parsed.single().activeKiloCalories, debug)
        assertEquals(58_765, parsed.single().distanceCm, debug)
    }

    @Test
    fun aug31SleepWirePayload_survivesParserAndUiGrouping() {
        val bedtime = 1_725_084_960L // 00:36 local in the captured Aug 31 replay.
        val wire = listOf(
            WireOverlay(rawType = OverlayType.Sleep.value, start = bedtime, duration = 420 * 60L),
            WireOverlay(rawType = OverlayType.DeepSleep.value, start = bedtime + 52 * 60L, duration = 48 * 60L),
            WireOverlay(rawType = OverlayType.DeepSleep.value, start = bedtime + 141 * 60L, duration = 39 * 60L),
            WireOverlay(rawType = OverlayType.DeepSleep.value, start = bedtime + 224 * 60L, duration = 51 * 60L),
            WireOverlay(rawType = OverlayType.DeepSleep.value, start = bedtime + 331 * 60L, duration = 38 * 60L),
        )
        val parsed = parseOverlayData(wire.encode(), OVERLAY_RECORD_SIZE.toUShort())
        val sessions = groupSleepSessions(parsed)
        val debug = debugDump(wire, "parsed=$parsed\nsessions=$sessions")

        assertEquals(5, parsed.size, debug)
        assertEquals(1, sessions.size, debug)
        assertEquals(420 * 60L, sessions.single().totalSleep, debug)
        assertEquals(176 * 60L, sessions.single().deepSleep, debug)
        assertEquals(bedtime, sessions.single().start, debug)
        assertEquals(bedtime + 420 * 60L, sessions.single().end, debug)
    }

    @Test
    fun unknownRecordBetweenSleepRecords_doesNotMisalignFollowingRecord() {
        val wire = listOf(
            WireOverlay(rawType = OverlayType.Sleep.value, start = 10_000, duration = 3_600),
            WireOverlay(rawType = 0x7fff, start = 20_000, duration = 111),
            WireOverlay(rawType = OverlayType.DeepSleep.value, start = 10_600, duration = 900),
        )
        val parsed = parseOverlayData(wire.encode(), OVERLAY_RECORD_SIZE.toUShort())
        val debug = debugDump(wire, parsed)

        assertEquals(2, parsed.size, debug)
        assertEquals(listOf(OverlayType.Sleep.value, OverlayType.DeepSleep.value), parsed.map { it.type }, debug)
        assertEquals(10_600L, parsed.last().startTime, debug)
        assertEquals(900L, parsed.last().duration, debug)
    }

    @Test
    fun replayedPayload_isStableAndDeduplicatable() {
        val wire = listOf(
            WireOverlay(rawType = OverlayType.Sleep.value, start = 50_000, duration = 25_200),
            WireOverlay(rawType = OverlayType.DeepSleep.value, start = 52_000, duration = 10_560),
        )
        val first = parseOverlayData(wire.encode(), OVERLAY_RECORD_SIZE.toUShort())
        val replay = parseOverlayData(wire.encode(), OVERLAY_RECORD_SIZE.toUShort())
        val debug = debugDump(wire, "first=$first\nreplay=$replay")

        assertEquals(first, replay, debug)
        assertEquals(first.map { it.startTime to it.type }.distinct().size, first.size, debug)
    }

    @Test
    fun trailingPartialRecord_isIgnoredWithoutLosingCompleteSleepRecord() {
        val wire = listOf(WireOverlay(rawType = OverlayType.Sleep.value, start = 70_000, duration = 25_200))
        val payload = wire.encode() + byteArrayOf(3, 0, 26, 0, 2)
        val parsed = parseOverlayData(payload, OVERLAY_RECORD_SIZE.toUShort())
        val debug = "payloadBytes=${payload.size}\n${debugDump(wire, parsed)}"

        assertEquals(1, parsed.size, debug)
        assertTrue(parsed.single().duration > 0, debug)
    }
}
