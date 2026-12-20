// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.Portrait
import io.sunaro.app.core.brain.Portraits
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import java.nio.file.Files
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class PortraitsTest {
    @Test fun inputDimensionsAreBoundedBeforeDecode() {
        assertEquals(1, Portraits.sample(320, 240))
        assertEquals(4, Portraits.sample(4096, 3024))
        assertEquals(64, Portraits.sample(1, 65536))
        assertThrows(IllegalArgumentException::class.java) { Portraits.sample(-1, 0) }
    }

    @Test fun encryptedPortraitsRemainSeparateAndCanBeRemovedIndividually() {
        val dir = Files.createTempDirectory("portraits").toFile()
        try {
            val secret = KeyGenerator.getInstance("AES").generateKey()
            val store = JsonStore(dir, HistoryCipher { secret })
            val codec = Portrait.serializer()
            val keys = HomePersona.entries.map(Portraits::key)
            for (name in keys) {
                assertTrue(store.write(name, codec, Portrait("content-$name")))
                assertFalse(store.fileFor(name).readText().contains("content-$name"))
            }
            assertTrue(store.delete(keys.last()))
            val latest = JsonStore(dir, HistoryCipher { secret })
            assertNull(latest.read(keys.last(), codec))
            for (name in keys.dropLast(1)) assertEquals("content-$name", latest.read(name, codec)?.jpeg)
        } finally {
            dir.deleteRecursively()
        }
    }
}
