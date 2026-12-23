package com.mattmacosko.realtimeaicam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.mattmacosko.realtimeaicam.detection.DetectorConfig
import com.mattmacosko.realtimeaicam.detection.LetterboxInfo
import com.mattmacosko.realtimeaicam.detection.ObjectTracker
import com.mattmacosko.realtimeaicam.detection.YoloDetector
import com.mattmacosko.realtimeaicam.detection.Detection
import com.mattmacosko.realtimeaicam.detection.DetectionSource
import com.mattmacosko.realtimeaicam.team.PhoneLevel
import com.mattmacosko.realtimeaicam.team.PhoneLevels
import com.mattmacosko.realtimeaicam.team.PhoneSelfTest
import com.mattmacosko.realtimeaicam.team.PhoneState
import com.mattmacosko.realtimeaicam.team.SpotterTeam
import com.mattmacosko.realtimeaicam.team.TeamLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Android counterpart of the iOS CameraViewModel frame flow:
 * CameraX ImageAnalysis (KEEP_ONLY_LATEST) -> upright RGB bitmap ->
 * 640x640 letterbox -> YoloDetector -> ObjectTracker -> StateFlow for Compose.
 * All inference runs on a single background executor, never the main thread.
 */
class DetectionPipeline(
    context: Context,
    private val config: DetectorConfig = DetectorConfig(),
) {

    companion object {
        private const val TAG = "DetectionPipeline"
        private const val FPS_WINDOW = 30
    }

    private val appContext = context.applicationContext

    private val _uiState = MutableStateFlow(DetectionUiState())
    val uiState: StateFlow<DetectionUiState> = _uiState.asStateFlow()

    // Never holds a 601 box past its last real hit (Matt 12/22), so the team and the voice never use a gone box.
    private val tracker = ObjectTracker(holdAfterLoss = false)
    private var detector: YoloDetector? = null

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null

    /** User-facing camera controls (iOS parity: torch, pinch zoom, confidence). */
    private val _torchOn = MutableStateFlow(false)
    val torchOn: StateFlow<Boolean> = _torchOn.asStateFlow()
    private val _zoomRatio = MutableStateFlow(1f)
    val zoomRatio: StateFlow<Float> = _zoomRatio.asStateFlow()

    /** Confidence slider value 0.0001..1.0 (iOS default 0.75). */
    val confidenceThreshold = MutableStateFlow(0.75f)

    /** "all" | "indoor" | "outdoor" — iOS filterMode with the same class sets. */
    val filterMode = MutableStateFlow("all")
    private val indoorAllowed: Set<String> by lazy { loadClassSet("indoor_classes.txt") + loadClassSet("both_classes.txt") }
    private val outdoorAllowed: Set<String> by lazy { loadClassSet("outdoor_classes.txt") + loadClassSet("both_classes.txt") }

    private fun loadClassSet(asset: String): Set<String> = try {
        appContext.assets.open(asset).bufferedReader().readLines()
            .map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    } catch (e: Exception) {
        emptySet()
    }

    private fun applyFilter(detections: List<com.mattmacosko.realtimeaicam.detection.Detection>) =
        when (filterMode.value) {
            "indoor" -> detections.filter { it.className in indoorAllowed }
            "outdoor" -> detections.filter { it.className in outdoorAllowed }
            else -> detections
        }

    /** Camera facing + lens state (iOS parity: flip + ultra-wide toggle). */
    private val _isFrontCamera = MutableStateFlow(false)
    val isFrontCamera: StateFlow<Boolean> = _isFrontCamera.asStateFlow()
    private val _hasUltraWide = MutableStateFlow(false)
    val hasUltraWide: StateFlow<Boolean> = _hasUltraWide.asStateFlow()
    private val _isUltraWide = MutableStateFlow(false)
    val isUltraWide: StateFlow<Boolean> = _isUltraWide.asStateFlow()

    /** 🗣️ speech announcements (iOS handleToggleSpeech). */
    val announcer = SpeechAnnouncer(appContext)

    // ---- The team (Matt 12/18) ----
    // The 601 runs exactly as before; the team (SpotterTeam) looks at a few frames a second beside it and asks the
    // vision model to name what the 601 has no name for. Its boxes are drawn and spoken with the 601's, but never
    // fed back into the 601's tracker.
    private val teamLock = Any()
    private var team: SpotterTeam? = null
    private var teamCheckedAt = 0L
    private var teamLevel: PhoneLevel? = null
    @Volatile private var spotterDetections: List<Detection> = emptyList()
    @Volatile private var teamDetections: List<Detection> = emptyList()
    private var fpsLoggedAt = 0L
    private var thermalReadAt = 0L
    @Volatile private var thermalNow = com.mattmacosko.realtimeaicam.team.Thermal.NOMINAL

    /** The phone's heat, read at most once a second (the system call is not free). */
    private fun thermal(): com.mattmacosko.realtimeaicam.team.Thermal {
        val now = SystemClock.elapsedRealtime()
        if (now - thermalReadAt >= 1000) { thermalReadAt = now; thermalNow = PhoneState.thermal(appContext) }
        return thermalNow
    }

    private fun currentTeam(): SpotterTeam? = synchronized(teamLock) { team }

    /** Object Detection is open: a team may be made. Cleared before stopTeam(), so a frame still in flight can't
     *  build a new team nobody stops (12/23 review). */
    @Volatile private var teamAllowed = false

    /**
     * Whether a vision model is on the phone, looked up on a background thread and cached (12/23 review: the lookup
     * can copy about 735 MB out of the APK the first time; on the camera thread that was an ANR). Null until known.
     */
    @Volatile private var modelOnPhone: Boolean? = null
    @Volatile private var modelCheckedAt = 0L
    private val modelChecking = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun refreshModelOnPhone(now: Long) {
        if (modelOnPhone != null && now - modelCheckedAt < 60_000) return
        if (!modelChecking.compareAndSet(false, true)) return
        Thread({
            try { modelOnPhone = SpotterTeam.modelOnPhone(appContext) } finally {
                modelCheckedAt = SystemClock.elapsedRealtime(); modelChecking.set(false)
            }
        }, "team-model-check").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /**
     * The team for this frame, made or let go as the vision model and object-name language allow (checked every
     * few seconds, not every frame). Null = spotter only, exactly as before.
     */
    private fun teamIfWanted(): SpotterTeam? {
        val now = SystemClock.elapsedRealtime()
        synchronized(teamLock) { if (now - teamCheckedAt < 3000) return team; teamCheckedAt = now }
        // How much the team does on this phone (PhoneLevels): the self-test's pick, stepped down live when hot or
        // slow. The self-test itself runs the first time Object Detection could use the team, not at app launch.
        if (!teamAllowed) return null
        refreshModelOnPhone(now)
        val available = modelOnPhone == true &&
            SpotterTeam.namesInEnglish(com.mattmacosko.realtimeaicam.translation.YourLanguage.active(appContext))
        if (available) PhoneSelfTest.startIfNeeded(appContext, config)
        val level = PhoneLevels.level
        val wanted = level != PhoneLevel.BASIC && available
        var old: SpotterTeam? = null
        val current: SpotterTeam?
        synchronized(teamLock) {
            if (level != teamLevel) { TeamLog.log("event" to "team_level", "level" to level.raw); teamLevel = level }
            if (wanted && team == null && teamAllowed) {
                team = SpotterTeam(appContext, ::thermal).also { it.onUpdate = ::teamUpdated }
            } else if (!wanted && team != null) {
                old = team
                team = null
            }
            current = team
        }
        old?.let {
            it.onUpdate = null
            it.stop()
            // Its boxes go now, so named things are no longer drawn or spoken.
            teamDetections = emptyList()
            _uiState.update { s -> s.copy(detections = spotterDetections) }
        }
        current?.setLevel(level)
        return current
    }

    /** Any thread: the team's boxes changed. */
    private fun teamUpdated(boxes: List<Detection>) {
        teamDetections = boxes
        _uiState.update { it.copy(detections = spotterDetections + boxes) }
    }

    private fun resetTeam() {
        currentTeam()?.reset()
        teamDetections = emptyList()
        spotterDetections = emptyList()
    }

    private fun stopTeam() {
        val old = synchronized(teamLock) { team.also { team = null; teamLevel = null } }
        old?.onUpdate = null
        old?.stop()
        teamDetections = emptyList()
        spotterDetections = emptyList()
    }

    private var boundLifecycleOwner: LifecycleOwner? = null
    private var boundPreviewView: PreviewView? = null

    /** iOS handleFlipCamera: stop speech, toggle front/rear, rebind, reset zoom. */
    fun flipCamera() {
        val owner = boundLifecycleOwner ?: return
        val view = boundPreviewView ?: return
        announcer.stop() // iOS stops all speech immediately on flip
        _isFrontCamera.value = !_isFrontCamera.value
        _isUltraWide.value = false
        tracker.reset()
        resetTeam()
        _uiState.update { it.copy(detections = emptyList()) }
        start(owner, view)
    }

    /**
     * iOS handleToggleCameraZoom (ultra-wide): implemented via sub-1.0 zoom on
     * devices whose logical camera exposes it; the button is hidden otherwise.
     */
    fun toggleUltraWide() {
        val cam = camera ?: return
        val minZoom = cam.cameraInfo.zoomState.value?.minZoomRatio ?: 1f
        if (minZoom >= 1f) return
        if (_isUltraWide.value) {
            setZoom(1f)
            _isUltraWide.value = false
        } else {
            setZoom(minZoom)
            _isUltraWide.value = true
        }
    }

    fun setTorch(on: Boolean) {
        camera?.cameraControl?.enableTorch(on)
        _torchOn.value = on
    }

    fun setZoom(ratio: Float) {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value
        val clamped = ratio.coerceIn(zs?.minZoomRatio ?: 1f, zs?.maxZoomRatio ?: 1f)
        cam.cameraControl.setZoomRatio(clamped)
        _zoomRatio.value = clamped
    }

    fun onPinch(scaleFactor: Float) {
        setZoom(_zoomRatio.value * scaleFactor)
    }

    // Reused per-frame scratch (single-threaded analyzer, so this is safe)
    private var letterboxBitmap: Bitmap? = null
    private var letterboxCanvas: Canvas? = null
    private val letterboxMatrix = Matrix()
    private val letterboxPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val frameTimestamps = ArrayDeque<Long>()

    /** Loads the detector if it isn't in memory (it is released while other AI screens run). */
    private fun loadModel() {
        // Load the model off the main thread; surface a friendly error if missing.
        analysisExecutor.execute {
            if (detector != null) return@execute
            try {
                val d = YoloDetector.create(appContext, config)
                detector = d
                _uiState.update {
                    it.copy(
                        modelError = null,
                        outputShape = "${d.outputShapeString} ${d.backendDescription}",
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Model load failed", e)
                _uiState.update { it.copy(modelError = e.message ?: com.mattmacosko.realtimeaicam.AppLang.str(com.mattmacosko.realtimeaicam.R.string.e_model_not_loaded)) }
            }
        }
    }

    /** Binds preview + analysis to [lifecycleOwner], rendering into [previewView]. */
    fun start(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        teamAllowed = true
        loadModel()
        prepareNames()
        _zoomRatio.value = 1f
        _torchOn.value = false
        boundLifecycleOwner = lifecycleOwner
        boundPreviewView = previewView
        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider

            // Same 4:3 aspect for preview and analysis so FILL_CENTER crops match.
            val resolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(
                    AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
                )
                .build()

            previewView.scaleType = PreviewView.ScaleType.FILL_CENTER

            val preview = Preview.Builder()
                .setResolutionSelector(resolutionSelector)
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also { it.setAnalyzer(analysisExecutor, ::analyze) }

            try {
                provider.unbindAll()
                val selector =
                    if (_isFrontCamera.value) CameraSelector.DEFAULT_FRONT_CAMERA
                    else CameraSelector.DEFAULT_BACK_CAMERA
                camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    analysis,
                )
                _hasUltraWide.value =
                    !_isFrontCamera.value &&
                        (camera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1f) < 1f
                // Restore control state after (re)bind
                if (_torchOn.value) camera?.cameraControl?.enableTorch(true)
                if (_zoomRatio.value != 1f) setZoom(_zoomRatio.value)
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    /**
     * Your language (2026-11-04): object names are said in it. The English list is translated
     * once per language (after its pack was downloaded on the person's tap), saved to a file,
     * and read from the file every time after that. English, or no pack yet: English names.
     */
    private fun prepareNames() {
        Thread({
            // Right after launch Google may not have said yet which packs are on the phone.
            com.mattmacosko.realtimeaicam.translation.YourLanguage.awaitPacksKnown()
            val lang = announcer.outputLanguage()
            if (lang == "en") { announcer.nameFor = null; announcer.namesLanguage = "en"; return@Thread }
            if (announcer.namesLanguage == lang && announcer.nameFor != null) return@Thread
            try {
                val labels = appContext.assets.open(YoloDetector.LABELS_ASSET).bufferedReader()
                    .readLines().map { it.trim() }.filter { it.isNotEmpty() }
                val t0 = android.os.SystemClock.elapsedRealtime()
                val names = com.mattmacosko.realtimeaicam.translation.ObjectLabelTranslations.loadOrBuild(
                    appContext.filesDir, lang, labels,
                ) { com.mattmacosko.realtimeaicam.translation.YourLanguage.translateBlocking(it, "en", lang) }
                if (names == null) { Log.w(TAG, "object names in $lang not ready; English for now"); return@Thread }
                val map = HashMap<String, String>(labels.size * 2)
                labels.forEachIndexed { i, l -> map[l] = names[i] }
                announcer.namesLanguage = lang
                announcer.nameFor = { map[it] }
                Log.i(TAG, "object names in $lang: ${map.size} in ${android.os.SystemClock.elapsedRealtime() - t0} ms " +
                    "(mouse=${map["Mouse"]}, computer mouse=${map["Computer mouse"]}, glasses=${map["Glasses"]}, coffee cup=${map["Coffee cup"]}, mug=${map["Mug"]})")
            } catch (t: Throwable) {
                Log.w(TAG, "object names in $lang failed", t)
            }
        }, "object-names").start()
    }

    fun stop() {
        setTorch(false)
        announcer.stop()
        cameraProvider?.unbindAll()
        cameraProvider = null
        camera = null
        boundLifecycleOwner = null
        boundPreviewView = null
        _zoomRatio.value = 1f
        _isFrontCamera.value = false
        _isUltraWide.value = false
        tracker.reset()
        teamAllowed = false
        stopTeam()
        _uiState.update { it.copy(detections = emptyList()) }
    }

    /** Give the detector's memory back while another AI screen is open; start() reloads it. */
    fun releaseModel() {
        analysisExecutor.execute {
            detector?.close()
            detector = null
        }
    }

    fun shutdown() {
        stop()
        announcer.shutdown()
        analysisExecutor.execute {
            detector?.close()
            detector = null
        }
        analysisExecutor.shutdown()
    }

    // ---- Frame path (runs on analysisExecutor) ----

    private fun analyze(image: ImageProxy) {
        image.use {
            val detector = detector ?: return
            // The phone self-test is timing the 601 on its photo for a moment: skip this frame so it times the
            // phone, not the phone shared with the camera (12/23 review).
            if (PhoneSelfTest.timingSpotter) return
            val rotation = image.imageInfo.rotationDegrees

            // RGBA_8888 output format -> toBitmap() is a cheap buffer copy.
            // Rotation is folded into the letterbox matrix draw, so no
            // intermediate rotated bitmap is allocated per frame.
            val bitmap = image.toBitmap()

            val letterbox = letterboxInto(
                bitmap,
                rotation,
                mirror = _isFrontCamera.value, // PreviewView mirrors front camera
                detector.inputWidth,
                detector.inputHeight,
            )

            val t0 = SystemClock.elapsedRealtime()
            val raw = applyFilter(
                detector.detect(letterboxBitmap!!, letterbox, confidenceThreshold.value)
            )
            val inferenceMs = SystemClock.elapsedRealtime() - t0

            val smoothed = tracker.update(raw)
            spotterDetections = smoothed

            // The team takes a frame only when its next check is due; it never waits on, or holds up, the 601.
            val team = teamIfWanted()
            detector.collectWeak = team != null
            team?.setSpotter(smoothed)
            team?.offer(bitmap, rotation, _isFrontCamera.value, detector.lastWeakBoxes)
            val teamBoxes = teamDetections
            // Named unknowns are announced like 601 objects (same per-name cooldown and order rules).
            announcer.announce(smoothed + teamBoxes.filter { it.source == DetectionSource.DESCRIBER })

            val now = SystemClock.elapsedRealtime()
            frameTimestamps.addLast(now)
            while (frameTimestamps.size > FPS_WINDOW) frameTimestamps.removeFirst()
            val fps = if (frameTimestamps.size >= 2) {
                val spanSec = (frameTimestamps.last() - frameTimestamps.first()) / 1000f
                if (spanSec > 0f) (frameTimestamps.size - 1) / spanSec else 0f
            } else 0f

            // The phone level's live watch: the rate the 601 keeps up with, the heat, and at QUALITY the
            // outliner's own time a frame (a phone that can't keep up with it drops to FAST).
            val heat = thermal()
            if (frameTimestamps.size >= 2) PhoneLevels.feed(fps.toDouble(), heat, now / 1000.0, team?.outlinerMs)
            if (TeamLog.enabled && now - fpsLoggedAt >= 2000) {
                fpsLoggedAt = now
                TeamLog.log("event" to "fps", "spotter_fps" to Math.round(fps * 10) / 10.0, "team" to (team != null),
                    "boxes" to smoothed.size, "team_boxes" to teamBoxes.size, "thermal" to heat.name)
            }

            _uiState.update {
                it.copy(
                    detections = smoothed + teamBoxes,
                    fps = fps,
                    inferenceMs = inferenceMs,
                    frameWidth = letterbox.srcWidth,
                    frameHeight = letterbox.srcHeight,
                )
            }
        }
    }

    /**
     * Rotates [src] upright by [rotationDegrees] and scales it into a
     * black-padded square model input (aspect preserved) in a single matrix
     * draw, reusing one bitmap. Returns the letterbox transform for coordinate
     * mapping; srcWidth/srcHeight are the UPRIGHT (rotated) frame dimensions.
     */
    private fun letterboxInto(
        src: Bitmap,
        rotationDegrees: Int,
        mirror: Boolean,
        dstW: Int,
        dstH: Int,
    ): LetterboxInfo {
        var target = letterboxBitmap
        if (target == null || target.width != dstW || target.height != dstH) {
            target = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            letterboxBitmap = target
            letterboxCanvas = Canvas(target)
        }
        val canvas = letterboxCanvas!!
        canvas.drawColor(Color.BLACK)

        // One shared geometry with the team (FrameGeometry): rotate around the centre, mirror the upright frame
        // for the front camera, scale to fit, centre. Padding falls out symmetric.
        val (matrix, scale, pad) = com.mattmacosko.realtimeaicam.team.FrameGeometry.letterbox(
            src.width, src.height, rotationDegrees, mirror, dstW, dstH)
        val (uprightW, uprightH) = com.mattmacosko.realtimeaicam.team.FrameGeometry.uprightSize(src.width, src.height, rotationDegrees)
        val padX = pad.first
        val padY = pad.second
        canvas.drawBitmap(src, matrix, letterboxPaint)

        return LetterboxInfo(
            scale = scale,
            padX = padX,
            padY = padY,
            srcWidth = uprightW,
            srcHeight = uprightH,
        )
    }
}
