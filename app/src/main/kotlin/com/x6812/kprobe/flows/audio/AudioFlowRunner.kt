// app/src/main/kotlin/com/x6812/kprobe/flows/audio/AudioFlowRunner.kt
package com.x6812.kprobe.flows.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import com.x6812.kprobe.core.RustBridge
import com.x6812.kprobe.flows.FlowSignatureDto
import com.x6812.kprobe.flows.GuidedProbeOutcome
import com.x6812.kprobe.flows.HybridFlowExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class AudioFlowRunner(
    context: Context,
    private val executor: HybridFlowExecutor
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sampleRate = 48000

    suspend fun runAllAudioFlows(onProgress: (String) -> Unit): List<FlowSignatureDto> {
        val results = mutableListOf<FlowSignatureDto>()

        onProgress("Audio: Testing Speaker Playback + Acoustic Loopback (1000 Hz)...")
        results += runOutputLoopbackFlow(
            flowId = "audio_speaker_playback",
            useEarpiece = false,
            targetFreqHz = 1000.0
        )

        onProgress("Audio: Testing Earpiece Playback + Acoustic Loopback (850 Hz)...")
        results += runOutputLoopbackFlow(
            flowId = "audio_earpiece_playback",
            useEarpiece = true,
            targetFreqHz = 850.0
        )

        onProgress("Audio: Testing Primary Microphone RMS & Clock...")
        results += runMicCaptureFlow(
            flowId = "audio_primary_mic",
            audioSource = MediaRecorder.AudioSource.MIC
        )

        onProgress("Audio: Testing Secondary / Camcorder Microphone...")
        results += runMicCaptureFlow(
            flowId = "audio_secondary_mic",
            audioSource = MediaRecorder.AudioSource.CAMCORDER
        )

        return results
    }

    /**
     * Plays a pure sine wave through Speaker or Earpiece while listening via AudioRecord,
     * then verifies the target frequency SNR (dB) in Rust via Goertzel DFT.
     */
    @SuppressLint("MissingPermission")
    private suspend fun runOutputLoopbackFlow(
        flowId: String,
        useEarpiece: Boolean,
        targetFreqHz: Double
    ): FlowSignatureDto = executor.executeFlow(flowId, "Audio", "audioserver") {
        val prevMode = audioManager.mode
        val prevSpeaker = audioManager.isSpeakerphoneOn

        try {
            val targetDeviceType = if (useEarpiece) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.isSpeakerphoneOn = false
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            } else {
                audioManager.mode = AudioManager.MODE_NORMAL
                audioManager.isSpeakerphoneOn = true
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }

            val durationSec = 1.2
            val totalSamples = (sampleRate * durationSec).toInt()
            val tonePcm = generateSineWavePcm(totalSamples, sampleRate, targetFreqHz)

            val audioAttrs = AudioAttributes.Builder()
                .setUsage(
                    if (useEarpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION
                    else AudioAttributes.USAGE_MEDIA
                )
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(audioAttrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(tonePcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            // Explicitly bind to Earpiece or Speaker device node on API 29+
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == targetDeviceType }
                ?.let { track.preferredDevice = it }

            track.write(tonePcm, 0, tonePcm.size)

            val recMinBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recMinBuf.coerceAtLeast(totalSamples * 2)
            )

            val capturedPcm = ShortArray(totalSamples)

            coroutineScope {
                val recordJob = async(Dispatchers.IO) {
                    recorder.startRecording()
                    var offset = 0
                    while (offset < capturedPcm.size) {
                        val read = recorder.read(capturedPcm, offset, capturedPcm.size - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    recorder.stop()
                }

                track.play()
                recordJob.await()
                track.stop()
            }

            val underruns = track.underrunCount
            track.release()
            recorder.release()

            // Verify in Rust via Goertzel DFT that the mic physically heard targetFreqHz
            val snrDb = RustBridge.detectToneSnrDb(
                pcmSamples = capturedPcm,
                sampleRate = sampleRate.toDouble(),
                targetFreqHz = targetFreqHz
            )

            // SNR > -25 dB confirms strong narrowband tone presence at targetFreqHz
            val passed = snrDb > -25.0 && underruns == 0

            GuidedProbeOutcome(
                passed = passed,
                primaryMetric = snrDb,
                unit = "dB SNR",
                lowerIsBetter = false
            )
        } finally {
            audioManager.mode = prevMode
            audioManager.isSpeakerphoneOn = prevSpeaker
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runMicCaptureFlow(
        flowId: String,
        audioSource: Int
    ): FlowSignatureDto = executor.executeFlow(flowId, "Audio", "audioserver") {
        val sampleCount = sampleRate // 1.0 second
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val recorder = AudioRecord(
            audioSource,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf.coerceAtLeast(sampleCount * 2)
        )

        val buffer = ShortArray(sampleCount)
        recorder.startRecording()
        var readTotal = 0
        while (readTotal < sampleCount) {
            val r = recorder.read(buffer, readTotal, sampleCount - readTotal)
            if (r <= 0) break
            readTotal += r
        }
        recorder.stop()
        recorder.release()

        // Compute RMS to verify I2S/PDM clock is alive and samples aren't stuck at 0
        var sumSq = 0.0
        for (i in 0 until readTotal) {
            val norm = buffer[i] / 32768.0
            sumSq += norm * norm
        }
        val rms = if (readTotal > 0) sqrt(sumSq / readTotal) * 1000.0 else 0.0

        GuidedProbeOutcome(
            passed = readTotal > (sampleRate / 2) && rms > 0.05,
            primaryMetric = rms,
            unit = "mRMS",
            lowerIsBetter = false
        )
    }

    private fun generateSineWavePcm(numSamples: Int, sampleRate: Int, freqHz: Double): ShortArray {
        val out = ShortArray(numSamples)
        for (i in 0 until numSamples) {
            val angle = 2.0 * PI * i * freqHz / sampleRate
            out[i] = (sin(angle) * 24000).toInt().toShort()
        }
        return out
    }
}