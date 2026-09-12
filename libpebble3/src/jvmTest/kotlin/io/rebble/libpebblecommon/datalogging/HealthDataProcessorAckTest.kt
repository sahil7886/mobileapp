package io.rebble.libpebblecommon.datalogging

import io.rebble.libpebblecommon.SystemAppIDs.SYSTEM_APP_UUID
import io.rebble.libpebblecommon.database.dao.HealthDao
import io.rebble.libpebblecommon.database.entity.HealthStatDao
import io.rebble.libpebblecommon.database.entity.OverlayDataEntity
import io.rebble.libpebblecommon.health.OverlayType
import kotlinx.coroutines.test.runTest
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val OVERLAY_ITEM_SIZE = 26
private const val HEALTH_OVERLAY_TAG = 84

private fun encodedSleep(start: Long = 1_725_084_960L, duration: Long = 420 * 60L): ByteArray {
    val bytes = ByteArray(OVERLAY_ITEM_SIZE)
    var cursor = 0
    fun putU16(value: Int) {
        bytes[cursor++] = value.toByte()
        bytes[cursor++] = (value ushr 8).toByte()
    }
    fun putU32(value: Long) {
        repeat(4) { shift -> bytes[cursor++] = (value ushr (shift * 8)).toByte() }
    }
    putU16(3)
    putU16(OVERLAY_ITEM_SIZE)
    putU16(OverlayType.Sleep.value)
    putU32(0)
    putU32(start)
    putU32(duration)
    repeat(4) { putU16(0) }
    return bytes
}

private class PersistenceFailure(message: String) : RuntimeException(message)

class HealthDataProcessorAckTest {
    @Test
    fun successfulAck_isObservedAfterDatabaseInsertionReturns() = runTest {
        val events = mutableListOf<String>()
        val inserted = mutableListOf<OverlayDataEntity>()
        val processor = processor(events) { records ->
            events += "insert:start"
            inserted += records
            events += "insert:return"
        }
        processor.handleSessionOpen(
            31u,
            HEALTH_OVERLAY_TAG.toUInt(),
            SYSTEM_APP_UUID,
            OVERLAY_ITEM_SIZE.toUShort(),
        )

        val mayAck = processor.handleSendDataItems(31u, encodedSleep(), itemsLeft = 1u)
        events += "caller:ack=$mayAck"
        val trace = "events=$events\ninserted=$inserted"

        assertTrue(mayAck, trace)
        assertEquals(listOf("lookup", "insert:start", "insert:return", "caller:ack=true"), events, trace)
        assertEquals(1, inserted.size, trace)
        assertEquals(420 * 60L, inserted.single().duration, trace)
    }

    @Test
    fun databaseFailure_preventsSuccessfulAckFromBeingReturned() = runTest {
        val events = mutableListOf<String>()
        val processor = processor(events) {
            events += "insert:throw"
            throw PersistenceFailure("simulated durable-store failure")
        }
        processor.handleSessionOpen(
            32u,
            HEALTH_OVERLAY_TAG.toUInt(),
            SYSTEM_APP_UUID,
            OVERLAY_ITEM_SIZE.toUShort(),
        )

        var mayAck: Boolean? = null
        var failure: Throwable? = null
        try {
            mayAck = processor.handleSendDataItems(32u, encodedSleep(), itemsLeft = 1u)
        } catch (error: Throwable) {
            failure = error
        }
        val trace = "events=$events\nmayAck=$mayAck\nfailure=${failure?.message}"

        assertEquals(null, mayAck, trace)
        assertTrue(failure is PersistenceFailure, trace)
        assertEquals(listOf("lookup", "insert:throw"), events, trace)
    }

    @Test
    fun unknownSession_returnsNackWithoutTouchingDatabase() = runTest {
        val events = mutableListOf<String>()
        val processor = processor(events) { events += "unexpected insert" }

        val mayAck = processor.handleSendDataItems(33u, encodedSleep(), itemsLeft = 1u)
        val trace = "events=$events\nmayAck=$mayAck"

        assertFalse(mayAck, trace)
        assertTrue(events.isEmpty(), trace)
    }

    private fun processor(
        events: MutableList<String>,
        insert: (List<OverlayDataEntity>) -> Unit,
    ): HealthDataProcessor {
        val healthDao = Proxy.newProxyInstance(
            HealthDao::class.java.classLoader,
            arrayOf(HealthDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getOverlayAtStartTimeAndType" -> {
                    events += "lookup"
                    null
                }
                "insertOverlayData" -> {
                    @Suppress("UNCHECKED_CAST")
                    insert(args!![0] as List<OverlayDataEntity>)
                    Unit
                }
                "toString" -> "HealthDaoTestProxy"
                else -> error("Unexpected HealthDao call in ACK test: ${method.name}")
            }
        } as HealthDao
        val healthStatDao = Proxy.newProxyInstance(
            HealthStatDao::class.java.classLoader,
            arrayOf(HealthStatDao::class.java),
        ) { _, method, _ -> error("Unexpected HealthStatDao call in ACK test: ${method.name}") } as HealthStatDao
        return HealthDataProcessor(healthDao, healthStatDao)
    }
}
