package com.mattmacosko.realtimeaicam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mattmacosko.realtimeaicam.camera.DetectionPipeline
import com.mattmacosko.realtimeaicam.detection.DetectorConfig
import com.mattmacosko.realtimeaicam.detection.YoloDetector
import com.mattmacosko.realtimeaicam.ui.AppMode
import com.mattmacosko.realtimeaicam.ui.MainScreen

class MainActivity : ComponentActivity() {

    private lateinit var pipeline: DetectionPipeline

    private var hasCameraPermission by mutableStateOf(false)
    private var appMode by mutableStateOf(AppMode.Home)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasCameraPermission = granted
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Finish a model download the person said yes to that was cut off. Nothing new starts
        // here: a download only ever begins from a yes in Models.
        com.mattmacosko.realtimeaicam.narrator.ModelDownloader.resumeInterrupted(this)
        // Rating card: never during the first launch (RatePrompt).
        if (savedInstanceState == null) RatePrompt.noteLaunch(this) else RatePrompt.attach(this)
        // Your language: which translation packs are already on the phone (asks, never downloads).
        com.mattmacosko.realtimeaicam.translation.YourLanguage.choice.value =
            com.mattmacosko.realtimeaicam.translation.YourLanguage.code(this)
        com.mattmacosko.realtimeaicam.translation.YourLanguage.refresh()
        // The team's log (test builds only) and where live level steps are written.
        com.mattmacosko.realtimeaicam.team.TeamLog.init(this)
        com.mattmacosko.realtimeaicam.team.PhoneLevels.onStep = { step, ceiling, fps, heat, outlinerMs ->
            val (dir, to) = when (step) {
                is com.mattmacosko.realtimeaicam.team.PhoneLevelGovernor.Step.Down -> "down" to step.to
                is com.mattmacosko.realtimeaicam.team.PhoneLevelGovernor.Step.Up -> "up" to step.to
            }
            com.mattmacosko.realtimeaicam.team.TeamLog.log("event" to "phone_level_step", "dir" to dir, "level" to to.raw,
                "ceiling" to ceiling.raw, "spotter_fps" to Math.round(fps * 10) / 10.0, "thermal" to heat.name,
                "outliner_ms" to outlinerMs?.let { Math.round(it) })
        }
        // Test builds only: `-e userLanguage es` sets Your language.
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            // `-e phoneLevel quality|fast|basic` fixes the team's level; `-e phoneSelfTestAgain 1` measures again.
            intent.getStringExtra("phoneLevel")?.let {
                com.mattmacosko.realtimeaicam.team.PhoneLevels.forcedLevel = com.mattmacosko.realtimeaicam.team.PhoneLevel.fromRaw(it)
            }
            if (intent.getStringExtra("phoneSelfTestAgain") != null) com.mattmacosko.realtimeaicam.team.PhoneSelfTest.measureAgain = true
            intent.getStringExtra("userLanguage")?.let { com.mattmacosko.realtimeaicam.translation.YourLanguage.set(this, it) }
            // `-e readFrom fr` sets the Read pill's page language (translate mode).
            intent.getStringExtra("readFrom")?.let {
                getSharedPreferences("rtcam", MODE_PRIVATE).edit().putString("translateFrom", it).apply()
            }
        }
        enableEdgeToEdge()

        // iOS parity: status bar hidden, content edge-to-edge (UI_SPEC §0)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // Benchmark/debug overrides (defaults: gpu + fp32, see DetectorConfig):
        //   adb shell am start -n com.mattmacosko.realtimeaicam/.MainActivity \
        //     -e model fp16 -e backend cpu -e threads 8
        val defaults = DetectorConfig()
        val config = DetectorConfig(
            modelAsset = when (intent.getStringExtra("model")) {
                "fp16" -> YoloDetector.MODEL_ASSET_FP16
                "fp32" -> YoloDetector.MODEL_ASSET_FP32
                else -> defaults.modelAsset
            },
            backend = intent.getStringExtra("backend") ?: defaults.backend,
            numThreads = intent.getStringExtra("threads")?.toIntOrNull() ?: defaults.numThreads,
        )
        pipeline = DetectionPipeline(this, config)

        hasCameraPermission = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }

        openFromShortcut(intent)

        setContent {
            // The app's language (AppLang): Spanish or English, and it follows Your language live.
            val choice by com.mattmacosko.realtimeaicam.translation.YourLanguage.choice.collectAsState()
            val configuration = androidx.compose.ui.platform.LocalConfiguration.current
            val lang = remember(choice) { AppLang.code() }
            val localized = remember(lang, configuration) { AppLang.localized(this@MainActivity) }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides localized) {
            MainScreen(
                mode = appMode,
                onModeChange = { appMode = it },
                hasCameraPermission = hasCameraPermission,
                onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                pipeline = pipeline,
                versionLabel = versionLabel(),
            )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFromShortcut(intent)
    }

    /** Assistant, Gemini or a long-press shortcut asked for a screen (see ShortcutFeature). */
    private fun openFromShortcut(intent: Intent?) {
        val requested = ShortcutFeature.modeFor(intent?.getStringExtra(ShortcutFeature.EXTRA)) ?: return
        intent?.removeExtra(ShortcutFeature.EXTRA)
        appMode = requested
    }

    override fun onResume() {
        super.onResume()
        // The rating card shows over whichever screen is in front (ShareActivity takes it too).
        RatePrompt.attach(this)
    }

    override fun onStop() {
        super.onStop()
        // iOS parity: backgrounding fully resets to Home (UI_SPEC §9)
        appMode = AppMode.Home
    }

    override fun onDestroy() {
        super.onDestroy()
        pipeline.shutdown()
    }

    private fun versionLabel(): String {
        val pInfo = packageManager.getPackageInfo(packageName, 0)
        @Suppress("DEPRECATION")
        return "v${pInfo.versionName} (${pInfo.versionCode})"
    }
}
