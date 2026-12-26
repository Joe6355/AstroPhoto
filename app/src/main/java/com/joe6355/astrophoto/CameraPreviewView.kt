package com.joe6355.astrophoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.media.Image
import android.media.ImageReader
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.AttributeSet
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.MotionEvent
import android.view.TextureView
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val CAMERA_SESSION_CONFIGURED = "session configured"
internal const val FIRST_HEADLESS_PREVIEW_FRAME = "first headless preview frame"

data class ManualCameraCapabilities(
    val cameraId: String,
    val exposureRangeNs: LongRange?,
    val isoRange: IntRange?,
    val minimumFocusDistance: Float?,
    val supportsManualSensor: Boolean,
    val supportsManualFocus: Boolean,
    val supportsTapToFocus: Boolean,
    val supportsJpegCapture: Boolean,
    val sensorIsoRange: IntRange? = isoRange,
    val postRawSensitivityBoostRange: IntRange? = null,
    val publicExposureRangeNs: LongRange? = exposureRangeNs,
    val vendorExposureRangeNs: LongRange? = null,
    val vendorExposureKeyName: String? = null,
    val extendedExposureProvider: String? = null,
    val usesExtendedExposure: Boolean = false,
    val maximumFrameDurationNs: Long? = null,
    val physicalCameraIds: Set<String> = emptySet()
)

data class ManualCaptureResult(
    val requestedExposureTimeNs: Long?,
    val actualExposureTimeNs: Long?,
    val requestedIso: Int?,
    val actualIso: Int?
)

internal data class CameraIsoRequest(
    val sensorIso: Int,
    val postRawBoostPercent: Int
)

internal fun effectiveIsoRange(
    sensorRange: IntRange?,
    postRawBoostRange: IntRange?
): IntRange? {
    sensorRange ?: return null
    val maximumBoost = postRawBoostRange?.last?.coerceAtLeast(100) ?: 100
    val maximum = (sensorRange.last.toLong() * maximumBoost / 100L)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
        .coerceAtLeast(sensorRange.last)
    return sensorRange.first..maximum
}

internal fun cameraIsoRequest(
    effectiveIso: Int,
    sensorRange: IntRange,
    postRawBoostRange: IntRange?
): CameraIsoRequest {
    val requested = effectiveIso.coerceAtLeast(sensorRange.first)
    if (postRawBoostRange == null || requested <= sensorRange.last) {
        return CameraIsoRequest(
            sensorIso = requested.coerceIn(sensorRange.first, sensorRange.last),
            postRawBoostPercent = postRawBoostRange
                ?.let { 100.coerceIn(it.first, it.last) }
                ?: 100
        )
    }
    val boost = ((requested.toLong() * 100L + sensorRange.last / 2L) /
        sensorRange.last.toLong())
        .coerceIn(postRawBoostRange.first.toLong(), postRawBoostRange.last.toLong())
        .toInt()
    return CameraIsoRequest(
        sensorIso = sensorRange.last,
        postRawBoostPercent = boost
    )
}

data class ManualCameraParameters(
    val exposureTimeNs: Long,
    val iso: Int,
    val focusDistance: Float,
    val focusMode: CameraFocusMode,
    val applyLongExposureToPreview: Boolean
)

enum class CameraFocusMode {
    AF,
    MF,
    INFINITY
}

enum class TapFocusStatus {
    FOCUSING,
    FOCUSED,
    FAILED,
    UNAVAILABLE
}

data class TapFocusEvent(
    val normalizedX: Float,
    val normalizedY: Float,
    val status: TapFocusStatus
)

enum class CameraCaptureStage {
    CAPTURING,
    SAVING
}

internal data class StarJpegMetadata(val optics: FinderOptics, val timing: StarExposureTiming)
internal data class TestJpegFrame(val jpegBytes: ByteArray, val starMetadata: StarJpegMetadata? = null)

private class PendingStarJpeg {
    var still: Pair<Long, ByteArray>? = null
    var capture: Pair<Long, StarJpegMetadata?>? = null
    var timeout: Runnable? = null
}

private enum class CaptureType {
    JPEG,
    TEST_JPEG
}

class CameraPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    private val onCameraError: (String) -> Unit = {},
    private val onCapabilitiesAvailable: (ManualCameraCapabilities) -> Unit = {},
    private val onCameraStatus: (String) -> Unit = {},
    private val onExposureAnalysis: (ExposureAnalysis) -> Unit = {},
    private val onExposureAnalyzerUnavailable: (String) -> Unit = {},
    private val onTapFocusEvent: (TapFocusEvent) -> Unit = {},
    private val onManualCaptureResult: (ManualCaptureResult) -> Unit = {}
) : TextureView(context, attrs), DefaultLifecycleObserver {

    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val manualCapabilityStore = ManualCameraCapabilityStore(context)
    private val lifecycleOwner = context.findActivity()
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var headlessSurfaceTexture: SurfaceTexture? = null
    private var previewSize: Size? = null
    private var sensorOrientation = 0
    private var finderPreviewOnly = false
    private var useFinderTransform = false
    private var onFinderFrame: ((FinderFrame?) -> Unit)? = null
    private var finderFrame = FinderFrame(null)
    private var finderFrameDisplayed = false
    private var finderDisplayRotation = -1
    private var activeTapFocusRegion: MeteringRectangle? = null
    private var activeTapFocusPoint: Pair<Float, Float>? = null
    private var tapFocusGeneration = 0
    private var tapFocusWaiting = false
    private var tapFocusTimeout: Runnable? = null
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownTime = 0L
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var cameraCharacteristics: CameraCharacteristics? = null
    private var manualCapabilities: ManualCameraCapabilities? = null
    private var manualParameters = ManualCameraParameters(
        exposureTimeNs = 33_333_333L,
        iso = 400,
        focusDistance = 0f,
        focusMode = CameraFocusMode.INFINITY,
        applyLongExposureToPreview = false
    )
    private var active = false
    private var externalCaptureActive = false
    private var openingCamera = false
    private var previewStarted = false
    private var headlessPreviewFrameReceived = false
    private var previewPausedForExtendedCapture = false
    private var captureInProgress = false
    private var activeCaptureType: CaptureType? = null
    private var captureResultCallback: ((Result<String>) -> Unit)? = null
    private var testShotResultCallback: ((Result<TestJpegFrame>) -> Unit)? = null
    private var pendingStarJpeg: PendingStarJpeg? = null
    private var captureStageCallback: ((CameraCaptureStage) -> Unit)? = null
    private var requestedCaptureFileName: String? = null
    private var requestedCaptureRelativeDirectory: String? = null
    private var jpegQuality = CameraSettingsStore.DEFAULT_JPEG_QUALITY
    private var exposureAnalysisEnabled = true
    private val exposureAnalyzer = ExposureAnalyzer(
        textureView = this,
        onAnalysis = onExposureAnalysis,
        onUnavailable = { message ->
            exposureAnalysisEnabled = false
            onExposureAnalyzerUnavailable(message)
        }
    )

    init {
        isClickable = true
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(
                surface: SurfaceTexture,
                width: Int,
                height: Int
            ) {
                startCamera()
                startExposureAnalyzerIfNeeded()
            }

            override fun onSurfaceTextureSizeChanged(
                surface: SurfaceTexture,
                width: Int,
                height: Int
            ) {
                previewSize?.let { configureTransform(width, height, it) }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                exposureAnalyzer.stop()
                closeCamera()
                stopBackgroundThread()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                if (!active || !useFinderTransform) return
                if (display?.rotation != finderDisplayRotation) previewSize?.let { configureTransform(width, height, it) }
                val notify = onFinderFrame ?: return
                if (!finderFrameDisplayed) {
                    finderFrameDisplayed = true
                    notify(finderFrame)
                }
            }
        }
    }

    /** Configure before attaching the view. A guided capture still has the regular JPEG and focus controls. */
    internal fun configureFinder(previewOnly: Boolean, onFrame: (FinderFrame?) -> Unit) {
        finderPreviewOnly = previewOnly
        useFinderTransform = true
        onFinderFrame = onFrame
    }

    internal fun stopReportingFinderFrames() {
        onFinderFrame = null
    }

    override fun performClick(): Boolean {
        super.performClick()
        val focusX = if (touchDownTime > 0L) touchDownX else width / 2f
        val focusY = if (touchDownTime > 0L) touchDownY else height / 2f
        requestTapFocus(focusX, focusY)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (finderPreviewOnly) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                touchDownTime = event.eventTime
                return true
            }

            MotionEvent.ACTION_UP -> {
                val dx = event.x - touchDownX
                val dy = event.y - touchDownY
                val isTap = dx * dx + dy * dy <= touchSlop * touchSlop &&
                    event.eventTime - touchDownTime <= MAX_TAP_FOCUS_TOUCH_DURATION_MS
                if (isTap) {
                    performClick()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lifecycleOwner?.lifecycle?.addObserver(this)
        if (!externalCaptureActive &&
            lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
        ) {
            active = true
            startCamera()
            startExposureAnalyzerIfNeeded()
        }
    }

    override fun onDetachedFromWindow() {
        active = false
        exposureAnalyzer.stop()
        lifecycleOwner?.lifecycle?.removeObserver(this)
        closeCamera()
        stopBackgroundThread()
        super.onDetachedFromWindow()
    }

    override fun onResume(owner: LifecycleOwner) {
        if (externalCaptureActive) return
        active = true
        startCamera()
        startExposureAnalyzerIfNeeded()
    }

    override fun onPause(owner: LifecycleOwner) {
        exposureAnalyzer.stop()
        active = false
        closeCamera()
        stopBackgroundThread()
    }

    fun setExternalCaptureActive(enabled: Boolean) {
        if (externalCaptureActive == enabled) return
        externalCaptureActive = enabled
        if (enabled) {
            active = false
            closeCamera()
            stopBackgroundThread()
        } else if (
            lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
        ) {
            active = true
            startCamera()
        }
    }

    /** Starts a service-owned Camera2 controller without an Activity preview surface. */
    fun startHeadlessCapture() {
        check(lifecycleOwner == null) { "Headless capture requires an application context" }
        if (headlessSurfaceTexture == null) {
            headlessSurfaceTexture = SurfaceTexture(false)
        }
        exposureAnalysisEnabled = false
        active = true
        startCamera()
    }

    fun stopHeadlessCapture() {
        if (headlessSurfaceTexture == null) return
        active = false
        closeCamera()
        stopBackgroundThread()
        headlessSurfaceTexture?.release()
        headlessSurfaceTexture = null
    }

    fun cancelActiveCapture(message: String = "Съёмка остановлена") {
        if (activeCaptureType == CaptureType.TEST_JPEG) {
            finishTestCapture(Result.failure(IllegalStateException(message)))
        } else {
            finishCapture(Result.failure(IllegalStateException(message)))
        }
    }

    fun updateManualParameters(
        exposureTimeNs: Long,
        iso: Int,
        focusDistance: Float,
        focusMode: CameraFocusMode,
        applyLongExposureToPreview: Boolean
    ) {
        val updatedParameters = ManualCameraParameters(
            exposureTimeNs = exposureTimeNs,
            iso = iso,
            focusDistance = focusDistance,
            focusMode = focusMode,
            applyLongExposureToPreview = applyLongExposureToPreview
        )
        if (updatedParameters == manualParameters) return
        manualParameters = updatedParameters

        backgroundHandler?.removeCallbacks(previewUpdateRunnable)
        backgroundHandler?.postDelayed(previewUpdateRunnable, 200L)
    }

    fun setExposureAnalysisEnabled(enabled: Boolean) {
        if (exposureAnalysisEnabled == enabled) return
        exposureAnalysisEnabled = enabled
        if (enabled) {
            startExposureAnalyzerIfNeeded()
        } else {
            exposureAnalyzer.stop()
        }
    }

    fun setJpegQuality(quality: Int) {
        jpegQuality = quality.coerceIn(1, 100)
    }

    private fun requestTapFocus(viewX: Float, viewY: Float) {
        val normalizedX = if (width > 0) (viewX / width).coerceIn(0f, 1f) else 0.5f
        val normalizedY = if (height > 0) (viewY / height).coerceIn(0f, 1f) else 0.5f
        val capabilities = manualCapabilities
        val characteristics = cameraCharacteristics
        val size = previewSize
        val activeArray = characteristics?.get(
            CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
        )
        val handler = backgroundHandler
        if (
            captureInProgress ||
            capabilities?.supportsTapToFocus != true ||
            characteristics == null ||
            size == null ||
            activeArray == null ||
            handler == null ||
            width <= 0 ||
            height <= 0
        ) {
            dispatchTapFocusEvent(normalizedX, normalizedY, TapFocusStatus.UNAVAILABLE)
            reportStatus("tap focus unavailable")
            return
        }

        val sensorRect = runCatching {
            calculateTapToFocusRect(
                viewWidth = width,
                viewHeight = height,
                touchX = viewX,
                touchY = viewY,
                previewWidth = size.width,
                previewHeight = size.height,
                activeArray = activeArray.toCameraSensorRect(),
                relativeRotationDegrees = calculateJpegOrientation()
            )
        }.getOrElse {
            dispatchTapFocusEvent(normalizedX, normalizedY, TapFocusStatus.UNAVAILABLE)
            reportStatus("tap focus mapping failed")
            return
        }
        val meteringRegion = MeteringRectangle(
            Rect(sensorRect.left, sensorRect.top, sensorRect.right, sensorRect.bottom),
            TAP_FOCUS_METERING_WEIGHT
        )
        dispatchTapFocusEvent(normalizedX, normalizedY, TapFocusStatus.FOCUSING)
        handler.post {
            startTapFocus(
                meteringRegion = meteringRegion,
                normalizedX = normalizedX,
                normalizedY = normalizedY
            )
        }
    }

    private fun startTapFocus(
        meteringRegion: MeteringRectangle,
        normalizedX: Float,
        normalizedY: Float
    ) {
        val session = captureSession
        val requestBuilder = previewRequestBuilder
        val handler = backgroundHandler
        if (session == null || requestBuilder == null || handler == null || !active) {
            dispatchTapFocusEvent(normalizedX, normalizedY, TapFocusStatus.UNAVAILABLE)
            reportStatus("tap focus unavailable: preview not ready")
            return
        }

        clearTapFocusState()
        tapFocusGeneration++
        val generation = tapFocusGeneration
        tapFocusWaiting = true
        activeTapFocusRegion = meteringRegion
        activeTapFocusPoint = normalizedX to normalizedY
        val callback = tapFocusCaptureCallback(generation)
        try {
            session.stopRepeating()
            requestBuilder.set(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_AUTO
            )
            requestBuilder.set(
                CaptureRequest.CONTROL_AF_REGIONS,
                arrayOf(meteringRegion)
            )
            requestBuilder.set(
                CaptureRequest.CONTROL_AF_TRIGGER,
                CaptureRequest.CONTROL_AF_TRIGGER_CANCEL
            )
            session.capture(requestBuilder.build(), null, handler)
            requestBuilder.set(
                CaptureRequest.CONTROL_AF_TRIGGER,
                CaptureRequest.CONTROL_AF_TRIGGER_START
            )
            session.capture(requestBuilder.build(), callback, handler)
            requestBuilder.set(
                CaptureRequest.CONTROL_AF_TRIGGER,
                CaptureRequest.CONTROL_AF_TRIGGER_IDLE
            )
            session.setRepeatingRequest(requestBuilder.build(), callback, handler)
            tapFocusTimeout = Runnable {
                finishTapFocus(generation, TapFocusStatus.FAILED, "timeout")
            }.also {
                handler.postDelayed(it, TAP_FOCUS_TIMEOUT_MS)
            }
            reportStatus(
                "tap focus started x=${meteringRegion.rect.centerX()} " +
                    "y=${meteringRegion.rect.centerY()}"
            )
        } catch (exception: Exception) {
            finishTapFocus(generation, TapFocusStatus.FAILED, "request failed")
            Log.w("AstroPhotoCamera", "Tap focus request failed", exception)
        }
    }

    private fun tapFocusCaptureCallback(
        generation: Int
    ): CameraCaptureSession.CaptureCallback =
        object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult
            ) {
                when (result.get(CaptureResult.CONTROL_AF_STATE)) {
                    CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ->
                        finishTapFocus(generation, TapFocusStatus.FOCUSED, "focused")

                    CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED ->
                        finishTapFocus(generation, TapFocusStatus.FAILED, "not focused")
                }
            }

            override fun onCaptureFailed(
                session: CameraCaptureSession,
                request: CaptureRequest,
                failure: CaptureFailure
            ) {
                finishTapFocus(generation, TapFocusStatus.FAILED, "capture failed")
            }

            override fun onCaptureSequenceAborted(
                session: CameraCaptureSession,
                sequenceId: Int
            ) {
                finishTapFocus(generation, TapFocusStatus.FAILED, "sequence aborted")
            }
        }

    private fun finishTapFocus(
        generation: Int,
        status: TapFocusStatus,
        reason: String
    ) {
        if (generation != tapFocusGeneration || !tapFocusWaiting) return
        tapFocusWaiting = false
        tapFocusTimeout?.let { backgroundHandler?.removeCallbacks(it) }
        tapFocusTimeout = null
        val point = activeTapFocusPoint
        val requestBuilder = previewRequestBuilder
        val session = captureSession
        val handler = backgroundHandler
        if (requestBuilder != null && session != null && handler != null) {
            runCatching {
                applyManualParameters(requestBuilder, forPreview = true)
                requestBuilder.set(
                    CaptureRequest.CONTROL_AF_TRIGGER,
                    CaptureRequest.CONTROL_AF_TRIGGER_IDLE
                )
                session.setRepeatingRequest(requestBuilder.build(), null, handler)
            }.onFailure {
                Log.w("AstroPhotoCamera", "Unable to restore preview after tap focus", it)
            }
        }
        if (point != null) {
            dispatchTapFocusEvent(point.first, point.second, status)
        }
        reportStatus("tap focus ${status.name.lowercase(Locale.US)}: $reason")
    }

    private fun clearTapFocusState() {
        tapFocusGeneration++
        tapFocusWaiting = false
        tapFocusTimeout?.let { backgroundHandler?.removeCallbacks(it) }
        tapFocusTimeout = null
        activeTapFocusRegion = null
        activeTapFocusPoint = null
    }

    private fun dispatchTapFocusEvent(
        normalizedX: Float,
        normalizedY: Float,
        status: TapFocusStatus
    ) {
        mainHandler.post {
            onTapFocusEvent(
                TapFocusEvent(
                    normalizedX = normalizedX.coerceIn(0f, 1f),
                    normalizedY = normalizedY.coerceIn(0f, 1f),
                    status = status
                )
            )
        }
    }

    private fun startExposureAnalyzerIfNeeded() {
        if (exposureAnalysisEnabled && active && isAvailable && previewStarted) {
            exposureAnalyzer.start()
        }
    }

    private val previewUpdateRunnable = Runnable {
        val requestBuilder = previewRequestBuilder ?: return@Runnable
        if (manualParameters.focusMode != CameraFocusMode.AF) {
            clearTapFocusState()
        }
        applyManualParameters(requestBuilder, forPreview = true)
        if (tapFocusWaiting) return@Runnable
        submitRepeatingRequest(requestBuilder)
    }

    fun captureJpeg(
        fileName: String? = null,
        relativeDirectory: String? = null,
        onStageChanged: (CameraCaptureStage) -> Unit = {},
        onResult: (Result<String>) -> Unit
    ) {
        if (captureInProgress) {
            onResult(Result.failure(IllegalStateException("Съёмка уже выполняется")))
            return
        }

        val handler = backgroundHandler
        if (handler == null) {
            onResult(Result.failure(IllegalStateException("Камера ещё не готова")))
            return
        }

        captureInProgress = true
        activeCaptureType = CaptureType.JPEG
        requestedCaptureFileName = fileName
        requestedCaptureRelativeDirectory = relativeDirectory
        captureStageCallback = onStageChanged
        captureResultCallback = onResult
        reportStatus("capture started: JPEG")
        notifyCaptureStage(CameraCaptureStage.CAPTURING)
        handler.post {
            val camera = cameraDevice
            val session = captureSession
            val jpegReader = imageReader
            if (camera == null || session == null || jpegReader == null || !active) {
                finishCapture(Result.failure(IllegalStateException("Камера не готова к съёмке")))
                return@post
            }

            try {
                val captureRequest = camera.createCaptureRequest(
                    CameraDevice.TEMPLATE_STILL_CAPTURE
                ).apply {
                    addTarget(jpegReader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.JPEG_QUALITY, jpegQuality.toByte())
                    set(CaptureRequest.JPEG_ORIENTATION, calculateJpegOrientation())
                }
                applyManualParameters(captureRequest)
                pausePreviewForExtendedCapture(session)

                session.capture(
                    captureRequest.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            handleManualCaptureCompleted(request, result)
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure
                        ) {
                            handleManualCaptureFailure(request)
                            finishCapture(
                                Result.failure(
                                    IllegalStateException("Камера не смогла сделать JPEG-снимок")
                                )
                            )
                        }

                        override fun onCaptureSequenceAborted(
                            session: CameraCaptureSession,
                            sequenceId: Int
                        ) {
                            finishCapture(
                                Result.failure(IllegalStateException("Съёмка была прервана"))
                            )
                        }
                    },
                    handler
                )
            } catch (exception: Exception) {
                handleManualCaptureSubmissionFailure()
                finishCapture(
                    Result.failure(
                        IllegalStateException(
                            exception.message ?: "Не удалось запустить JPEG-съёмку",
                            exception
                        )
                    )
                )
            }
        }
    }

    internal fun captureTestJpeg(
        onStageChanged: (CameraCaptureStage) -> Unit = {},
        forStarAlignment: Boolean = false,
        onResult: (Result<TestJpegFrame>) -> Unit
    ) {
        if (captureInProgress) {
            onResult(Result.failure(IllegalStateException("Съёмка уже выполняется")))
            return
        }
        val handler = backgroundHandler
        if (handler == null) {
            onResult(Result.failure(IllegalStateException("Камера ещё не готова")))
            return
        }

        captureInProgress = true
        activeCaptureType = CaptureType.TEST_JPEG
        testShotResultCallback = onResult
        captureStageCallback = onStageChanged
        val starJpeg = if (forStarAlignment) PendingStarJpeg() else null
        pendingStarJpeg = starJpeg
        reportStatus("capture started: test JPEG")
        notifyCaptureStage(CameraCaptureStage.CAPTURING)
        handler.post {
            val camera = cameraDevice
            val session = captureSession
            val jpegReader = imageReader
            if (camera == null || session == null || jpegReader == null || !active) {
                finishTestCapture(
                    Result.failure(
                        IllegalStateException("Камера не готова к пробному кадру")
                    )
                )
                return@post
            }

            try {
                val characteristics = cameraCharacteristics
                val captureRequest = camera.createCaptureRequest(
                    CameraDevice.TEMPLATE_STILL_CAPTURE
                ).apply {
                    addTarget(jpegReader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.JPEG_QUALITY, jpegQuality.toByte())
                    set(CaptureRequest.JPEG_ORIENTATION, if (forStarAlignment) 0 else calculateJpegOrientation())
                }
                applyManualParameters(captureRequest)
                if (forStarAlignment) {
                    val available = characteristics?.availableCaptureRequestKeys
                    if (available?.contains(CaptureRequest.CONTROL_ENABLE_ZSL) == true) {
                        captureRequest.set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
                    }
                    if (available?.contains(CaptureRequest.FLASH_MODE) == true) {
                        captureRequest.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        characteristics?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.contains(1f) == true) {
                        captureRequest.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
                    }
                }
                pausePreviewForExtendedCapture(session)
                session.capture(
                    captureRequest.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        private var startSensorNanos = 0L
                        private var startCallbackNanos = 0L

                        override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest,
                                                      timestamp: Long, frameNumber: Long) {
                            if (starJpeg == null) return
                            startSensorNanos = timestamp
                            startCallbackNanos = SystemClock.elapsedRealtimeNanos()
                        }

                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            handleManualCaptureCompleted(request, result)
                            if (starJpeg != null && pendingStarJpeg === starJpeg) {
                                val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: startSensorNanos
                                val metadata = characteristics?.let {
                                    starJpegMetadata(result, it, jpegReader.width, jpegReader.height, timestamp, startCallbackNanos)
                                }
                                starJpeg.capture = timestamp to metadata
                                finishPairedStarJpeg(starJpeg)
                            }
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure
                        ) {
                            if (starJpeg != null && pendingStarJpeg !== starJpeg) return
                            handleManualCaptureFailure(request)
                            finishTestCapture(
                                Result.failure(
                                    IllegalStateException(
                                        "Камера не смогла сделать пробный кадр"
                                    )
                                )
                            )
                        }

                        override fun onCaptureSequenceAborted(
                            session: CameraCaptureSession,
                            sequenceId: Int
                        ) {
                            if (starJpeg != null && pendingStarJpeg !== starJpeg) return
                            finishTestCapture(
                                Result.failure(
                                    IllegalStateException(
                                        "Пробный кадр был прерван"
                                    )
                                )
                            )
                        }
                    },
                    handler
                )
                if (starJpeg != null) {
                    val timeout = Runnable {
                        if (pendingStarJpeg === starJpeg) {
                            runCatching { session.abortCaptures() }
                            finishTestCapture(Result.failure(IllegalStateException("Камера не вернула пробный кадр вовремя")))
                            previewRequestBuilder?.let(::submitRepeatingRequest)
                        }
                    }
                    starJpeg.timeout = timeout
                    handler.postDelayed(timeout, manualParameters.exposureTimeNs / 1_000_000 + 10_000)
                }
            } catch (exception: Exception) {
                handleManualCaptureSubmissionFailure()
                finishTestCapture(
                    Result.failure(
                        IllegalStateException(
                            exception.message
                                ?: "Не удалось запустить пробный кадр",
                            exception
                        )
                    )
                )
            }
        }
    }

    private fun starJpegMetadata(result: TotalCaptureResult, logical: CameraCharacteristics, width: Int, height: Int,
                                 sensorTimestamp: Long, callbackTimestamp: Long): StarJpegMetadata? {
        val hardwareClockMatches = logical.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        val started = if (hardwareClockMatches) sensorTimestamp else callbackTimestamp
        val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return null
        if (sensorTimestamp <= 0 || started <= 0 || exposure <= 0) return null
        val optics = jpegFinderOptics(result, logical, width, height, 0) ?: return null
        return StarJpegMetadata(optics, StarExposureTiming(started, exposure, SystemClock.elapsedRealtimeNanos(), hardwareClockMatches))
    }

    private fun jpegFinderOptics(result: TotalCaptureResult, logical: CameraCharacteristics,
                                 width: Int, height: Int, turns: Int): FinderOptics? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            kotlin.math.abs((result.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: 1f) - 1f) > 0.02f) return null
        val active = logical.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val crop = result.get(CaptureResult.SCALER_CROP_REGION) ?: active
        if (active.width() <= 0 || active.height() <= 0 || !active.contains(crop) ||
            kotlin.math.abs(crop.exactCenterX() - active.exactCenterX()) > active.width() * 0.02f ||
            kotlin.math.abs(crop.exactCenterY() - active.exactCenterY()) > active.height() * 0.02f) return null
        val physicalId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        } else null
        val lens = physicalId?.takeIf { it != cameraDevice?.id }?.let {
            runCatching { cameraManager?.getCameraCharacteristics(it) }.getOrNull() ?: return null
        } ?: logical
        val physical = lens.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val pixels = lens.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) ?: return null
        val lensArray = lens.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val focal = result.get(CaptureResult.LENS_FOCAL_LENGTH)
            ?: lens.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.singleOrNull() ?: return null
        val cropWidthMm = physical.width.toDouble() * lensArray.width() / pixels.width * crop.width() / active.width()
        val cropHeightMm = physical.height.toDouble() * lensArray.height() / pixels.height * crop.height() / active.height()
        return finderOptics(focal.toDouble(), cropWidthMm, cropHeightMm, width, height, turns)
    }

    private fun finishPairedStarJpeg(pending: PendingStarJpeg) {
        if (pendingStarJpeg !== pending) return
        val (timestamp, bytes) = pending.still ?: return
        val (expectedTimestamp, metadata) = pending.capture ?: return
        if (expectedTimestamp != 0L && timestamp != expectedTimestamp) return
        finishTestCapture(Result.success(TestJpegFrame(bytes, metadata)))
    }

    private fun startCamera() {
        if (!active || !hasCameraSurface() || cameraDevice != null || openingCamera) return
        startBackgroundThread()
        openRearCamera()
    }

    private fun cameraSurfaceTexture(): SurfaceTexture? =
        headlessSurfaceTexture ?: surfaceTexture

    private fun hasCameraSurface(): Boolean = cameraSurfaceTexture() != null

    @SuppressLint("MissingPermission")
    private fun openRearCamera() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            reportError("Нет разрешения CAMERA")
            return
        }

        val manager = cameraManager ?: run {
            reportError("Системная служба камеры недоступна")
            return
        }

        try {
            val rearCandidates = readRearCameraCandidates(
                cameraManager = manager,
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                cachedMaximumExposureNs = { id ->
                    manualCapabilityStore.load(id).maximumExposureNs
                }
            )
            val cameraId = selectBestRearCameraId(rearCandidates) ?: run {
                reportError("Основная задняя камера не найдена")
                return
            }

            val characteristics = manager.getCameraCharacteristics(cameraId)
            cameraCharacteristics = characteristics
            val publicExposureRange = characteristics.get(
                CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE
            )?.let { it.lower..it.upper }
            val storedOverrides = manualCapabilityStore.load(cameraId)
            val exposureRangeSelection = selectManualExposureRange(
                publicRangeNs = publicExposureRange,
                vendorRange = readVendorExposureRange(
                    characteristics = characteristics,
                    profile = cameraCompatibilityProfile(
                        manufacturer = Build.MANUFACTURER,
                        model = Build.MODEL
                    )
                ),
                cachedMaximumExposureNs = storedOverrides.maximumExposureNs
            )
            val sensorIsoRange = characteristics.get(
                CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE
            )
            val postRawBoostRange = characteristics.get(
                CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE
            )
            val maximumFrameDuration = characteristics.get(
                CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION
            )
            val minimumFocusDistance = characteristics.get(
                CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE
            )
            val availableAfModes = characteristics.get(
                CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
            ) ?: intArrayOf()
            val maxAfRegions = characteristics.get(
                CameraCharacteristics.CONTROL_MAX_REGIONS_AF
            ) ?: 0
            sensorOrientation = characteristics.get(
                CameraCharacteristics.SENSOR_ORIENTATION
            ) ?: 0
            val streamConfigurationMap = characteristics.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
            )
            val jpegSize = streamConfigurationMap
                ?.getOutputSizes(ImageFormat.JPEG)
                ?.maxByOrNull { it.width.toLong() * it.height }
            val jpegCaptureAvailable = !finderPreviewOnly && jpegSize?.let(::createJpegImageReader) == true
            val cameraCapabilities = ManualCameraCapabilities(
                cameraId = cameraId,
                exposureRangeNs = exposureRangeSelection.effectiveRangeNs,
                isoRange = effectiveIsoRange(
                    sensorRange = sensorIsoRange?.let { it.lower..it.upper },
                    postRawBoostRange = postRawBoostRange?.let { it.lower..it.upper }
                ),
                minimumFocusDistance = minimumFocusDistance,
                supportsManualSensor = supportsVerifiedManualSensor(characteristics),
                supportsManualFocus = (minimumFocusDistance ?: 0f) > 0f,
                supportsTapToFocus = maxAfRegions > 0 &&
                    availableAfModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO),
                supportsJpegCapture = jpegCaptureAvailable,
                sensorIsoRange = sensorIsoRange?.let { it.lower..it.upper },
                postRawSensitivityBoostRange = postRawBoostRange?.let {
                    it.lower..it.upper
                },
                publicExposureRangeNs = exposureRangeSelection.publicRangeNs,
                vendorExposureRangeNs = exposureRangeSelection.vendorRange?.rangeNs,
                vendorExposureKeyName = exposureRangeSelection.vendorRange?.keyName,
                extendedExposureProvider = exposureRangeSelection.source
                    ?.takeIf { exposureRangeSelection.usesExtendedRange }
                    ?.displayName,
                usesExtendedExposure = exposureRangeSelection.usesExtendedRange,
                maximumFrameDurationNs = maximumFrameDuration,
                physicalCameraIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    characteristics.physicalCameraIds
                } else {
                    emptySet()
                }
            )
            manualCapabilities = cameraCapabilities
            mainHandler.post { onCapabilitiesAvailable(cameraCapabilities) }

            val sizes = streamConfigurationMap?.getOutputSizes(SurfaceTexture::class.java)
            val selectedSize = choosePreviewSize(sizes) ?: run {
                reportError("Камера не предоставила размер для preview")
                return
            }

            previewSize = selectedSize
            cameraSurfaceTexture()?.setDefaultBufferSize(selectedSize.width, selectedSize.height)
            if (headlessSurfaceTexture == null) configureTransform(width, height, selectedSize)

            openingCamera = true
            manager.openCamera(cameraId, cameraStateCallback, backgroundHandler)
        } catch (exception: Exception) {
            openingCamera = false
            reportError(
                exception.message ?: "Не удалось открыть заднюю камеру"
            )
        }
    }

    private val cameraStateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            openingCamera = false
            if (!active || !hasCameraSurface()) {
                camera.close()
                return
            }
            cameraDevice = camera
            reportStatus("camera opened")
            createPreviewSession(camera)
        }

        override fun onDisconnected(camera: CameraDevice) {
            openingCamera = false
            camera.close()
            val message = "Камера была отключена"
            closeCamera(message)
            reportError(message)
        }

        override fun onError(camera: CameraDevice, error: Int) {
            openingCamera = false
            camera.close()
            val message = if (cameraDevice == null) "Ошибка открытия камеры: ${cameraErrorName(error)}"
                else "Камера сообщила об ошибке: ${cameraErrorName(error)}"
            closeCamera(message)
            reportError(message)
        }
    }

    private fun createJpegImageReader(size: Size): Boolean {
        return try {
            imageReader?.close()
            imageReader = ImageReader.newInstance(
                size.width,
                size.height,
                ImageFormat.JPEG,
                2
            ).apply {
                setOnImageAvailableListener(
                    { reader -> saveAvailableJpeg(reader) },
                    backgroundHandler
                )
            }
            true
        } catch (exception: Exception) {
            imageReader?.close()
            imageReader = null
            reportError(
                exception.message ?: "Не удалось подготовить JPEG-съёмку"
            )
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun createPreviewSession(camera: CameraDevice) {
        val texture = cameraSurfaceTexture() ?: return
        val surface = Surface(texture)
        previewSurface = surface

        try {
            val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                if (useFinderTransform && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    cameraCharacteristics?.get(CameraCharacteristics.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES)
                        ?.contains(CaptureRequest.SCALER_ROTATE_AND_CROP_NONE) == true) {
                    set(CaptureRequest.SCALER_ROTATE_AND_CROP, CaptureRequest.SCALER_ROTATE_AND_CROP_NONE)
                }
            }
            previewRequestBuilder = requestBuilder
            applyManualParameters(requestBuilder, forPreview = true)

            val outputSurfaces = buildList {
                add(surface)
                imageReader?.surface?.let(::add)
            }
            camera.createCaptureSession(
                outputSurfaces,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice != camera || !active) {
                            session.close()
                            return
                        }
                        captureSession = session
                        reportStatus(CAMERA_SESSION_CONFIGURED)
                        submitRepeatingRequest(requestBuilder)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        reportError("Не удалось настроить поток preview")
                    }
                },
                backgroundHandler
            )
        } catch (exception: Exception) {
            surface.release()
            previewSurface = null
            reportError(exception.message ?: "Не удалось создать поток preview")
        }
    }

    private fun applyManualParameters(
        requestBuilder: CaptureRequest.Builder,
        forPreview: Boolean = false
    ) {
        val capabilities = manualCapabilities ?: return
        val parameters = manualParameters
        val exposureRange = capabilities.exposureRangeNs
        val isoRange = capabilities.isoRange
        val sensorIsoRange = capabilities.sensorIsoRange
        val headlessPreviewExposure = if (forPreview && headlessSurfaceTexture != null) {
            boundedHeadlessPreviewExposureNs(parameters.exposureTimeNs, capabilities.publicExposureRangeNs)
        } else null
        val automaticPreviewExposure = headlessPreviewExposure == null && shouldUseAutomaticPreviewExposure(
            forPreview = forPreview,
            applyLongExposureToPreview = parameters.applyLongExposureToPreview,
            requestedExposureTimeNs = parameters.exposureTimeNs,
            publicExposureRangeNs = capabilities.publicExposureRangeNs,
            usesExtendedExposure = capabilities.usesExtendedExposure
        )

        requestBuilder.set(
            CaptureRequest.CONTROL_AWB_MODE,
            CaptureRequest.CONTROL_AWB_MODE_AUTO
        )

        if (automaticPreviewExposure) {
            requestBuilder.set(
                CaptureRequest.CONTROL_AE_MODE,
                CaptureRequest.CONTROL_AE_MODE_ON
            )
        } else if (
            capabilities.supportsManualSensor &&
            exposureRange != null &&
            isoRange != null &&
            sensorIsoRange != null
        ) {
            val isoRequest = cameraIsoRequest(
                effectiveIso = parameters.iso.coerceIn(isoRange.first, isoRange.last),
                sensorRange = sensorIsoRange,
                postRawBoostRange = capabilities.postRawSensitivityBoostRange
            )
            val requestedExposure = (headlessPreviewExposure ?: parameters.exposureTimeNs).coerceIn(
                exposureRange.first,
                exposureRange.last
            )
            if (!forPreview || headlessPreviewExposure != null) {
                requestBuilder.set(
                    CaptureRequest.CONTROL_CAPTURE_INTENT,
                    CaptureRequest.CONTROL_CAPTURE_INTENT_MANUAL
                )
                // A still template may enable ZSL and reuse an automatically exposed preview frame.
                // Manual stills must use the sensor parameters from this request.
                if (cameraCharacteristics?.availableCaptureRequestKeys
                        ?.contains(CaptureRequest.CONTROL_ENABLE_ZSL) == true) {
                    requestBuilder.set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
                }
            }
            requestBuilder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            requestBuilder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            requestBuilder.set(
                CaptureRequest.SENSOR_EXPOSURE_TIME,
                requestedExposure
            )
            requestBuilder.set(
                CaptureRequest.SENSOR_SENSITIVITY,
                isoRequest.sensorIso
            )
            capabilities.postRawSensitivityBoostRange?.let {
                requestBuilder.set(
                    CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST,
                    isoRequest.postRawBoostPercent
                )
            }
            val supportsFrameDuration = cameraCharacteristics
                ?.availableCaptureRequestKeys
                ?.contains(CaptureRequest.SENSOR_FRAME_DURATION) == true
            manualFrameDurationNs(
                requestedExposureNs = requestedExposure,
                maximumFrameDurationNs = capabilities.maximumFrameDurationNs,
                supported = supportsFrameDuration
            )?.let { frameDuration ->
                requestBuilder.set(
                    CaptureRequest.SENSOR_FRAME_DURATION,
                    frameDuration
                )
            }
        } else {
            requestBuilder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }

        val minimumFocusDistance = capabilities.minimumFocusDistance
        when (parameters.focusMode) {
            CameraFocusMode.AF -> {
                val tapRegion = activeTapFocusRegion
                if (tapRegion != null && capabilities.supportsTapToFocus) {
                    requestBuilder.set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_AUTO
                    )
                    requestBuilder.set(
                        CaptureRequest.CONTROL_AF_REGIONS,
                        arrayOf(tapRegion)
                    )
                } else {
                    requestBuilder.set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                    )
                }
            }

            CameraFocusMode.MF -> {
                if (capabilities.supportsManualFocus && minimumFocusDistance != null) {
                    requestBuilder.set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_OFF
                    )
                    requestBuilder.set(
                        CaptureRequest.LENS_FOCUS_DISTANCE,
                        parameters.focusDistance.coerceIn(0f, minimumFocusDistance)
                    )
                }
            }

            CameraFocusMode.INFINITY -> {
                requestBuilder.set(
                    CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_OFF
                )
                requestBuilder.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
            }
        }
    }

    private fun submitRepeatingRequest(requestBuilder: CaptureRequest.Builder) {
        val session = captureSession ?: return
        try {
            val readyCallback = if (headlessSurfaceTexture != null && !headlessPreviewFrameReceived) {
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        if (captureSession !== session || !active || headlessPreviewFrameReceived) return
                        headlessPreviewFrameReceived = true
                        // Configuration alone is too early on some HALs: their first still uses AE values.
                        reportStatus(FIRST_HEADLESS_PREVIEW_FRAME)
                    }
                }
            } else if (onFinderFrame != null) finderCaptureCallback() else null
            session.setRepeatingRequest(
                requestBuilder.build(),
                readyCallback,
                backgroundHandler
            )
            if (!previewStarted) {
                previewStarted = true
            }
            startExposureAnalyzerIfNeeded()
        } catch (exception: Exception) {
            reportError(exception.message ?: "Не удалось обновить параметры preview")
        }
    }

    private fun finderCaptureCallback(): CameraCaptureSession.CaptureCallback {
        val characteristics = cameraCharacteristics
        val size = previewSize
        val physical = characteristics?.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val pixels = characteristics?.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val activeArray = characteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val jpegSize = imageReader?.let { Size(it.width, it.height) }
        var lastFocal: Float? = null
        var lastCrop: Rect? = null
        return object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                if (captureSession !== session || !active || physical == null || pixels == null || size == null) return
                val focal = result.get(CaptureResult.LENS_FOCAL_LENGTH) ?: return
                val crop = result.get(CaptureResult.SCALER_CROP_REGION) ?: activeArray ?: return
                if (lastFocal == focal && crop == lastCrop) return
                lastFocal = focal
                lastCrop = crop
                val optics = finderOptics(focal.toDouble(), physical.width.toDouble() * crop.width() / pixels.width,
                    physical.height.toDouble() * crop.height() / pixels.height, size.width, size.height, sensorOrientation / 90)
                // Preview and JPEG can use different aspect ratios. Only predict crossing the
                // photo boundary when camera metadata describes a usable, centred crop.
                val jpeg = jpegSize?.let {
                    jpegFinderOptics(result, characteristics, it.width, it.height, sensorOrientation / 90)
                }
                mainHandler.post {
                    if (captureSession === session && active) {
                        finderFrame = FinderFrame(optics, jpeg)
                        if (finderFrameDisplayed) onFinderFrame?.invoke(finderFrame)
                    }
                }
            }
        }
    }

    private fun pausePreviewForExtendedCapture(session: CameraCaptureSession) {
        val capabilities = manualCapabilities ?: return
        val publicMaximum = capabilities.publicExposureRangeNs?.last ?: return
        if (
            !capabilities.usesExtendedExposure ||
            manualParameters.exposureTimeNs <= publicMaximum
        ) {
            return
        }
        session.stopRepeating()
        previewPausedForExtendedCapture = true
        exposureAnalyzer.stop()
        reportStatus("preview paused for vendor extended exposure")
    }

    private fun handleManualCaptureCompleted(
        request: CaptureRequest,
        result: TotalCaptureResult
    ) {
        val capabilities = manualCapabilities ?: return
        if (!capabilities.supportsManualSensor) return

        val requestedExposure = request.get(CaptureRequest.SENSOR_EXPOSURE_TIME)
        val actualExposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        Log.i("AstroPhotoCapture", "camera=${capabilities.cameraId} frame=${result.frameNumber} " +
            "requestedExposureNs=$requestedExposure actualExposureNs=$actualExposure " +
            "requestedSensorIso=${request.get(CaptureRequest.SENSOR_SENSITIVITY)} " +
            "actualSensorIso=${result.get(CaptureResult.SENSOR_SENSITIVITY)} " +
            "requestedAe=${request.get(CaptureRequest.CONTROL_AE_MODE)} " +
            "actualAe=${result.get(CaptureResult.CONTROL_AE_MODE)} " +
            "requestedZsl=${request.get(CaptureRequest.CONTROL_ENABLE_ZSL)} " +
            "actualZsl=${result.get(CaptureResult.CONTROL_ENABLE_ZSL)} " +
            "requestedIntent=${request.get(CaptureRequest.CONTROL_CAPTURE_INTENT)} " +
            "actualIntent=${result.get(CaptureResult.CONTROL_CAPTURE_INTENT)} " +
            "sensorTimestampNs=${result.get(CaptureResult.SENSOR_TIMESTAMP)}")
        val exposureLimit = if (
            requestedExposure != null &&
            actualExposure != null &&
            materiallyLowerThanRequested(requestedExposure, actualExposure)
        ) {
            actualExposure.coerceAtLeast(
                capabilities.publicExposureRangeNs?.first
                    ?: capabilities.exposureRangeNs?.first
                    ?: 1L
            )
        } else {
            null
        }

        val requestedSensorIso = request.get(CaptureRequest.SENSOR_SENSITIVITY)
        val requestedBoost = request.get(
            CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST
        ) ?: 100
        val actualSensorIso = result.get(CaptureResult.SENSOR_SENSITIVITY)
        val actualBoostValue = result.get(
            CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST
        )
        val requestedEffectiveIso = effectiveCaptureIso(
            sensorIso = requestedSensorIso,
            boostPercent = requestedBoost
        )
        val actualEffectiveIso = if (requestedBoost > 100 && actualBoostValue == null) {
            null
        } else {
            effectiveCaptureIso(
                sensorIso = actualSensorIso,
                boostPercent = actualBoostValue ?: 100
            )
        }
        mainHandler.post {
            onManualCaptureResult(
                ManualCaptureResult(
                    requestedExposureTimeNs = requestedExposure,
                    actualExposureTimeNs = actualExposure,
                    requestedIso = requestedEffectiveIso,
                    actualIso = actualEffectiveIso ?: actualSensorIso
                )
            )
        }
        // Report an ISO mismatch above without promoting it to a permanent range restriction.
        updateManualCapabilityLimits(maximumExposureNs = exposureLimit)
    }

    private fun handleManualCaptureFailure(request: CaptureRequest) {
        val requestedExposure = request.get(CaptureRequest.SENSOR_EXPOSURE_TIME) ?: return
        downgradeExtendedExposureAfterFailure(requestedExposure)
    }

    private fun handleManualCaptureSubmissionFailure() {
        downgradeExtendedExposureAfterFailure(manualParameters.exposureTimeNs)
    }

    private fun downgradeExtendedExposureAfterFailure(requestedExposureNs: Long) {
        val capabilities = manualCapabilities ?: return
        val publicMaximum = capabilities.publicExposureRangeNs?.last ?: return
        if (!capabilities.usesExtendedExposure || requestedExposureNs <= publicMaximum) return
        updateManualCapabilityLimits(maximumExposureNs = publicMaximum)
    }

    private fun updateManualCapabilityLimits(
        maximumExposureNs: Long? = null
    ) {
        val current = manualCapabilities ?: return
        if (maximumExposureNs == null) return
        maximumExposureNs?.let {
            manualCapabilityStore.limitMaximumExposure(current.cameraId, it)
        }
        val stored = manualCapabilityStore.load(current.cameraId)
        val updatedExposureRange = applyExposureMaximumOverride(
            current.exposureRangeNs,
            stored.maximumExposureNs
        )
        val stillUsesExtendedExposure = current.usesExtendedExposure &&
            updatedExposureRange?.last?.let { maximum ->
                current.publicExposureRangeNs?.let { maximum > it.last } ?: true
            } == true
        val updated = current.copy(
            exposureRangeNs = updatedExposureRange,
            usesExtendedExposure = stillUsesExtendedExposure
        )
        if (updated == current) return
        manualCapabilities = updated
        manualParameters = manualParameters.copy(
            exposureTimeNs = updatedExposureRange?.let {
                manualParameters.exposureTimeNs.coerceIn(it.first, it.last)
            } ?: manualParameters.exposureTimeNs
        )
        reportStatus("manual camera limits adjusted from capture result")
        mainHandler.post { onCapabilitiesAvailable(updated) }
    }

    private fun effectiveCaptureIso(sensorIso: Int?, boostPercent: Int): Int? {
        sensorIso ?: return null
        if (sensorIso <= 0 || boostPercent <= 0) return null
        return (sensorIso.toLong() * boostPercent.toLong() / 100L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    }

    // SM-S721B can stall on the second vendor exposure, even with no preview in between.
    // Leave this service session idle until the service replaces or closes it.
    internal val needsFreshSeriesCamera: Boolean
        get() = previewPausedForExtendedCapture && headlessSurfaceTexture != null &&
            Build.MODEL == "SM-S721B" && manualCapabilities?.vendorExposureKeyName == SAMSUNG_EXPOSURE_RANGE_KEY

    private fun resumePreviewAfterExtendedCapture() {
        if (!previewPausedForExtendedCapture) return
        if (needsFreshSeriesCamera) return
        previewPausedForExtendedCapture = false
        if (!active) return
        val requestBuilder = previewRequestBuilder ?: return
        applyManualParameters(requestBuilder, forPreview = true)
        submitRepeatingRequest(requestBuilder)
        reportStatus("preview resumed after vendor extended exposure")
    }

    private fun saveAvailableJpeg(reader: ImageReader) {
        val image = try {
            reader.acquireNextImage()
        } catch (exception: Exception) {
            finishActiveJpegCaptureWithError(exception)
            return
        } ?: return

        try {
            val captureType = activeCaptureType
            if (
                captureType != CaptureType.JPEG &&
                captureType != CaptureType.TEST_JPEG
            ) {
                return
            }
            val buffer = image.planes.firstOrNull()?.buffer
                ?: error("Камера вернула пустой JPEG")
            val jpegBytes = ByteArray(buffer.remaining())
            buffer.get(jpegBytes)
            // Correlate JPEG EXIF and Camera2 values by the sensor/image timestamp.
            runCatching {
                val exif = androidx.exifinterface.media.ExifInterface(java.io.ByteArrayInputStream(jpegBytes))
                Log.i("AstroPhotoCapture", "jpegTimestampNs=${image.timestamp} " +
                    "exifExposureSeconds=${exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_EXPOSURE_TIME)} " +
                    "exifIso=${exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)}")
            }
            if (captureType == CaptureType.TEST_JPEG) {
                notifyCaptureStage(CameraCaptureStage.SAVING)
                reportStatus("test JPEG captured")
                val pending = pendingStarJpeg
                if (pending == null) finishTestCapture(Result.success(TestJpegFrame(jpegBytes)))
                else {
                    pending.still = image.timestamp to jpegBytes
                    finishPairedStarJpeg(pending)
                }
                return
            }
            notifyCaptureStage(CameraCaptureStage.SAVING)
            val fileName = saveJpegToGallery(
                jpegBytes,
                requestedCaptureFileName,
                requestedCaptureRelativeDirectory
            )
            reportStatus("capture saved: $fileName")
            finishCapture(Result.success(fileName))
        } catch (exception: Exception) {
            finishActiveJpegCaptureWithError(
                IllegalStateException(
                    exception.message ?: "Не удалось обработать JPEG",
                    exception
                )
            )
        } finally {
            image.close()
        }
    }

    private fun saveJpegToGallery(
        jpegBytes: ByteArray,
        requestedFileName: String?,
        relativeDirectory: String?
    ): String = withCapturedJpegStorageErrors {
        val fileName = requestedFileName ?: "AstroPhoto_${
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        }.jpg"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    galleryRelativePath(relativeDirectory)
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val imageUri = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: error("Галерея не предоставила место для файла")

            writePendingCapturedJpeg(
                bytes = jpegBytes,
                openOutput = { resolver.openOutputStream(imageUri) },
                publish = {
                    resolver.update(imageUri, ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }, null, null)
                },
                discard = { resolver.delete(imageUri, null, null) }
            )
        } else {
            return@withCapturedJpegStorageErrors saveLegacyJpeg(jpegBytes, fileName, relativeDirectory)
        }

        fileName
    }

    private fun galleryRelativePath(relativeDirectory: String?): String =
        "${Environment.DIRECTORY_PICTURES}/${relativeDirectory ?: "AstroPhoto"}"

    @Suppress("DEPRECATION")
    private fun saveLegacyJpeg(
        jpegBytes: ByteArray,
        fileName: String,
        relativeDirectory: String?
    ): String {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            error("Нет разрешения на сохранение фото")
        }

        val picturesDirectory = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val astroPhotoDirectory = File(
            picturesDirectory,
            relativeDirectory ?: "AstroPhoto"
        )
        if (!astroPhotoDirectory.exists() && !astroPhotoDirectory.mkdirs()) {
            error("Не удалось создать папку Pictures/AstroPhoto")
        }

        val photoFile = writeLegacyCapturedJpeg(jpegBytes, File(astroPhotoDirectory, fileName))
        runCatching {
            MediaScannerConnection.scanFile(
                context, arrayOf(photoFile.absolutePath), arrayOf("image/jpeg"), null
            )
        }.onFailure { Log.w("AstroPhotoCapture", "JPEG saved but media scan request failed", it) }
        return photoFile.name
    }

    @Synchronized
    private fun finishCapture(result: Result<String>) {
        if (!captureInProgress) return
        captureInProgress = false
        activeCaptureType = null
        resumePreviewAfterExtendedCapture()
        val callback = captureResultCallback
        captureResultCallback = null
        captureStageCallback = null
        requestedCaptureFileName = null
        requestedCaptureRelativeDirectory = null
        mainHandler.post { callback?.invoke(result) }
    }

    @Synchronized
    private fun finishTestCapture(result: Result<TestJpegFrame>) {
        if (!captureInProgress || activeCaptureType != CaptureType.TEST_JPEG) return
        captureInProgress = false
        activeCaptureType = null
        pendingStarJpeg?.timeout?.let { backgroundHandler?.removeCallbacks(it) }
        pendingStarJpeg = null
        resumePreviewAfterExtendedCapture()
        val callback = testShotResultCallback
        testShotResultCallback = null
        captureStageCallback = null
        requestedCaptureFileName = null
        requestedCaptureRelativeDirectory = null
        mainHandler.post { callback?.invoke(result) }
    }

    private fun finishActiveJpegCaptureWithError(error: Throwable) {
        if (activeCaptureType == CaptureType.TEST_JPEG) {
            finishTestCapture(Result.failure(error))
        } else {
            finishCapture(Result.failure(error))
        }
    }

    private fun notifyCaptureStage(stage: CameraCaptureStage) {
        val callback = captureStageCallback ?: return
        mainHandler.post { callback(stage) }
    }

    private fun calculateJpegOrientation(): Int {
        val displayRotation = display?.rotation ?: Surface.ROTATION_0
        val displayDegrees = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return (sensorOrientation - displayDegrees + 360) % 360
    }

    private fun choosePreviewSize(sizes: Array<Size>?): Size? {
        if (sizes.isNullOrEmpty()) return null
        val reasonableSizes = sizes.filter { it.width <= 1920 && it.height <= 1080 }
        return (reasonableSizes.ifEmpty { sizes.toList() })
            .maxByOrNull { it.width.toLong() * it.height }
    }

    private fun configureTransform(viewWidth: Int, viewHeight: Int, size: Size) {
        if (viewWidth == 0 || viewHeight == 0) return
        val rotation = display?.rotation ?: Surface.ROTATION_0
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()

        if (useFinderTransform) {
            // TextureView already applies sensor orientation, then stretches that buffer to its bounds.
            val naturalWidth = if (sensorOrientation % 180 == 0) size.width else size.height
            val naturalHeight = if (sensorOrientation % 180 == 0) size.height else size.width
            val turned = rotation % 2 != 0
            val scale = maxOf(viewWidth.toFloat() / (if (turned) naturalHeight else naturalWidth),
                viewHeight.toFloat() / (if (turned) naturalWidth else naturalHeight))
            matrix.setScale(naturalWidth * scale / viewWidth, naturalHeight * scale / viewHeight, centerX, centerY)
            matrix.postRotate(-90f * rotation, centerX, centerY)
            setTransform(matrix)
            finderDisplayRotation = rotation
            return
        }

        when (rotation) {
            Surface.ROTATION_90, Surface.ROTATION_270 -> {
                val bufferRect = RectF(
                    0f,
                    0f,
                    size.height.toFloat(),
                    size.width.toFloat()
                )
                bufferRect.offset(
                    centerX - bufferRect.centerX(),
                    centerY - bufferRect.centerY()
                )
                matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
                val scale = maxOf(
                    viewHeight.toFloat() / size.height,
                    viewWidth.toFloat() / size.width
                )
                matrix.postScale(scale, scale, centerX, centerY)
                matrix.postRotate(90f * (rotation - 2), centerX, centerY)
            }

            Surface.ROTATION_180 -> matrix.postRotate(180f, centerX, centerY)
        }

        setTransform(matrix)
    }

    private fun startBackgroundThread() {
        if (backgroundThread != null) return
        backgroundThread = HandlerThread("AstroPhotoCamera").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    private fun stopBackgroundThread() {
        val thread = backgroundThread ?: return
        thread.quitSafely()
        backgroundThread = null
        backgroundHandler = null
    }

    private fun closeCamera(failure: String? = null) {
        openingCamera = false
        previewStarted = false
        if (finderFrameDisplayed) mainHandler.post { if (!finderFrameDisplayed) onFinderFrame?.invoke(null) }
        finderFrameDisplayed = false
        finderFrame = FinderFrame(null)
        headlessPreviewFrameReceived = false
        previewPausedForExtendedCapture = false
        exposureAnalyzer.stop()
        backgroundHandler?.removeCallbacks(previewUpdateRunnable)
        clearTapFocusState()
        if (activeCaptureType == CaptureType.TEST_JPEG) {
            finishTestCapture(
                Result.failure(IllegalStateException(failure ?: "Пробный кадр остановлен"))
            )
        } else {
            finishCapture(Result.failure(IllegalStateException(failure ?: "Съёмка остановлена")))
        }
        captureSession?.close()
        captureSession = null
        previewRequestBuilder = null
        cameraDevice?.close()
        cameraDevice = null
        imageReader?.close()
        imageReader = null
        cameraCharacteristics = null
        previewSurface?.release()
        previewSurface = null
    }

    private fun reportError(message: String) {
        Log.e("AstroPhotoCamera", message)
        CameraDiagnosticEventStore.record(context.applicationContext, "camera", message)
        mainHandler.post { onCameraError(message) }
    }

    private fun reportStatus(message: String) {
        Log.d("AstroPhotoCamera", message)
        mainHandler.post { onCameraStatus(message) }
    }

    private fun cameraErrorName(error: Int): String = when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "камера уже используется"
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "открыто слишком много камер"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "камера отключена системой"
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "ошибка устройства камеры"
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "ошибка службы камеры"
        else -> "код $error"
    }
}

private fun Rect.toCameraSensorRect(): CameraSensorRect =
    CameraSensorRect(left, top, right, bottom)

private fun Context.findActivity(): ComponentActivity? {
    var currentContext = this
    while (currentContext is ContextWrapper) {
        if (currentContext is ComponentActivity) return currentContext
        currentContext = currentContext.baseContext
    }
    return currentContext as? ComponentActivity
}

private const val MAX_TAP_FOCUS_TOUCH_DURATION_MS = 500L
private const val TAP_FOCUS_TIMEOUT_MS = 4_000L
