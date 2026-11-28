package com.example.engine.recorder

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.example.engine.model.AxisEngineConstants
import com.example.engine.model.LastMediaItem
import com.example.engine.model.VideoResolutionPreset
import com.example.engine.storage.MediaStoreRepository
import com.example.engine.storage.PendingVideoEntry
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class VideoRecorderEngine(
    private val mediaStoreRepository: MediaStoreRepository,
) {
    private var pendingEntry: PendingVideoEntry? = null
    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var mediaMuxer: MediaMuxer? = null
    private var inputSurface: Surface? = null

    private val isRecording = AtomicBoolean(false)
    private val muxerLock = Any()

    @Volatile private var muxerStarted = false
    @Volatile private var videoTrackIndex = -1
    @Volatile private var audioTrackIndex = -1
    @Volatile private var audioEnabled = false
    @Volatile private var videoFramesWritten = 0
    @Volatile private var recordStartElapsedNs = 0L

    private var videoDrainThread: Thread? = null
    private var audioThread: Thread? = null

    data class StartSession(
        val inputSurface: Surface,
        val width: Int,
        val height: Int,
        val startElapsedNs: Long,
        val audioActive: Boolean,
    )

    @SuppressLint("MissingPermission")
    fun start(
        preset: VideoResolutionPreset,
        fps: Int,
        withAudio: Boolean,
    ): Result<StartSession> {
        if (isRecording.get()) {
            return Result.failure(IllegalStateException("Recording already active"))
        }

        val width = preset.shortWidth
        val height = preset.longHeight
        val entryResult = mediaStoreRepository.createPendingVideoEntry()
        val entry = entryResult.getOrElse { return Result.failure(it) }
        pendingEntry = entry

        return try {
            val vEncoder = MediaCodec.createEncoderByType(AxisEngineConstants.VIDEO_MIME_AVC)
            val highProfileFormat = createVideoFormat(width, height, preset.bitrate, fps, useHighProfile = true)
            try {
                vEncoder.configure(highProfileFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                Log.w(TAG, "High profile AVC rejected, falling back to default profile: ${e.message}")
                val fallbackFormat = createVideoFormat(width, height, preset.bitrate, fps, useHighProfile = false)
                vEncoder.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            val surface = vEncoder.createInputSurface()
            vEncoder.start()
            videoEncoder = vEncoder
            inputSurface = surface

            var audioReady = false
            if (withAudio) {
                audioReady = setupAudioRecorderAndCodec()
            }
            audioEnabled = audioReady

            mediaMuxer = MediaMuxer(entry.pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxerStarted = false
            videoTrackIndex = -1
            audioTrackIndex = -1
            videoFramesWritten = 0
            recordStartElapsedNs = SystemClock.elapsedRealtimeNanos()
            isRecording.set(true)

            videoDrainThread = Thread(::drainVideoLoop, "AxisVideoDrain").apply { start() }
            if (audioReady) {
                audioThread = Thread(::recordAndDrainAudioLoop, "AxisAudioEncode").apply { start() }
            }

            Result.success(
                StartSession(
                    inputSurface = surface,
                    width = width,
                    height = height,
                    startElapsedNs = recordStartElapsedNs,
                    audioActive = audioReady,
                ),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting VideoRecorderEngine", e)
            cleanupAfterFailure()
            Result.failure(e)
        }
    }

    fun stop(): Result<LastMediaItem> {
        if (!isRecording.getAndSet(false)) {
            return Result.failure(IllegalStateException("No active recording"))
        }

        return try {
            runCatching { videoEncoder?.signalEndOfInputStream() }
            videoDrainThread?.join(3000)
            audioThread?.join(2000)

            releaseCodecsAndAudio()

            val muxer = mediaMuxer
            mediaMuxer = null
            if (muxer != null) {
                if (muxerStarted) {
                    runCatching { muxer.stop() }
                }
                runCatching { muxer.release() }
            }

            val entry = pendingEntry
            pendingEntry = null
            if (entry == null) {
                return Result.failure(IllegalStateException("Missing pending video entry"))
            }
            if (videoFramesWritten <= 0 || !muxerStarted) {
                mediaStoreRepository.abortVideoEntry(entry)
                return Result.failure(IllegalStateException("No encoded video frames written"))
            }

            mediaStoreRepository.finalizeVideoEntry(entry)
        } catch (e: Exception) {
            Log.e(TAG, "Failed stopping VideoRecorderEngine", e)
            cleanupAfterFailure()
            Result.failure(e)
        }
    }

    private fun createVideoFormat(
        width: Int,
        height: Int,
        bitrate: Int,
        fps: Int,
        useHighProfile: Boolean,
    ): MediaFormat {
        return MediaFormat.createVideoFormat(AxisEngineConstants.VIDEO_MIME_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (useHighProfile) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                val level = if (width >= 2160 || height >= 3840) {
                    MediaCodecInfo.CodecProfileLevel.AVCLevel51
                } else {
                    MediaCodecInfo.CodecProfileLevel.AVCLevel41
                }
                setInteger(MediaFormat.KEY_LEVEL, level)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioRecorderAndCodec(): Boolean {
        return try {
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val minBuf = AudioRecord.getMinBufferSize(
                AxisEngineConstants.AUDIO_SAMPLE_RATE,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) return false

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER,
                AxisEngineConstants.AUDIO_SAMPLE_RATE,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2,
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return false
            }

            val audioFormat = MediaFormat.createAudioFormat(
                AxisEngineConstants.AUDIO_MIME_AAC,
                AxisEngineConstants.AUDIO_SAMPLE_RATE,
                1,
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AxisEngineConstants.AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minBuf * 2)
            }

            val aEncoder = MediaCodec.createEncoderByType(AxisEngineConstants.AUDIO_MIME_AAC)
            aEncoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aEncoder.start()
            recorder.startRecording()

            audioRecord = recorder
            audioEncoder = aEncoder
            true
        } catch (e: Exception) {
            Log.w(TAG, "Audio capture unavailable, proceeding video-only: ${e.message}")
            false
        }
    }

    private fun drainVideoLoop() {
        val encoder = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        var eosReached = false

        while (!eosReached) {
            val index = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
            } catch (e: Exception) {
                Log.e(TAG, "Video dequeue error", e)
                break
            }

            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!isRecording.get()) {
                        // Continue waiting briefly until EOS buffer arrives
                    }
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        val muxer = mediaMuxer ?: return
                        if (videoTrackIndex < 0) {
                            videoTrackIndex = muxer.addTrack(encoder.outputFormat)
                            tryStartMuxerLocked()
                        }
                    }
                }
                index >= 0 -> {
                    val encodedData = encoder.getOutputBuffer(index)
                    if (encodedData != null && bufferInfo.size > 0 &&
                        (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        synchronized(muxerLock) {
                            if (muxerStarted && videoTrackIndex >= 0) {
                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                mediaMuxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                                videoFramesWritten++
                            }
                        }
                    }
                    eosReached = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    private fun recordAndDrainAudioLoop() {
        val recorder = audioRecord ?: return
        val encoder = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        val pcmChunk = ByteArray(2048)
        var eosSent = false
        var eosReceived = false

        while (!eosReceived) {
            if (!eosSent) {
                val inIdx = try {
                    encoder.dequeueInputBuffer(5_000L)
                } catch (_: Exception) {
                    -1
                }
                if (inIdx >= 0) {
                    val inputBuf: ByteBuffer? = encoder.getInputBuffer(inIdx)
                    if (!isRecording.get()) {
                        val ptsUs = (SystemClock.elapsedRealtimeNanos() - recordStartElapsedNs) / 1000L
                        encoder.queueInputBuffer(inIdx, 0, 0, ptsUs.coerceAtLeast(0L), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosSent = true
                    } else if (inputBuf != null) {
                        val readBytes = recorder.read(pcmChunk, 0, minOf(pcmChunk.size, inputBuf.capacity()))
                        if (readBytes > 0) {
                            inputBuf.clear()
                            inputBuf.put(pcmChunk, 0, readBytes)
                            val ptsUs = (SystemClock.elapsedRealtimeNanos() - recordStartElapsedNs) / 1000L
                            encoder.queueInputBuffer(inIdx, 0, readBytes, ptsUs.coerceAtLeast(0L), 0)
                        } else {
                            encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                        }
                    }
                }
            }

            val outIdx = try {
                encoder.dequeueOutputBuffer(bufferInfo, 5_000L)
            } catch (_: Exception) {
                break
            }
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        val muxer = mediaMuxer ?: return
                        if (audioTrackIndex < 0) {
                            audioTrackIndex = muxer.addTrack(encoder.outputFormat)
                            tryStartMuxerLocked()
                        }
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0 &&
                        (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        synchronized(muxerLock) {
                            if (muxerStarted && audioTrackIndex >= 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                mediaMuxer?.writeSampleData(audioTrackIndex, outBuf, bufferInfo)
                            }
                        }
                    }
                    eosReceived = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(outIdx, false)
                }
            }
        }
    }

    private fun tryStartMuxerLocked() {
        val muxer = mediaMuxer ?: return
        if (muxerStarted) return
        val ready = if (audioEnabled) {
            videoTrackIndex >= 0 && audioTrackIndex >= 0
        } else {
            videoTrackIndex >= 0
        }
        if (ready) {
            muxer.start()
            muxerStarted = true
        }
    }

    private fun releaseCodecsAndAudio() {
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null

        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        audioEncoder = null

        runCatching { videoEncoder?.stop() }
        runCatching { videoEncoder?.release() }
        videoEncoder = null

        runCatching { inputSurface?.release() }
        inputSurface = null
    }

    private fun cleanupAfterFailure() {
        isRecording.set(false)
        releaseCodecsAndAudio()
        runCatching { mediaMuxer?.release() }
        mediaMuxer = null
        pendingEntry?.let { mediaStoreRepository.abortVideoEntry(it) }
        pendingEntry = null
    }

    private companion object {
        const val TAG = "AxisVideoRecorder"
    }
}
