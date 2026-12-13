package com.mattmacosko.realtimeaicam

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import com.mattmacosko.realtimeaicam.ui.SharedImageModel
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.mattmacosko.realtimeaicam.ui.AppVoice
import com.mattmacosko.realtimeaicam.ui.ShareCopy
import com.mattmacosko.realtimeaicam.ui.SharedImageScreen
import com.mattmacosko.realtimeaicam.ui.SharedPhoto
import com.mattmacosko.realtimeaicam.ui.copySharedImage
import com.mattmacosko.realtimeaicam.ui.deleteShareFiles
import com.mattmacosko.realtimeaicam.ui.deleteStaleShareFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Share menu's way in: a picture from Photos, WhatsApp, Chrome... opens here, on top of the
 * app it came from, so Back returns there. Kept apart from MainActivity (the launcher's
 * camera screens) so a share never stacks a second copy of the whole app inside the sending
 * app, never asks for the camera, and never resets to Home when put away.
 */
class ShareActivity : ComponentActivity() {

    private var shared by mutableStateOf<SharedPhoto?>(null)
    private val model: SharedImageModel by viewModels()
    private var shareJob: Job? = null
    /** The newest share asked for: an older copy that finishes late is thrown away. */
    private var newestShareId = 0L
    /** The share being copied in right now, saved so a recreation mid-copy can pick it up. */
    private var pendingUri: String? = null

    private fun isImageShare(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Your language, as MainActivity sets it (the app may be starting here).
        com.mattmacosko.realtimeaicam.translation.YourLanguage.choice.value =
            com.mattmacosko.realtimeaicam.translation.YourLanguage.code(this)
        com.mattmacosko.realtimeaicam.translation.YourLanguage.refresh()
        enableEdgeToEdge()
        // Portrait, like every screen but Object Detection (MainScreen).
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // A fold, dark mode, font size or process death recreates this screen: same picture.
        val restored = savedInstanceState?.getString(KEY_PATH)?.let(::File)?.takeIf { it.isFile }
        // A newer share was still being copied in when the screen went away: if this is that
        // share's intent, open it rather than going back to the older picture.
        val pending = savedInstanceState?.getString(KEY_PENDING_URI)
        val newerShare = pending != null && isImageShare(intent) && sharedUri(intent)?.toString() == pending
        if (restored != null) {
            newestShareId = savedInstanceState.getLong(KEY_ID)
            shared = SharedPhoto(restored, newestShareId)
        }
        // The old picture stays up until the newer one is in, then its files go.
        if (restored == null || newerShare) openFromShare(intent)

        setContent {
            val choice by com.mattmacosko.realtimeaicam.translation.YourLanguage.choice.collectAsState()
            val configuration = androidx.compose.ui.platform.LocalConfiguration.current
            val lang = remember(choice) { AppLang.code() }
            val localized = remember(lang, configuration) { AppLang.localized(this@ShareActivity) }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides localized) {
                val photo = shared
                if (photo != null) {
                    // A new share starts the screen over with the new picture.
                    key(photo.id) { SharedImageScreen(photo, model, onBack = { finish() }) }
                } else {
                    // The picture is still being copied in (a moment on a cold start).
                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.f_wt_looking_shown), color = Color.White, fontSize = 18.sp)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFromShare(intent)
    }

    override fun onResume() {
        super.onResume()
        RatePrompt.attach(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        shared?.let {
            outState.putString(KEY_PATH, it.file.path)
            outState.putLong(KEY_ID, it.id)
        }
        pendingUri?.let { outState.putString(KEY_PENDING_URI, it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Leaving for good (Back): the copied picture goes too.
        if (isFinishing) shared?.let {
            Log.i(TAG, "closing share ${it.id}: its files go")
            deleteShareFiles(applicationContext, it.id)
        }
    }

    /**
     * Copies the shared picture in now (the sender's permission to read it ends with this
     * intent). One copy at a time: a newer share cancels the older one, and only the newest
     * result is shown; the old picture's files are removed once the new one is in.
     */
    private fun openFromShare(intent: Intent?) {
        if (!isImageShare(intent)) {
            if (shared == null) finish()
            return
        }
        val uri = sharedUri(intent!!)
        if (uri == null || !isOutsideContent(uri)) {
            Log.w(TAG, "share ignored: no usable picture ($uri)")
            sayAndMaybeClose(AppLang.str(R.string.h_share_open_failed))
            return
        }
        val id = android.os.SystemClock.elapsedRealtimeNanos()
        newestShareId = id
        shareJob?.cancel()
        pendingUri = uri.toString()
        val app = applicationContext
        shareJob = lifecycleScope.launch {
            var accepted = false
            try {
                val result = withContext(Dispatchers.IO) { copySharedImage(app, uri, id) }
                if (id != newestShareId) return@launch
                when (result) {
                    is ShareCopy.Ok -> {
                        accepted = true
                        val old = shared
                        shared = SharedPhoto(result.file, id)
                        old?.let { deleteShareFiles(app, it.id) }
                        // Left behind by a share the system closed without Back (a day is
                        // long past any screen still showing it).
                        withContext(Dispatchers.IO) { deleteStaleShareFiles(app) }
                    }
                    ShareCopy.TooBig -> sayAndMaybeClose(AppLang.str(R.string.h_share_too_big))
                    ShareCopy.Failed -> sayAndMaybeClose(AppLang.str(R.string.h_share_open_failed))
                }
            } finally {
                if (id == newestShareId) pendingUri = null
                // Cancelled by a newer share, beaten by one, or failed: its copy goes.
                if (!accepted) deleteShareFiles(app, id)
            }
        }
    }

    /** Says why a share didn't open; with no picture already on screen, goes back to the sender. */
    private fun sayAndMaybeClose(line: String) {
        AppVoice.get(this).speak(line)
        if (shared == null) finish()
    }

    /**
     * Only a content URI from another app: never a file path, and never one of this app's own
     * providers, however the authority is written ("0@authority" carries a user id), so a share
     * can never make the app show its own private files.
     */
    private fun isOutsideContent(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority?.substringAfterLast('@')?.takeIf { it.isNotBlank() } ?: return false
        val owner = try {
            if (Build.VERSION.SDK_INT >= 33) {
                packageManager.resolveContentProvider(authority, android.content.pm.PackageManager.ComponentInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION") packageManager.resolveContentProvider(authority, 0)
            }?.packageName
        } catch (t: Throwable) {
            null
        }
        return owner != packageName && !authority.startsWith(packageName)
    }

    private fun sharedUri(intent: Intent): Uri? {
        val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
        // Some apps only put the picture in the clip data.
        return stream ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
    }

    companion object {
        private const val TAG = "SharedImage"
        private const val KEY_PATH = "sharedPath"
        private const val KEY_ID = "sharedId"
        private const val KEY_PENDING_URI = "pendingUri"
    }
}
