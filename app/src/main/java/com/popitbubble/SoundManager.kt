package com.popitbubble

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*
import kotlin.random.Random

class SoundManager(context: Context) {

    // Application context: the background load must not keep the Activity alive.
    private val appContext = context.applicationContext

    private val soundPool: SoundPool
    // Only sounds that finished loading, so a slow or failed one is never picked.
    // Written from SoundPool's load-complete callback, read from playPop() on
    // the UI thread — must be thread-safe.
    private val loadedSounds = CopyOnWriteArrayList<Int>()
    private val currentIndex = AtomicInteger(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Guards soundPool against load() on the IO thread racing release() on the UI thread.
    private val poolLock = Any()
    private var released = false

    init {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        soundPool = SoundPool.Builder()
            .setMaxStreams(8)
            .setAudioAttributes(attrs)
            .build()

        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) loadedSounds.add(sampleId)
        }

        // Generate or load 4 pop sound variations asynchronously
        scope.launch {
            for (i in 0 until 4) {
                try {
                    loadOrGenerateSound(i)
                } catch (_: IOException) {
                    // Full or cleared cache: go without this variation rather than crash.
                }
            }
        }
    }

    private fun loadOrGenerateSound(variation: Int) {
        // Bump SYNTH_VERSION whenever the synthesis below changes so cached files are regenerated.
        val file = File(appContext.cacheDir, "pop_v${SYNTH_VERSION}_$variation.wav")

        if (!file.exists()) {
            val sampleRate = 22050
            val durationSec = 0.13
            val numSamples = (sampleRate * durationSec).toInt()
            val pcm = ShortArray(numSamples)

            // Each variation has slightly different pitch and character
            val decayRate = 20.0 + variation * 3.0
            // Low enough to thump, high enough for a phone speaker to reproduce.
            val toneFreq = 140.0 + variation * 20.0
            val noiseMix = 0.65 - variation * 0.05
            val toneMix = 0.4 + variation * 0.05

            for (i in 0 until numSamples) {
                val t = i.toDouble() / sampleRate
                val envelope = exp(-t * decayRate)

                // White noise component
                val noise = (Random.nextDouble() * 2.0 - 1.0) * noiseMix * envelope

                // Tonal thump component
                val tone = sin(2.0 * PI * toneFreq * t) * toneMix * envelope

                // Initial click transient
                val click = if (i < 5) (1.0 - i / 5.0) * 0.3 else 0.0

                val sample = ((noise + tone + click) * 32767.0).toInt().coerceIn(-32767, 32767)
                pcm[i] = sample.toShort()
            }

            // Write to a temp file and rename, so a process killed mid-write
            // can't leave a truncated WAV that looks valid on the next launch.
            // The name is unique because a recreated activity's SoundManager can
            // be writing the same variation.
            val tmp = File.createTempFile(file.name, ".tmp", appContext.cacheDir)
            try {
                tmp.writeBytes(buildWavFile(pcm, sampleRate))
                if (!tmp.renameTo(file)) return
            } finally {
                tmp.delete()  // no-op once renamed
            }
        }

        synchronized(poolLock) {
            if (!released) soundPool.load(file.absolutePath, 1)
        }
    }

    private fun buildWavFile(pcm: ShortArray, sampleRate: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val numChannels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * numChannels * bitsPerSample / 8
        val blockAlign = (numChannels * bitsPerSample / 8).toShort()
        val dataSize = pcm.size * 2

        fun writeLE4(v: Int) = dos.write(byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
        ))
        fun writeLE2(v: Short) = dos.write(byteArrayOf(
            (v.toInt() and 0xFF).toByte(), ((v.toInt() shr 8) and 0xFF).toByte()
        ))

        dos.write("RIFF".toByteArray())
        writeLE4(36 + dataSize)
        dos.write("WAVE".toByteArray())
        dos.write("fmt ".toByteArray())
        writeLE4(16)
        writeLE2(1) // PCM
        writeLE2(numChannels.toShort())
        writeLE4(sampleRate)
        writeLE4(byteRate)
        writeLE2(blockAlign)
        writeLE2(bitsPerSample.toShort())
        dos.write("data".toByteArray())
        writeLE4(dataSize)
        for (s in pcm) {
            dos.write(s.toInt() and 0xFF)
            dos.write((s.toInt() shr 8) and 0xFF)
        }

        return baos.toByteArray()
    }

    fun playPop() {
        if (loadedSounds.isEmpty()) return
        val id = loadedSounds[currentIndex.getAndIncrement() % loadedSounds.size]
        val pitch = 0.92f + Random.nextFloat() * 0.16f
        val vol = 0.8f + Random.nextFloat() * 0.2f
        synchronized(poolLock) {
            if (!released) soundPool.play(id, vol, vol, 1, 0, pitch)
        }
    }

    fun release() {
        scope.cancel()
        synchronized(poolLock) {
            released = true
            soundPool.release()
        }
    }

    private companion object {
        const val SYNTH_VERSION = 2
    }
}
