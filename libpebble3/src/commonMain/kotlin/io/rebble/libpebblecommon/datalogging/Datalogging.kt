package io.rebble.libpebblecommon.datalogging

import co.touchlab.kermit.Logger
import io.rebble.libpebblecommon.SystemAppIDs.SYSTEM_APP_UUID
import io.rebble.libpebblecommon.connection.WebServices
import io.rebble.libpebblecommon.services.WatchInfo
import io.rebble.libpebblecommon.structmapper.SBytes
import io.rebble.libpebblecommon.structmapper.SUInt
import io.rebble.libpebblecommon.structmapper.StructMappable
import io.rebble.libpebblecommon.util.DataBuffer
import io.rebble.libpebblecommon.util.Endian
import kotlin.uuid.Uuid

class Datalogging(
    private val webServices: WebServices,
    private val healthDataProcessor: HealthDataProcessor,
    private val healthCaptureDataProcessor: HealthCaptureDataProcessor,
    private val builtinWorkoutHeartRateDataProcessor: BuiltinWorkoutHeartRateDataProcessor,
    private val builtinWorkoutPpiDataProcessor: BuiltinWorkoutPpiDataProcessor,
    private val sleepCaptureDataProcessor: SleepCaptureDataProcessor,
) {
    private val logger = Logger.withTag("Datalogging")

    /**
     * Returns whether this payload may be ACKed to the watch.  Health Capture records are inserted
     * durably before returning true, so a process death or Bluetooth retry cannot silently lose
     * a high-resolution workout sample.
     */
    suspend fun logData(
        sessionId: UByte,
        uuid: Uuid,
        tag: UInt,
        data: ByteArray,
        watchInfo: WatchInfo,
        itemSize: UShort,
        itemsLeft: UInt,
    ): Boolean {
        // Handle health tags
        if (tag in HealthDataProcessor.HEALTH_TAGS) {
            return healthDataProcessor.handleSendDataItems(sessionId, data, itemsLeft)
        }

        if (uuid == HealthCaptureProtocol.APPLICATION_UUID &&
            tag == HealthCaptureProtocol.HEART_RATE_RECORD_TAG
        ) {
            return healthCaptureDataProcessor.process(data, itemSize)
        }

        if (uuid == SYSTEM_APP_UUID && tag == BuiltinWorkoutHeartRateProtocol.DATA_LOGGING_TAG) {
            return builtinWorkoutHeartRateDataProcessor.process(data, itemSize)
        }

        if (uuid == SYSTEM_APP_UUID && tag == BuiltinWorkoutPpiProtocol.DATA_LOGGING_TAG) {
            return builtinWorkoutPpiDataProcessor.process(data, itemSize)
        }

        if (uuid == SYSTEM_APP_UUID && isSleepCaptureTag(tag)) {
            return sleepCaptureDataProcessor.process(data, itemSize)
        }

        // Handle system-app datalogging tags
        if (uuid == SYSTEM_APP_UUID) {
            when (tag) {
                MEMFAULT_CHUNKS_TAG -> {
                    // A single SendDataItems payload can contain multiple items,
                    // each itemSize bytes. Parse each one as a MemfaultChunk.
                    val size = itemSize.toInt()
                    var offset = 0
                    while (offset + size <= data.size) {
                        val itemData = data.copyOfRange(offset, offset + size)
                        val chunk = MemfaultChunk()
                        chunk.fromBytes(DataBuffer(itemData.toUByteArray()))
                        webServices.uploadMemfaultChunk(chunk.bytes.get().toByteArray(), watchInfo)
                        offset += size
                    }
                }
                ANALYTICS_HEARTBEAT_TAG -> {
                    // Fixed-size native_heartbeat_record items (no inner length prefix).
                    val size = itemSize.toInt()
                    if (size <= 0) {
                        logger.w { "Analytics heartbeat with itemSize=$size; ignoring" }
                        return true
                    }
                    var offset = 0
                    while (offset + size <= data.size) {
                        val itemData = data.copyOfRange(offset, offset + size)
                        webServices.uploadAnalyticsHeartbeat(itemData, watchInfo)
                        offset += size
                    }
                }
            }
        }
        return true
    }

    fun openSession(sessionId: UByte, tag: UInt, applicationUuid: Uuid, itemSize: UShort) {
        if (tag in HealthDataProcessor.HEALTH_TAGS) {
            healthDataProcessor.handleSessionOpen(sessionId, tag, applicationUuid, itemSize)
        }
        if (applicationUuid == HealthCaptureProtocol.APPLICATION_UUID &&
            tag == HealthCaptureProtocol.HEART_RATE_RECORD_TAG
        ) {
            logger.d { "HEALTH_CAPTURE_DATALOG session=$sessionId itemSize=$itemSize opened" }
        }
        if (applicationUuid == SYSTEM_APP_UUID && tag == BuiltinWorkoutHeartRateProtocol.DATA_LOGGING_TAG) {
            logger.d { "BUILTIN_WORKOUT_HR session=$sessionId itemSize=$itemSize opened" }
        }
        if (applicationUuid == SYSTEM_APP_UUID && tag == BuiltinWorkoutPpiProtocol.DATA_LOGGING_TAG) {
            logger.d { "BUILTIN_WORKOUT_PPI session=$sessionId itemSize=$itemSize opened" }
        }
        if (applicationUuid == SYSTEM_APP_UUID && isSleepCaptureTag(tag)) {
            logger.d { "SLEEP_CAPTURE session=$sessionId itemSize=$itemSize opened" }
        }
    }

    fun closeSession(sessionId: UByte, tag: UInt) {
        if (tag in HealthDataProcessor.HEALTH_TAGS) {
            healthDataProcessor.handleSessionClose(sessionId)
        }
        if (tag == HealthCaptureProtocol.HEART_RATE_RECORD_TAG) {
            logger.d { "HEALTH_CAPTURE_DATALOG session=$sessionId closed" }
        }
        if (tag == BuiltinWorkoutHeartRateProtocol.DATA_LOGGING_TAG) {
            logger.d { "BUILTIN_WORKOUT_HR session=$sessionId closed" }
        }
        if (tag == BuiltinWorkoutPpiProtocol.DATA_LOGGING_TAG) {
            logger.d { "BUILTIN_WORKOUT_PPI session=$sessionId closed" }
        }
        if (isSleepCaptureTag(tag)) {
            logger.d { "SLEEP_CAPTURE session=$sessionId closed" }
        }
    }

    companion object {
        private val MEMFAULT_CHUNKS_TAG: UInt = 86u
        private val ANALYTICS_HEARTBEAT_TAG: UInt = 87u
    }

    private fun isSleepCaptureTag(tag: UInt): Boolean =
        tag == SleepCaptureProtocol.DATA_LOGGING_TAG || tag == SleepCaptureProtocol.DATA_LOGGING_TAG_V2
}

class MemfaultChunk : StructMappable() {
    val chunkSize: SUInt = SUInt(m, 0u, Endian.Little)
    val bytes: SBytes = SBytes(m).apply { linkWithSize(chunkSize) }
}
