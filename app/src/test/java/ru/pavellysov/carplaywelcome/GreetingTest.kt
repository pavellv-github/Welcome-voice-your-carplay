package ru.pavellysov.carplaywelcome

import java.io.File
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GreetingTest {
    @Test fun `selects agreed time boundaries`() {
        assertEquals(Sound.MORNING, greetingFor(LocalTime.of(6, 0)))
        assertEquals(Sound.MORNING, greetingFor(LocalTime.of(12, 0)))
        assertEquals(Sound.MORNING, greetingFor(LocalTime.of(12, 0, 59)))
        assertEquals(Sound.DAY, greetingFor(LocalTime.of(12, 1)))
        assertEquals(Sound.DAY, greetingFor(LocalTime.of(17, 0, 59)))
        assertEquals(Sound.EVENING, greetingFor(LocalTime.of(17, 1)))
        assertEquals(Sound.EVENING, greetingFor(LocalTime.of(23, 0, 59)))
        assertEquals(Sound.NIGHT, greetingFor(LocalTime.of(23, 1)))
        assertEquals(Sound.NIGHT, greetingFor(LocalTime.of(5, 59)))
    }

    @Test fun `automatic greeting is allowed on first start and after one hour`() {
        val lastPlayedAt = 1_000_000L
        assertTrue(canPlayAutomaticGreeting(0L, lastPlayedAt))
        assertFalse(canPlayAutomaticGreeting(lastPlayedAt, lastPlayedAt + 3_599_999L))
        assertTrue(canPlayAutomaticGreeting(lastPlayedAt, lastPlayedAt + 3_600_000L))
        assertFalse(canPlayAutomaticGreeting(lastPlayedAt, lastPlayedAt - 1L))
    }
    @Test fun `every declared sound is a unique packaged asset`() {
        val rawDirectory = File("src/main/res/raw")
        val packaged = requireNotNull(rawDirectory.listFiles()).filter { it.isFile && it.length() > 0 }
            .map { it.nameWithoutExtension }
        val declared = Sound.values().map { it.rawName }
        assertEquals(declared.size, declared.toSet().size)
        assertTrue(packaged.containsAll(declared), "Missing packaged audio: ${declared - packaged.toSet()}")
    }
}
