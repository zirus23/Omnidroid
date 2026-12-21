package com.omnidroid.lib.saves

import com.omnidroid.lib.ra.RaSaveStateProgressCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Ps2StateTest {
    private val capacity = 68 * 1024 * 1024
    private val zip =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use {
                    it.putNextEntry(ZipEntry("eeMemory.bin"))
                    it.write(ByteArray(4096) { i -> i.toByte() })
                }
            }.toByteArray()
    private val state = withLength(zip.size.toLong())
    private val progress = ByteArray(300) { it.toByte() }
    private val wrapped = RaSaveStateProgressCodec.wrap(state, progress)
    private val footer = RaSaveStateProgressCodec.wrap(byteArrayOf(), progress)

    @Test
    fun readsPaddedAndCompactStatesToTheExactBytes() {
        assertArrayEquals(state, read(gzip(state, padTo = capacity)))
        assertArrayEquals(state, read(gzip(state, padTo = state.size + 512 * 1024)))
        assertArrayEquals(state, read(gzip(state)))
    }

    @Test
    fun compactRemovesTheUnusedBufferAndLeavesAnExactStateAlone() {
        assertArrayEquals(state, Ps2State.compact(state.copyOf(state.size + 2 * 1024 * 1024)))
        assertArrayEquals(state, Ps2State.compact(state.copyOf(state.size + 512 * 1024)))
        assertSame(state, Ps2State.compact(state))
    }

    @Test
    fun keepsRetroAchievementsProgressAfterTheState() {
        assertSame(wrapped, Ps2State.compact(wrapped))
        assertArrayEquals(wrapped, read(gzip(wrapped)))
        val padded = RaSaveStateProgressCodec.wrap(state.copyOf(state.size + 2 * 1024 * 1024), progress)
        assertArrayEquals(wrapped, Ps2State.compact(padded))
        assertArrayEquals(wrapped, read(gzip(state, padTo = capacity, after = footer)))
        // The unused bytes and the progress end exactly where the kept tail wraps around.
        val wrapsExactly = gzip(state, padTo = state.size + 2 * 1024 * 1024 - footer.size, after = footer)
        assertArrayEquals(wrapped, read(wrapsExactly))
    }

    @Test
    fun keepsProgressThatFillsTheWholeTail() {
        val largest = RaSaveStateProgressCodec.wrap(byteArrayOf(), ByteArray(1024 * 1024 - 10) { 7 })
        assertArrayEquals(state + largest, Ps2State.compact(state.copyOf(state.size + 2 * 1024 * 1024) + largest))
        assertArrayEquals(state + largest, read(gzip(state, padTo = capacity, after = largest)))
    }

    @Test
    fun readsTheSameBytesWhenTheStreamReturnsFewBytesAtATime() {
        val encoded = gzip(state, padTo = state.size + 1536 * 1024, after = footer)
        val result =
            GZIPInputStream(encoded.inputStream()).use { input ->
                Ps2State.read(
                    object : FilterInputStream(input) {
                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ) = super.read(b, off, minOf(len, 7))
                    },
                )
            }
        assertArrayEquals(wrapped, result)
    }

    @Test
    fun keepsStatesInAnyOtherLayoutAsTheyAre() {
        val lengths = listOf(-1L, 0L, 21L, capacity - 7L, Long.MAX_VALUE).map(::withLength)
        val noZip = state.copyOf().apply { this[8] = 0 }
        for (other in lengths + listOf(noZip, byteArrayOf(1, 2, 3))) {
            assertSame(other, Ps2State.compact(other))
            assertArrayEquals(other, read(gzip(other)))
        }
    }

    @Test
    fun rejectsATruncatedStateAndADamagedGzipTrailer() {
        assertThrows(IOException::class.java) { read(gzip(state.copyOf(state.size - 1))) }
        val damaged = gzip(state, padTo = capacity)
        damaged[damaged.size - 8] = (damaged[damaged.size - 8].toInt() xor 1).toByte()
        assertThrows(IOException::class.java) { read(damaged) }
    }

    private fun withLength(length: Long) =
        ByteBuffer
            .allocate(8 + zip.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(length)
            .put(zip)
            .array()

    /** Gzipped as StatesManager stores it: [bytes], unused bytes up to [padTo], then [after]. */
    private fun gzip(
        bytes: ByteArray,
        padTo: Int = bytes.size,
        after: ByteArray = byteArrayOf(),
    ): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                GZIPOutputStream(out).use {
                    it.write(bytes)
                    val padding = ByteArray(65536) { 0x5a }
                    var remaining = padTo - bytes.size
                    while (remaining > 0) {
                        val count = minOf(padding.size, remaining)
                        it.write(padding, 0, count)
                        remaining -= count
                    }
                    it.write(after)
                }
            }.toByteArray()

    private fun read(gzip: ByteArray) = GZIPInputStream(gzip.inputStream()).use(Ps2State::read)
}
