package io.rebble.libpebblecommon.datalogging

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.rebble.libpebblecommon.SystemAppIDs.SYSTEM_APP_UUID
import io.rebble.libpebblecommon.database.Database
import io.rebble.libpebblecommon.health.OverlayType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val RECORD_SIZE = 26
private const val OVERLAY_TAG = 84

private fun sleepRecord(start: Long, duration: Long, type: OverlayType): ByteArray {
    val bytes = ByteArray(RECORD_SIZE)
    var cursor = 0

    fun putU16(value: Int) {
        bytes[cursor++] = value.toByte()
        bytes[cursor++] = (value ushr 8).toByte()
    }

    fun putU32(value: Long) {
        repeat(4) { shift -> bytes[cursor++] = (value ushr (shift * 8)).toByte() }
    }

    putU16(3)
    putU16(RECORD_SIZE)
    putU16(type.value)
    putU32(0)
    putU32(start)
    putU32(duration)
    repeat(4) { putU16(0) }
    return bytes
}

class HealthOverlayPersistenceIntegrationTest {
    @Test
    fun ackIsReturnedOnlyAfterSleepIsQueryableFromRealDatabase() = runTest {
        withDatabase { database, debug ->
            val processor = HealthDataProcessor(database.healthDao(), database.healthStatDao())
            val sessionId = 17.toUByte()
            val start = 1_725_084_960L
            processor.handleSessionOpen(sessionId, OVERLAY_TAG.toUInt(), SYSTEM_APP_UUID, RECORD_SIZE.toUShort())

            val mayAck = processor.handleSendDataItems(
                sessionId,
                sleepRecord(start, 420 * 60L, OverlayType.Sleep),
                itemsLeft = 1u,
            )
            val persisted = database.healthDao().getAllOverlayEntries()
            val trace = "$debug\nmayAck=$mayAck\npersisted=$persisted"

            assertTrue(mayAck, trace)
            assertEquals(1, persisted.size, trace)
            assertEquals(start, persisted.single().startTime, trace)
            assertEquals(420 * 60L, persisted.single().duration, trace)
            assertEquals(OverlayType.Sleep.value, persisted.single().type, trace)
        }
    }

    @Test
    fun reconnectReplay_isAcknowledgedWithoutDuplicateRows() = runTest {
        withDatabase { database, debug ->
            val processor = HealthDataProcessor(database.healthDao(), database.healthStatDao())
            val sessionId = 18.toUByte()
            val payload = sleepRecord(1_725_084_960L, 420 * 60L, OverlayType.Sleep)
            processor.handleSessionOpen(sessionId, OVERLAY_TAG.toUInt(), SYSTEM_APP_UUID, RECORD_SIZE.toUShort())

            val firstAck = processor.handleSendDataItems(sessionId, payload, itemsLeft = 1u)
            val replayAck = processor.handleSendDataItems(sessionId, payload, itemsLeft = 1u)
            val persisted = database.healthDao().getAllOverlayEntries()
            val trace = "$debug\nfirstAck=$firstAck replayAck=$replayAck\npersisted=$persisted"

            assertTrue(firstAck, trace)
            assertTrue(replayAck, trace)
            assertEquals(1, persisted.size, trace)
        }
    }

    @Test
    fun unknownOrClosedSession_isNotAcknowledgedAndWritesNothing() = runTest {
        withDatabase { database, debug ->
            val processor = HealthDataProcessor(database.healthDao(), database.healthStatDao())
            val payload = sleepRecord(1_725_084_960L, 420 * 60L, OverlayType.Sleep)
            val unknownAck = processor.handleSendDataItems(19u, payload, itemsLeft = 1u)
            processor.handleSessionOpen(20u, OVERLAY_TAG.toUInt(), SYSTEM_APP_UUID, RECORD_SIZE.toUShort())
            processor.handleSessionClose(20u)
            val closedAck = processor.handleSendDataItems(20u, payload, itemsLeft = 1u)
            val persisted = database.healthDao().getAllOverlayEntries()
            val trace = "$debug\nunknownAck=$unknownAck closedAck=$closedAck\npersisted=$persisted"

            assertFalse(unknownAck, trace)
            assertFalse(closedAck, trace)
            assertTrue(persisted.isEmpty(), trace)
        }
    }

    @Test
    fun databaseFailure_escapesBeforeAnAckCanBeReturned() = runTest {
        withDatabase { database, debug ->
            val processor = HealthDataProcessor(database.healthDao(), database.healthStatDao())
            val sessionId = 21.toUByte()
            processor.handleSessionOpen(sessionId, OVERLAY_TAG.toUInt(), SYSTEM_APP_UUID, RECORD_SIZE.toUShort())
            database.close()

            var returnedAck: Boolean? = null
            var persistenceFailure: Throwable? = null
            try {
                returnedAck = processor.handleSendDataItems(
                    sessionId,
                    sleepRecord(1_725_084_960L, 420 * 60L, OverlayType.Sleep),
                    itemsLeft = 1u,
                )
            } catch (error: Throwable) {
                persistenceFailure = error
            }
            val trace = "$debug\nreturnedAck=$returnedAck\n" +
                "failure=${persistenceFailure?.let { "${it::class.simpleName}: ${it.message}" }}"

            assertEquals(null, returnedAck, trace)
            assertTrue(persistenceFailure != null, trace)
        }
    }

    private suspend fun withDatabase(block: suspend (Database, String) -> Unit) {
        val databasePath = NSTemporaryDirectory() + "health-overlay-${Random.nextLong()}.db"
        val database = Room.databaseBuilder<Database>(databasePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.Default)
            .build()
        val debug = "db=$databasePath exists=${NSFileManager.defaultManager.fileExistsAtPath(databasePath)}"
        try {
            block(database, debug)
        } finally {
            database.close()
            NSFileManager.defaultManager.removeItemAtPath(databasePath, null)
            NSFileManager.defaultManager.removeItemAtPath("$databasePath-wal", null)
            NSFileManager.defaultManager.removeItemAtPath("$databasePath-shm", null)
        }
    }
}
