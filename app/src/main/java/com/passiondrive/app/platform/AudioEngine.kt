package com.passiondrive.app.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat
import com.passiondrive.app.core.contract.AudioIO
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Full-duplex native Android audio engine implementing [AudioIO].
 *
 * - Input: 16 kHz mono PCM16 via [AudioRecord] (`VOICE_COMMUNICATION`) with hardware
 *   [AcousticEchoCanceler] and [NoiseSuppressor] enabled when supported by the device.
 *   Computes smoothed normalized RMS microphone amplitude (`0f..1f`) for UI waveforms.
 * - Output: 24 kHz mono PCM16 via low-latency streaming [AudioTrack], fed asynchronously
 *   through a bounded coroutine [Channel] with instant [flushPlayback] support for barge-in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AudioEngine(context: Context) : AudioIO {

    private val appContext: Context = context.applicationContext
    private val inputLock = Any()
    private val playbackLock = Any()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playbackDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _inputAudioFlow = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val inputAudioFlow: SharedFlow<ByteArray> = _inputAudioFlow.asSharedFlow()

    private val _micLevelFlow = MutableStateFlow(0f)
    override val micLevelFlow: StateFlow<Float> = _micLevelFlow.asStateFlow()

    private val isRecording = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)
    private val playbackGeneration = AtomicLong(0L)

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var recordJob: Job? = null

    private data class PlaybackChunk(val generation: Long, val bytes: ByteArray)

    private var audioTrack: AudioTrack? = null
    private var playbackChannel: Channel<PlaybackChunk>? = null
    private var playbackJob: Job? = null

    @SuppressLint("MissingPermission")
    override fun startInput() {
        synchronized(inputLock) {
            if (isRecording.get()) {
                return
            }

            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "Cannot start microphone input: RECORD_AUDIO permission not granted")
                return
            }

            val minBuf = AudioRecord.getMinBufferSize(
                INPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                Log.e(TAG, "Invalid AudioRecord minBufferSize: $minBuf")
                return
            }

            val bufferSize = maxOf(minBuf * 2, INPUT_CHUNK_BYTES * 4)
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    INPUT_SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to construct AudioRecord", t)
                return
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize (state=${recorder.state})")
                runCatching { recorder.release() }
                return
            }

            attachAudioEffectsLocked(recorder.audioSessionId)

            try {
                recorder.startRecording()
            } catch (t: Throwable) {
                Log.e(TAG, "AudioRecord.startRecording() failed", t)
                releaseAudioEffectsLocked()
                runCatching { recorder.release() }
                return
            }

            audioRecord = recorder
            isRecording.set(true)

            recordJob = scope.launch {
                runInputReadLoop(recorder)
            }
            Log.i(TAG, "Audio input started (16kHz PCM16 mono, chunk=${INPUT_CHUNK_BYTES}B)")
        }
    }

    private fun attachAudioEffectsLocked(audioSessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching {
                AcousticEchoCanceler.create(audioSessionId)?.apply {
                    enabled = true
                }
            }.onFailure {
                Log.w(TAG, "Failed to attach AcousticEchoCanceler", it)
            }.getOrNull()
        }

        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = true
                }
            }.onFailure {
                Log.w(TAG, "Failed to attach NoiseSuppressor", it)
            }.getOrNull()
        }
    }

    private fun releaseAudioEffectsLocked() {
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
    }

    private fun CoroutineScope.runInputReadLoop(recorder: AudioRecord) {
        val readBuffer = ByteArray(INPUT_CHUNK_BYTES)
        var smoothedLevel = 0f

        while (isActive && isRecording.get()) {
            val bytesRead = try {
                recorder.read(readBuffer, 0, readBuffer.size)
            } catch (t: Throwable) {
                if (isRecording.get()) {
                    Log.w(TAG, "AudioRecord read interrupted", t)
                }
                break
            }

            if (bytesRead > 0) {
                if (isMuted.get()) {
                    if (smoothedLevel != 0f) {
                        smoothedLevel = 0f
                        _micLevelFlow.value = 0f
                    }
                } else {
                    val rms = computeNormalizedRms(readBuffer, bytesRead)
                    smoothedLevel = (smoothedLevel * LEVEL_DECAY_ALPHA) + (rms * (1f - LEVEL_DECAY_ALPHA))
                    _micLevelFlow.value = smoothedLevel.coerceIn(0f, 1f)
                    _inputAudioFlow.tryEmit(readBuffer.copyOf(bytesRead))
                }
            } else if (bytesRead == AudioRecord.ERROR_INVALID_OPERATION ||
                bytesRead == AudioRecord.ERROR_BAD_VALUE ||
                bytesRead == AudioRecord.ERROR_DEAD_OBJECT
            ) {
                Log.e(TAG, "Fatal AudioRecord read error code: $bytesRead")
                break
            }
        }

        _micLevelFlow.value = 0f
    }

    private fun computeNormalizedRms(pcmBytes: ByteArray, length: Int): Float {
        val usableBytes = length - (length % 2)
        if (usableBytes <= 0) return 0f

        var sumSquares = 0.0
        var i = 0
        while (i < usableBytes) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt() shl 8
            val sample = (lo or hi).toShort().toDouble()
            sumSquares += sample * sample
            i += 2
        }

        val sampleCount = usableBytes / 2
        val rms = sqrt(sumSquares / sampleCount) / Short.MAX_VALUE.toDouble()
        return (rms * RMS_VISUAL_GAIN).toFloat().coerceIn(0f, 1f)
    }

    override fun stopInput() {
        synchronized(inputLock) {
            val wasRecording = isRecording.getAndSet(false)
            recordJob?.cancel()
            recordJob = null

            val recorder = audioRecord
            audioRecord = null
            if (recorder != null) {
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                }
                runCatching { recorder.release() }
            }

            releaseAudioEffectsLocked()
            _micLevelFlow.value = 0f

            if (wasRecording) {
                Log.i(TAG, "Audio input stopped")
            }
        }
    }

    override fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        if (muted) {
            _micLevelFlow.value = 0f
        }
    }

    override fun playPcm24k(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return

        val channel = ensurePlaybackPipelineReady() ?: return
        val gen = playbackGeneration.get()
        channel.trySend(PlaybackChunk(gen, pcmBytes.copyOf()))
    }

    override fun flushPlayback() {
        playbackGeneration.incrementAndGet()

        synchronized(playbackLock) {
            val channel = playbackChannel
            if (channel != null) {
                while (channel.tryReceive().isSuccess) {
                    // Drain stale queued audio chunks immediately for barge-in.
                }
            }

            val track = audioTrack
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    track.flush()
                    track.play()
                }.onFailure {
                    Log.w(TAG, "Failed to flush AudioTrack cleanly", it)
                }
            }
        }
    }

    override fun stopPlayback() {
        playbackGeneration.incrementAndGet()

        synchronized(playbackLock) {
            playbackJob?.cancel()
            playbackJob = null

            playbackChannel?.close()
            playbackChannel = null

            val track = audioTrack
            audioTrack = null
            if (track != null) {
                runCatching {
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            track.pause()
                        }
                        track.flush()
                        if (track.playState != AudioTrack.PLAYSTATE_STOPPED) {
                            track.stop()
                        }
                    }
                }
                runCatching { track.release() }
                Log.i(TAG, "Audio playback stopped")
            }
        }
    }

    /**
     * Releases both input and output audio hardware resources.
     */
    fun release() {
        stopInput()
        stopPlayback()
    }

    private fun ensurePlaybackPipelineReady(): Channel<PlaybackChunk>? {
        synchronized(playbackLock) {
            val existingChannel = playbackChannel
            val existingTrack = audioTrack
            val existingJob = playbackJob
            if (existingChannel != null &&
                existingTrack != null &&
                existingTrack.state == AudioTrack.STATE_INITIALIZED &&
                existingJob?.isActive == true
            ) {
                return existingChannel
            }

            // Clean up any half-initialized state before rebuilding.
            playbackJob?.cancel()
            playbackChannel?.close()
            runCatching { audioTrack?.release() }
            audioTrack = null

            val minBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                Log.e(TAG, "Invalid AudioTrack minBufferSize: $minBuf")
                return null
            }

            val bufferSize = maxOf(minBuf * 2, OUTPUT_MIN_BUFFER_BYTES)
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val format = AudioFormat.Builder()
                .setSampleRate(OUTPUT_SAMPLE_RATE_HZ)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to build AudioTrack", t)
                return null
            }

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                Log.e(TAG, "AudioTrack failed to initialize (state=${track.state})")
                runCatching { track.release() }
                return null
            }

            try {
                track.play()
            } catch (t: Throwable) {
                Log.e(TAG, "AudioTrack.play() failed", t)
                runCatching { track.release() }
                return null
            }

            val channel = Channel<PlaybackChunk>(
                capacity = PLAYBACK_QUEUE_CAPACITY,
                onBufferOverflow = BufferOverflow.DROP_OLDEST
            )

            audioTrack = track
            playbackChannel = channel
            playbackJob = scope.launch(playbackDispatcher) {
                for (chunk in channel) {
                    if (!isActive) break
                    if (chunk.generation != playbackGeneration.get()) continue
                    writeChunkToTrack(track, chunk)
                }
            }

            Log.i(TAG, "Audio playback initialized (24kHz PCM16 mono, buffer=${bufferSize}B)")
            return channel
        }
    }

    private fun writeChunkToTrack(track: AudioTrack, chunk: PlaybackChunk) {
        var offset = 0
        val data = chunk.bytes
        while (offset < data.size && chunk.generation == playbackGeneration.get()) {
            val written = try {
                track.write(data, offset, data.size - offset, AudioTrack.WRITE_BLOCKING)
            } catch (t: Throwable) {
                Log.w(TAG, "AudioTrack write interrupted", t)
                return
            }
            if (written <= 0) {
                Log.w(TAG, "AudioTrack.write returned $written")
                return
            }
            offset += written
        }
    }

    companion object {
        private const val TAG = "AudioEngine"
        private const val INPUT_SAMPLE_RATE_HZ = 16_000
        private const val OUTPUT_SAMPLE_RATE_HZ = 24_000
        private const val INPUT_CHUNK_BYTES = 1280 // 40ms @ 16kHz mono PCM16
        private const val OUTPUT_MIN_BUFFER_BYTES = 4800 // 100ms @ 24kHz mono PCM16
        private const val PLAYBACK_QUEUE_CAPACITY = 256
        private const val LEVEL_DECAY_ALPHA = 0.45f
        private const val RMS_VISUAL_GAIN = 3.5
    }
}
