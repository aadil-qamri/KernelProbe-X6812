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
        } else {
            // If Back camera failed to probe on Custom Kernel, record broken signatures so diff ranks them
            listOf(
                "camera_back_preview" to "fps",
                "camera_back_autofocus" to "ms",
                "camera_back_photo_capture" to "ms",
                "camera_back_video_record" to "KB",
                "camera_torch" to "ms"
            ).forEach { (id, unit) ->
                results += executor.executeFlow(id, "Camera", "cameraserver") {
                    GuidedProbeOutcome(false, 0.0, unit, unit == "ms")
                }
            }
        }

        if (frontCamId != null) {
            onProgress("Camera (Front): Testing Preview FPS & ISP Luma...")
            results += runPreviewAndLumaFlow("camera_front_preview", frontCamId)
        } else {
            results += executor.executeFlow("camera_front_preview", "Camera", "cameraserver") {
                GuidedProbeOutcome(false, 0.0, "fps", false)
            }
        }

        return results
    }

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

    @SuppressLint("MissingPermission")
    private suspend fun runPreviewAndLumaFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = newSafeThread("CamPreview-$cameraId")
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 4)

            val frameCount = AtomicInteger(0)
            var nonBlankVerified = false

            reader.setOnImageAvailableListener({ ir ->
                runCatching {
                    ir.acquireLatestImage()?.use { img ->
                        val count = frameCount.incrementAndGet()
                        if (count == 10 || count == 15) {
                            val yBuffer = img.planes[0].buffer
                            val lumaBytes = ByteArray(yBuffer.remaining())
                            yBuffer.get(lumaBytes)
                            if (RustBridge.verifyFrameNonBlank(lumaBytes)) {
                                nonBlankVerified = true
                            }
                        }
                    }
                }
            }, handler)

            val camDevice = openCameraDevice(cameraId, handler)
            if (camDevice == null) {
                runCatching { reader.close() }
                thread.quitSafely()
                return@executeFlow GuidedProbeOutcome(false, 0.0, "fps", false)
            }

            val session = openCaptureSession(camDevice, listOf(reader.surface), handler)
            val startMs = System.currentTimeMillis()
            if (session != null) {
                runCatching {
                    val req = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(reader.surface)
                    }.build()
                    session.setRepeatingRequest(req, null, handler)
                    delay(2200)
                    session.stopRepeating()
                    session.close()
                }
            }
            val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.1)
            val fps = frameCount.get() / elapsedSec

            runCatching { camDevice.close() }
            runCatching { reader.close() }
            thread.quitSafely()

            GuidedProbeOutcome(
                passed = frameCount.get() >= 10 && nonBlankVerified,
                primaryMetric = fps,
                unit = "fps",
                lowerIsBetter = false
            )
        }

    @SuppressLint("MissingPermission")
    private suspend fun runAutofocusFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = newSafeThread("CamAF-$cameraId")
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3)
            reader.setOnImageAvailableListener({ runCatching { it.acquireLatestImage()?.close() } }, handler)

            val camDevice = openCameraDevice(cameraId, handler)
            if (camDevice == null) {
                runCatching { reader.close() }
                thread.quitSafely()
                return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)
            }
            val session = openCaptureSession(camDevice, listOf(reader.surface), handler)
            if (session == null) {
                runCatching { camDevice.close() }
                runCatching { reader.close() }
                thread.quitSafely()
                return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)
            }

            val afLockedDeferred = CompletableDeferred<Long>()
            runCatching {
                val previewReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                }.build()
                session.setRepeatingRequest(previewReq, null, handler)
                delay(400)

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
                            afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                            afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                        ) {
                            if (!afLockedDeferred.isCompleted) {
                                afLockedDeferred.complete(System.currentTimeMillis() - triggerStartMs)
                            }
                        }
                    }
                }

                session.capture(afTriggerReq, callback, handler)
                session.setRepeatingRequest(previewReq, callback, handler)
            }

            val lockTimeMs = withTimeoutOrNull(2500L) { afLockedDeferred.await() }

            runCatching { session.close() }
            runCatching { camDevice.close() }
            runCatching { reader.close() }
            thread.quitSafely()

            GuidedProbeOutcome(
                passed = lockTimeMs != null,
                primaryMetric = (lockTimeMs ?: 2500L).toDouble(),
                unit = "ms",
                lowerIsBetter = true
            )
        }

    @SuppressLint("MissingPermission")
    private suspend fun runPhotoCaptureFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = newSafeThread("CamPhoto-$cameraId")
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(1280, 720, ImageFormat.YUV_420_888, 2)

            val photoVerifiedDeferred = CompletableDeferred<Boolean>()
            reader.setOnImageAvailableListener({ ir ->
                runCatching {
                    ir.acquireLatestImage()?.use { img ->
                        val yBuf = img.planes[0].buffer
                        val bytes = ByteArray(yBuf.remaining())
                        yBuf.get(bytes)
                        val nonBlank = RustBridge.verifyFrameNonBlank(bytes)
                        if (!photoVerifiedDeferred.isCompleted) {
                            photoVerifiedDeferred.complete(nonBlank)
                        }
                    }
                }
            }, handler)

            val camDevice = openCameraDevice(cameraId, handler)
            if (camDevice == null) {
                runCatching { reader.close() }
                thread.quitSafely()
                return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)
            }
            val session = openCaptureSession(camDevice, listOf(reader.surface), handler)
            if (session == null) {
                runCatching { camDevice.close() }
                runCatching { reader.close() }
                thread.quitSafely()
                return@executeFlow GuidedProbeOutcome(false, 0.0, "ms", true)
            }

            val startMs = System.currentTimeMillis()
            runCatching {
                val stillReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                }.build()
                session.capture(stillReq, null, handler)
            }

            val validPhoto = withTimeoutOrNull(2500L) { photoVerifiedDeferred.await() } == true
            val captureLatencyMs = System.currentTimeMillis() - startMs

            runCatching { session.close() }
            runCatching { camDevice.close() }
            runCatching { reader.close() }
            thread.quitSafely()

            GuidedProbeOutcome(
                passed = validPhoto,
                primaryMetric = captureLatencyMs.toDouble(),
                unit = "ms",
                lowerIsBetter = true
            )
        }

    @SuppressLint("MissingPermission")
    private suspend fun runVideoRecordingFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val thread = newSafeThread("CamVideo-$cameraId")
            val handler = Handler(thread.looper)
            val tempFile = File(context.cacheDir, "kprobe_test_video.mp4").apply { delete() }

            var recorder: MediaRecorder? = null
            var camDevice: CameraDevice? = null
            var session: CameraCaptureSession? = null

            try {
                recorder = MediaRecorder().apply {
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

                camDevice = openCameraDevice(cameraId, handler)
                    ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "KB", false)
                session = openCaptureSession(camDevice, listOf(recorder.surface), handler)
                    ?: return@executeFlow GuidedProbeOutcome(false, 0.0, "KB", false)

                val recordReq = camDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                    addTarget(recorder.surface)
                }.build()

                session.setRepeatingRequest(recordReq, null, handler)
                recorder.start()
                delay(2000)
                runCatching { recorder.stop() }
            } finally {
                runCatching { recorder?.release() }
                runCatching { session?.close() }
                runCatching { camDevice?.close() }
                thread.quitSafely()
            }

            val sizeKb = (tempFile.length() / 1024.0)
            tempFile.delete()

            GuidedProbeOutcome(
                passed = sizeKb > 30.0,
                primaryMetric = sizeKb,
                unit = "KB",
                lowerIsBetter = false
            )
        }

    private suspend fun runTorchFlow(flowId: String, cameraId: String): FlowSignatureDto =
        executor.executeFlow(flowId, "Camera", "cameraserver") {
            val hasFlash = cameraManager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) {
                return@executeFlow GuidedProbeOutcome(true, 1.0, "bool", false)
            }
            val t0 = System.currentTimeMillis()
            cameraManager.setTorchMode(cameraId, true)
            delay(350)
            cameraManager.setTorchMode(cameraId, false)
            val elapsed = (System.currentTimeMillis() - t0).toDouble()
            GuidedProbeOutcome(true, elapsed, "ms", true)
        }

    private fun newSafeThread(name: String): HandlerThread =
        HandlerThread(name).apply {
            setUncaughtExceptionHandler { _, _ -> }
            start()
        }

    private fun findCameraId(facing: Int): String? = runCatching {
        cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == facing
        }
    }.getOrNull()

    @SuppressLint("MissingPermission")
    private suspend fun openCameraDevice(cameraId: String, handler: Handler): CameraDevice? {
        val deferred = CompletableDeferred<CameraDevice?>()
        runCatching {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!deferred.isCompleted) deferred.complete(camera)
                }
                override fun onDisconnected(camera: CameraDevice) {
                    runCatching { camera.close() }
                    if (!deferred.isCompleted) deferred.complete(null)
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    runCatching { camera.close() }
                    if (!deferred.isCompleted) deferred.complete(null)
                }
            }, handler)
        }.onFailure {
            if (!deferred.isCompleted) deferred.complete(null)
        }
        return withTimeoutOrNull(2500L) { deferred.await() }
    }

    private suspend fun openCaptureSession(
        device: CameraDevice,
        surfaces: List<android.view.Surface>,
        handler: Handler
    ): CameraCaptureSession? {
        val deferred = CompletableDeferred<CameraCaptureSession?>()
        runCatching {
            @Suppress("DEPRECATION")
            device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!deferred.isCompleted) deferred.complete(session)
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (!deferred.isCompleted) deferred.complete(null)
                }
            }, handler)
        }.onFailure {
            if (!deferred.isCompleted) deferred.complete(null)
        }
        return withTimeoutOrNull(2500L) { deferred.await() }
    }
}
