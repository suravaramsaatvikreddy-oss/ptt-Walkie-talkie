package com.example.pttwalkie

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Audio format shared by both ends: 16 kHz, mono, PCM 16-bit. */
object AudioConfig {
    const val SAMPLE_RATE = 16_000
    const val CHUNK_MS = 40
    /** 16 kHz * 2 bytes * 0.040 s = 1280 bytes per chunk. */
    const val CHUNK_BYTES = SAMPLE_RATE * 2 * CHUNK_MS / 1000
}

/** Captures the microphone and hands raw PCM chunks to [onChunk] on a background thread. */
class MicStreamer(private val onChunk: (ByteArray) -> Unit) {

    @Volatile private var running = false
    private var thread: Thread? = null

    /** Caller must already hold RECORD_AUDIO. Returns false if the mic could not be opened. */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(): Boolean {
        if (running) return true
        val minBuf = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, // enables AEC/NS on most devices
                AudioConfig.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, AudioConfig.CHUNK_BYTES * 4)
            )
        } catch (e: Exception) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }

        running = true
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ByteArray(AudioConfig.CHUNK_BYTES)
            try {
                record.startRecording()
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0 && running) onChunk(buf.copyOf(n))
                    else if (n < 0) break
                }
            } catch (_: Exception) {
            } finally {
                try { record.stop() } catch (_: Exception) {}
                record.release()
            }
        }, "ptt-mic").also { it.start() }
        return true
    }

    /** Stops capture and waits for the capture thread so no chunk is sent after this returns. */
    @Synchronized
    fun stop() {
        running = false
        thread?.let {
            try { it.join(500) } catch (_: InterruptedException) {}
        }
        thread = null
    }
}

/**
 * Plays incoming PCM chunks. A small jitter buffer (PREBUFFER_CHUNKS) is filled
 * before playback begins so Bluetooth/Wi-Fi Direct timing jitter doesn't cause crackling.
 */
class AudioPlayer {

    private companion object {
        const val PREBUFFER_CHUNKS = 3          // ~120 ms
        const val MAX_QUEUE_CHUNKS = 75         // ~3 s; drop oldest beyond this
        const val IDLE_TIMEOUT_MS = 400L
        val END_MARKER = ByteArray(0)
    }

    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = false
    private var thread: Thread? = null

    @Synchronized
    fun start() {
        if (running) return
        running = true
        queue.clear()
        thread = Thread(::loop, "ptt-player").also { it.start() }
    }

    fun enqueue(pcm: ByteArray) {
        if (!running || pcm.isEmpty()) return
        while (queue.size >= MAX_QUEUE_CHUNKS) queue.poll()
        queue.offer(pcm)
    }

    /** Tells the player the remote side released the button: play whatever is buffered. */
    fun endOfTransmission() {
        if (running) queue.offer(END_MARKER)
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.let {
            try { it.join(1000) } catch (_: InterruptedException) {}
        }
        thread = null
        queue.clear()
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

        val minBuf = AudioTrack.getMinBufferSize(
            AudioConfig.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, AudioConfig.CHUNK_BYTES * 6)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA) // loudspeaker, like a real walkie-talkie
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(AudioConfig.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(bufferSize)
            .build()

        val pending = ArrayList<ByteArray>()
        var playing = false
        var lastDataAt = 0L

        fun startPlayback() {
            if (pending.isEmpty()) return
            track.play()
            playing = true
            pending.forEach { track.write(it, 0, it.size) }
            pending.clear()
        }

        try {
            while (running) {
                val item = queue.poll(50, TimeUnit.MILLISECONDS)
                val now = System.currentTimeMillis()
                when {
                    item == null -> {
                        // Silence for a while: reset so the next burst gets a fresh prebuffer.
                        if (playing && now - lastDataAt > IDLE_TIMEOUT_MS) {
                            track.pause()
                            track.flush()
                            playing = false
                        }
                    }
                    item === END_MARKER -> {
                        if (!playing) startPlayback() // short utterance: play what we have
                    }
                    else -> {
                        lastDataAt = now
                        if (playing) {
                            track.write(item, 0, item.size)
                        } else {
                            pending.add(item)
                            if (pending.size >= PREBUFFER_CHUNKS) startPlayback()
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
    }
}
