// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.session.LiveArchive
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.voice.RecordedSpeech
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordedSpeechTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun latePlaybackFinalizationCannotRestoreDeletedAudioOrReplaceANewClip() = runBlocking {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val session = UUID.randomUUID().toString()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val archive = LiveArchive(temp.root, HistoryCipher { key }, scope, { Long.MAX_VALUE }) { true }
            val old = checkNotNull(RecordedSpeech.from(archive.recording(session)) { "old" })
            old.append(byteArrayOf(1, 2))
            assertTrue(archive.clear(session))
            old.finish()
            old.append(byteArrayOf(3, 4))
            val fresh = checkNotNull(RecordedSpeech.from(archive.recording(session)) { "new" })
            fresh.append(byteArrayOf(5, 6))
            fresh.finish()
            withTimeout(5000) { archive.version.first { it >= 2L } }
            val item = checkNotNull(archive.read(archive.index(session).records.single()))
            assertEquals("new", item.caption)
            assertArrayEquals(byteArrayOf(5, 6), item.bytes.copyOfRange(44, item.bytes.size))
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun capturesOnlyWrittenBytesAndFinishesOnce() {
        val events = mutableListOf<ByteArray>()
        val rec = RecordedSpeech(24000, 1, 16) { events += it }
        rec.append(byteArrayOf(0, 1, 2, 3, 4, 5), 1, 3)
        rec.append(byteArrayOf(4, 5))
        rec.finish()
        rec.append(byteArrayOf(6, 7))
        rec.finish()
        val data = events.single()
        val header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", data.decodeToString(0, 4))
        assertEquals(24000, header.getInt(24))
        assertEquals(48000, header.getInt(28))
        assertEquals(4, header.getInt(40))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), data.copyOfRange(44, data.size))
    }

    @Test fun splitLongPcmIntoBoundedPlayableClipsWithoutDroppingFrames() {
        val events = mutableListOf<ByteArray>()
        val rec = RecordedSpeech(48000, 2, 32) { events += it }
        val all = ByteArray(RecordedSpeech.PART_SIZE + 24) { it.toByte() }
        rec.append(all)
        rec.finish()
        assertEquals(2, events.size)
        assertEquals(24 + 44, events.last().size)
        val first = events.first()
        val header = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3, header.getShort(20).toInt())
        assertEquals(8, header.getShort(32).toInt())
        assertArrayEquals(all, first.copyOfRange(44, first.size) + events.last().copyOfRange(44, 68))
    }
}
