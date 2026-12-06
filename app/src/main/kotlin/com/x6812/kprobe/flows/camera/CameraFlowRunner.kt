// app/src/main/kotlin/com/x6812/kprobe/flows/camera/CameraFlowRunner.kt
package com.x6812.kprobe.flows.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import com.x6812.kprobe.core.RustBridge
import com.x6812.kprobe.flows.FlowSignatureDto
import com.x6812.kprobe.flows.GuidedProbeOutcome
import com.x6812.kprobe.flows.HybridFlowExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class CameraFlowRunner(
    private val context: Context,
    private val executor: HybridFlowExecutor
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    suspend fun runAllCameraFlows(onProgress: (String) -> Unit): List<FlowSignatureDto> {
        val results = mutableListOf<FlowSignatureDto>()

        onProgress("Camera: Enumerating sensors...")
        results += runSensorEnumerationFlow()

        val backCamId = findCameraId(CameraCharacteristics.LENS_FACING_BACK)
        val frontCamId = findCameraId(CameraCharacteristics.LENS_FACING_FRONT)

        if (backCamId != null) {
            onProgress("Camera (Back): Testing Preview FPS & ISP Luma...")
            results += runPreviewAndLumaFlow("camera_back_preview", backCamId)

            onProgress("Camera (Back): Testing Autofocus Lock...")
            results += runAutofocusFlow("camera_back_autofocus", backCamId)

            onProgress("Camera (Back): Testing Still Photo Capture...")
            results += runPhotoCaptureFlow("camera_back_photo_capture", backCamId)

            onProgress("Camera (Back): Testing Video + Audio Recording...")
            results += runVideoRecordingFlow("camera_back_video_record", backCamId)

            onProgress("Camera (Back): Testing Flash / Torch...")
            results += runTorchFlow("camera_torch", backCamId)
        }

        if (frontCamId != null) {
            onProgress("Camera (Front): Testing Preview FPS & ISP Luma...")
            results += runPreviewAndLumaFlow("camera_front_preview", frontCamId)
        }

        return results
    }

    // 1. Sensor Enumeration
    private suspend fun runSensorEnumerationFlow(): FlowSignatureDto =
        executor.executeFlow("camera_enumeration", "Camera", "cameraserver") {
            val ids = cameraManager.cameraIdList
            GuidedProbeOutcome(
                passed = ids.isNotEmpty(),
                primaryMetric = ids.size.toDouble(),
                unit = "sensors",
                lowerIsBetter = false
            )
        }

    // 2. Preview FPS + Non-Blank Frame Verification in Rust
    @SuppressLint("MissingPermission")
    private suspend fun runPreviewAndLumaFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = HandlerThread("CamPreview-$cameraId").apply { setUncaughtExceptionHandler { _, _ -> }; start() }
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 4)

            val frameCount = AtomicInteger(0)
            var nonBlankVerified = false

            reader.setOnImageAvailableListener({ ir ->
                ir.acquireLatestImage()?.use { img ->
                    val count = frameCount.incrementAndGet()
                    if (count == 15) { // Check frame #15 after AE settles
                        val yBuffer = img.planes[0].buffer
                        val lumaBytes = ByteArray(yBuffer.remaining())
                        yBuffer.get(lumaBytes)
                        nonBlankVerified = RustBridge.verifyFrameNonBlank(lumaBytes)
                    }
                }
            }, handler)

            val camDevice = openCameraDevice(cameraId, handler)
            if (camDevice == null) {
                reader.close()
                thread.quitSafely()
                return@executeFlow GuidedProbeOutcome(false, 0.0, "fps", false)
            }

            val session = openCaptureSession(camDevice, listOf(reader.surface), handler)
            val startMs = System.currentTimeMillis()
            if (session != null) {
                val req = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(reader.surface)
                }.build()
                session.setRepeatingRequest(req, null, handler)
                delay(2500) // Measure sustained preview over 2.5 seconds
                session.stopRepeating()
                session.close()
            }
            val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.1)
            val fps = frameCount.get() / elapsedSec

            camDevice.close()
            reader.close()
            thread.quitSafely()

            GuidedProbeOutcome(
                passed = frameCount.get() > 15 && nonBlankVerified,
                primaryMetric = fps,
                unit = "fps",
                lowerIsBetter = false
            )
        }

    // 3. Autofocus Convergence Timing
    @SuppressLint("MissingPermission")
    private suspend fun runAutofocusFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = HandlerThread("CamAF-$cameraId").apply { setUncaughtExceptionHandler { _, _ -> }; start() }
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3)
            reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, handler)

            val camDevice = openCameraDevice(cameraId, handler)
                ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)
            val session = openCaptureSession(camDevice, listOf(reader.surface), handler)
                ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)

            // Warm up preview for 500ms
            val previewReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            }.build()
            session.setRepeatingRequest(previewReq, null, handler)
            delay(500)

            val afLockedDeferred = CompletableDeferred<Long>()
            val triggerStartMs = System.currentTimeMillis()

            val afTriggerReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            }.build()

            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    val afState = result.get(CaptureResult.CONTROL_AF_STATE)
                    if (afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                        afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
                    ) {
                        if (!afLockedDeferred.isCompleted) {
                            afLockedDeferred.complete(System.currentTimeMillis() - triggerStartMs)
                        }
                    }
                }
            }

            session.capture(afTriggerReq, callback, handler)
            session.setRepeatingRequest(previewReq, callback, handler)

            val lockTimeMs = withTimeoutOrNull(3000L) { afLockedDeferred.await() }

            session.close()
            camDevice.close()
            reader.close()
            thread.quitSafely()

            GuidedProbeOutcome(
                passed = lockTimeMs != null,
                primaryMetric = (lockTimeMs ?: 3000L).toDouble(),
                unit = "ms",
                lowerIsBetter = true
            )
        }

    // 4. Still Photo Capture + Rust Luma Verification
    @SuppressLint("MissingPermission")
    private suspend fun runPhotoCaptureFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = HandlerThread("CamPhoto-$cameraId").apply { setUncaughtExceptionHandler { _, _ -> }; start() }
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(1920, 1080, ImageFormat.YUV_420_888, 2)

            val photoVerifiedDeferred = CompletableDeferred<Boolean>()
            reader.setOnImageAvailableListener({ ir ->
                ir.acquireLatestImage()?.use { img ->
                    val yBuf = img.planes[0].buffer
                    val bytes = ByteArray(yBuf.remaining())
                    yBuf.get(bytes)
                    val nonBlank = RustBridge.verifyFrameNonBlank(bytes)
                    if (!photoVerifiedDeferred.isCompleted) {
                        photoVerifiedDeferred.complete(nonBlank)
                    }
                }
            }, handler)

            val camDevice = openCameraDevice(cameraId, handler)
                ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)
            val session = openCaptureSession(camDevice, listOf(reader.surface), handler)
                ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)

            val startMs = System.currentTimeMillis()
            val stillReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
            }.build()
            session.capture(stillReq, null, handler)

            val validPhoto = withTimeoutOrNull(3000L) { photoVerifiedDeferred.await() } == true
            val captureLatencyMs = System.currentTimeMillis() - startMs

            session.close()
            camDevice.close()
            reader.close()
            thread.quitSafely()

            GuidedProbeOutcome(
                passed = validPhoto,
                primaryMetric = captureLatencyMs.toDouble(),
                unit = "ms",
                lowerIsBetter = true
            )
        }

    // 5. Video + Audio Mux Recording
    @SuppressLint("MissingPermission")
    private suspend fun runVideoRecordingFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = HandlerThread("CamVideo-$cameraId").apply { setUncaughtExceptionHandler { _, _ -> }; start() }
            val handler = Handler(thread.looper)
            val tempFile = File(context.cacheDir, "kprobe_test_video.mp4").apply { delete() }

            val recorder = MediaRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(tempFile.absolutePath)
                setVideoEncodingBitRate(4_000_000)
                setVideoFrameRate(30)
                setVideoSize(1280, 720)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                prepare()
            }

            val camDevice = openCameraDevice(cameraId, handler)
                ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "KB", false)
            val session = openCaptureSession(camDevice, listOf(recorder.surface), handler)
                ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "KB", false)

            val recordReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(recorder.surface)
            }.build()

            session.setRepeatingRequest(recordReq, null, handler)
            recorder.start()
            delay(2500) // Record 2.5 seconds of video + audio

            runCatching { recorder.stop() }
            recorder.release()
            session.close()
            camDevice.close()
            thread.quitSafely()

            val sizeKb = (tempFile.length() / 1024.0)
            tempFile.delete()

            GuidedProbeOutcome(
                passed = sizeKb > 50.0,
                primaryMetric = sizeKb,
                unit = "KB",
                lowerIsBetter = false
            )
        }

    // 6. Torch / Flash Probe
    private suspend fun runTorchFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val hasFlash = cameraManager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) {
                return@executeFlow GuidedProbeOutcome(true, 1.0, "bool", false)
            }
            val t0 = System.currentTimeMillis()
            cameraManager.setTorchMode(cameraId, true)
            delay(400)
            cameraManager.setTorchMode(cameraId, false)
            val elapsed = (System.currentTimeMillis() - t0).toDouble()
            GuidedProbeOutcome(true, elapsed, "ms", true)
        }

    private fun findCameraId(facing: Int): String? = runCatching {
        cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == facing
        }

    @SuppressLint("MissingPermission")
    private suspend fun openCameraDevice(cameraId: String, handler: Handler): CameraDevice? {
        val deferred = CompletableDeferred<CameraDevice?>()
        cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                deferred.complete(camera)
            }
            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                deferred.complete(null)
            }
            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                deferred.complete(null)
            }
        }, handler)
        return withTimeoutOrNull(3000L) { deferred.await() }
    }

    private suspend fun openCaptureSession(
        device: CameraDevice,
        surfaces: List<android.view.Surface>,
        handler: Handler
    ): CameraCaptureSession? {
        val deferred = CompletableDeferred<CameraCaptureSession?>()
        @Suppress("DEPRECATION")
        device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                deferred.complete(session)
            }
            override fun onConfigureFailed(session: CameraCaptureSession) {
                deferred.complete(null)
            }
        }, handler)
        return withTimeoutOrNull(3000L) { deferred.await() }
    }
}
