package com.headphonealarm.data

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmListCodecTest {
    private val codec = AlarmListCodec()
    private val legacy = """[{"id":1,"hour":8,"minute":32},{"id":2,"hour":7,"minute":30,"enabled":true}]"""

    @Test
    fun reusesSortedRowsOnlyForTheSameData() {
        val alarms = codec.decode(legacy)
        assertEquals(listOf(2L, 1L), alarms.map { it.id })
        assertSame(alarms, codec.decode(legacy))
        val edited = listOf(alarms.first().newRegularSchedule())
        assertEquals(edited, codec.decode(codec.encode(edited)))
        assertTrue(codec.decode(null).isEmpty())
        assertEquals(alarms, codec.decode(legacy))
    }

    @Test
    fun corruptRowsCannotSilentlyReuseOrOverwriteGoodState() {
        val original = codec.decode(legacy)
        assertThrows(SerializationException::class.java) { codec.decode("[{") }
        assertSame(original, codec.decode(legacy))
    }
}
