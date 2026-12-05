// app/src/main/kotlin/com/x6812/kprobe/core/RustBridge.kt
package com.x6812.kprobe.core

object RustBridge {
    init {
        System.loadLibrary("kprobe_jni")
    }

    external fun diffSnapshotsJson(stockJson: String, customJson: String): String
    external fun compressZstd(rawBytes: ByteArray): ByteArray
    external fun decompressZstd(compressedBytes: ByteArray): ByteArray
    external fun detectToneSnrDb(pcmSamples: ShortArray, sampleRate: Double, targetFreqHz: Double): Double
    external fun verifyFrameNonBlank(lumaPlane: ByteArray): Boolean
}