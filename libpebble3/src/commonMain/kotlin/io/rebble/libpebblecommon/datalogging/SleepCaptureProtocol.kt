package io.rebble.libpebblecommon.datalogging

import io.rebble.libpebblecommon.database.entity.SleepCaptureSampleEntity

/** UUID_SYSTEM sleep-capture wire contracts shared with PebbleOS. */
object SleepCaptureProtocol {
    /** Legacy 14-byte stream emitted by the first firmware implementation. */
    const val DATA_LOGGING_TAG: UInt = 90u
    /** Version 2 uses a 32-bit sequence so high-rate PPI capture cannot wrap overnight. */
    const val DATA_LOGGING_TAG_V2: UInt = 91u

    /** Legacy record size retained so buffered version 1 records remain importable. */
    const val RECORD_SIZE_BYTES = 14
    const val RECORD_SIZE_BYTES_V2 = 16

    const val TYPE_PPI = 1
    const val TYPE_BPM = 2
    const val TYPE_MOTION = 3
    const val TYPE_SESSION = 4

    const val FLAG_COMPLETE = 1 shl 3
    const val FLAG_DROPPED = 1 shl 4

    private const val TYPE_MASK = 0x07
    private const val FLAGS_MASK = FLAG_COMPLETE or FLAG_DROPPED
    private const val VERSION_SHIFT = 6
    private const val RECORD_VERSION_V1 = 1
    private const val RECORD_VERSION_V2 = 2
    private const val RECORD_ID_PREFIX_V1 = "sleep-capture-v1"
    private const val RECORD_ID_PREFIX_V2 = "sleep-capture-v2"

    /**
     * Version 1 bytes: session ID (0..3), sequence (4..5), UTC timestamp (6..9), value
     * (10..11), signed quality (12), version/type/flags (13).
     *
     * Version 2 bytes: session ID (0..3), sequence (4..7), UTC timestamp (8..11), value
     * (12..13), signed quality (14), version/type/flags (15). Timestamp precision is
     * deliberately seconds: the Pebble HRM API does not expose a millisecond timestamp for each
     * accepted PPI event.
     */
    fun decode(record: ByteArray, receivedAtEpochSeconds: Long): SleepCaptureSampleEntity? {
        val layout = when (record.size) {
            RECORD_SIZE_BYTES -> SleepCaptureRecordLayout(
                version = RECORD_VERSION_V1,
                sequence = record.readUInt16LE(4).toLong(),
                timestamp = record.readUInt32LE(6),
                value = record.readUInt16LE(10),
                quality = record[12].toInt(),
                typeFlags = record[13].unsigned(),
                recordIdPrefix = RECORD_ID_PREFIX_V1,
            )
            RECORD_SIZE_BYTES_V2 -> SleepCaptureRecordLayout(
                version = RECORD_VERSION_V2,
                sequence = record.readUInt32LE(4),
                timestamp = record.readUInt32LE(8),
                value = record.readUInt16LE(12),
                quality = record[14].toInt(),
                typeFlags = record[15].unsigned(),
                recordIdPrefix = RECORD_ID_PREFIX_V2,
            )
            else -> return null
        }
        if ((layout.typeFlags ushr VERSION_SHIFT) != layout.version) return null

        val sessionId = record.readUInt32LE(0)
        val sampleType = layout.typeFlags and TYPE_MASK
        val flags = layout.typeFlags and FLAGS_MASK
        if (sessionId == 0L || layout.timestamp == 0L || sampleType !in TYPE_PPI..TYPE_SESSION) {
            return null
        }
        if (layout.typeFlags and 0x20 != 0) return null

        val complete = flags and FLAG_COMPLETE != 0
        if (sampleType == TYPE_SESSION && !complete && layout.value != 0) return null
        if (sampleType != TYPE_SESSION && complete) return null
        if (sampleType != TYPE_SESSION && flags and FLAG_DROPPED != 0) return null
        if (sampleType == TYPE_SESSION && flags and FLAG_DROPPED != 0 && !complete) return null
        if (sampleType == TYPE_PPI && layout.value == 0) return null

        return SleepCaptureSampleEntity(
            recordId = "${layout.recordIdPrefix}:$sessionId:${layout.sequence}",
            sessionId = sessionId,
            sequence = layout.sequence,
            timestampEpochSeconds = layout.timestamp,
            value = layout.value,
            quality = layout.quality,
            sampleType = sampleType,
            flags = flags,
            receivedAtEpochSeconds = receivedAtEpochSeconds,
        )
    }

    private fun ByteArray.readUInt16LE(offset: Int): Int =
        this[offset].unsigned() or (this[offset + 1].unsigned() shl 8)

    private fun ByteArray.readUInt32LE(offset: Int): Long =
        (this[offset].unsigned().toLong()) or
            (this[offset + 1].unsigned().toLong() shl 8) or
            (this[offset + 2].unsigned().toLong() shl 16) or
            (this[offset + 3].unsigned().toLong() shl 24)

    private fun Byte.unsigned(): Int = toInt() and 0xff

    private data class SleepCaptureRecordLayout(
        val version: Int,
        val sequence: Long,
        val timestamp: Long,
        val value: Int,
        val quality: Int,
        val typeFlags: Int,
        val recordIdPrefix: String,
    )
}
