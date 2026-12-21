package com.omnidroid.lib.saves

import com.omnidroid.lib.ra.RaSaveStateProgressCodec
import java.io.DataInputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ARMSX2 serializes into one fixed 68 MiB buffer: a little-endian length, a zip of that length, then
 * unused bytes. Its retro_unserialize reads only the length and the zip, so the unused bytes are
 * neither stored nor held in memory. A state in any other layout is kept exactly as it is.
 */
object Ps2State {
    private const val CAPACITY = 68 * 1024 * 1024
    private const val HEADER = 12

    // RetroAchievements progress and its footer (RaSaveStateProgressCodec) up to this size are kept after the zip.
    private const val MAX_PROGRESS = 1024 * 1024

    /** Where the zip ends, or -1 when [header] is not a length followed by a zip. */
    private fun zipEnd(
        header: ByteArray,
        size: Int,
    ): Int {
        if (size < HEADER ||
            header[8] != 'P'.code.toByte() ||
            header[9] != 'K'.code.toByte() ||
            header[10] != 3.toByte() ||
            header[11] != 4.toByte()
        ) {
            return -1
        }
        val length = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
        return if (length in 22L..CAPACITY - 8L) 8 + length.toInt() else -1
    }

    /** The RetroAchievements progress and footer that end [tail], or nothing. */
    private fun progress(tail: ByteArray) =
        tail.copyOfRange(RaSaveStateProgressCodec.unwrap(tail).coreState.size, tail.size)

    fun compact(state: ByteArray): ByteArray {
        val end = zipEnd(state, state.size)
        if (end < 0 || end >= state.size) return state
        val progress = progress(state.copyOfRange(maxOf(end, state.size - MAX_PROGRESS), state.size))
        if (end + progress.size == state.size) return state
        return state.copyOf(end + progress.size).also { progress.copyInto(it, end) }
    }

    fun read(input: InputStream): ByteArray {
        val stream = PushbackInputStream(input, HEADER)
        val header = ByteArray(HEADER)
        var size = 0
        while (size < HEADER) {
            val count = stream.read(header, size, HEADER - size)
            if (count < 0) break
            size += count
        }
        stream.unread(header, 0, size)
        val end = zipEnd(header, size)
        if (end < 0) return stream.readBytes()
        val state = ByteArray(end)
        DataInputStream(stream).readFully(state)
        // Read to the end, which checks the gzip trailer, keeping the last bytes for any progress there.
        val ring = ByteArray(MAX_PROGRESS)
        var rest = 0L
        while (true) {
            val at = (rest % MAX_PROGRESS).toInt()
            val count = stream.read(ring, at, MAX_PROGRESS - at)
            if (count < 0) break
            rest += count
        }
        val at = (rest % MAX_PROGRESS).toInt()
        val tail = if (rest < MAX_PROGRESS) ring.copyOf(at) else ring.copyOfRange(at, MAX_PROGRESS) + ring.copyOf(at)
        val progress = progress(tail)
        return if (progress.isEmpty()) state else state + progress
    }
}
