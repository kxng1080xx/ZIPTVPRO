package com.ziptv.app.android

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.lifecycle.lifecycleScope
import com.ziptv.app.App
import com.ziptv.app.CrashLog
import com.ziptv.app.AppModel
import com.ziptv.app.DeviceClass
import kotlinx.coroutines.launch
import com.ziptv.app.Platform
import com.ziptv.app.VideoPlayer

class MainActivity : ComponentActivity() {
    private lateinit var model: AppModel
    private var awaitingNotificationAnswer = false
    private val NOTIFY_REQUEST = 33

    @Deprecated("Activity API; ComponentActivity's result APIs need a registered launcher")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != NOTIFY_REQUEST) return
        awaitingNotificationAnswer = false
        // Allowed (or not): start now. force = re-post if it's already running, so a notification
        // dropped before Allow appears now.
        TvAccessService.startIfTvActive(this, 15uL * 60uL, force = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Cast discovery (SSDP) and the phone remote's "which TVs are here" need multicast/broadcast; held while the app runs.
        (applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createMulticastLock("ziptv-cast").apply { setReferenceCounted(false); runCatching { acquire() } }
        // Full-screen app: draw edge to edge (incl. the camera cut-out area; the UI pads for it)
        // and keep the system bars hidden. Swiping from an edge shows them briefly.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
        model = AppModel(AndroidPlatform(this), lifecycleScope)
        recordNativeCrash()
        model.start()
        // A TV browser on the /tv page (or a cast receiver) is using us: put up the ongoing
        // "ZIPTV is on your TV" notification so it keeps working with the phone locked.
        TvAccessService.lan = model.lan
        lifecycleScope.launch {
            var asked = false
            while (true) {
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && model.lan.idleSecs() <= 60uL) {
                    if (!asked && android.os.Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        // Ask first and start once answered (onRequestPermissionsResult): a notification posted
                        // before Allow is dropped, and Android doesn't show it again after.
                        asked = true; awaitingNotificationAnswer = true
                        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), NOTIFY_REQUEST)
                    }
                    if (!awaitingNotificationAnswer) TvAccessService.startIfTvActive(this@MainActivity)
                }
                kotlinx.coroutines.delay(5_000)
            }
        }
        setContent { App(model) }
        // Android 12+: leaving the app while anything plays (Home, swipe up, app switch) goes straight
        // into the PiP window, from fullscreen, the Live preview or the mini player alike.
        if (android.os.Build.VERSION.SDK_INT >= 31 && model.platform.device != DeviceClass.Tv) lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { model.nowPlaying != null }.collect { playing ->
                runCatching {
                    setPictureInPictureParams(android.app.PictureInPictureParams.Builder()
                        .setAspectRatio(android.util.Rational(16, 9)).setAutoEnterEnabled(playing).setSeamlessResizeEnabled(true).build())
                }
            }
        }
    }

    /** A native crash (libVLC, Rust core) or a freeze kills the app without a Kotlin exception: Android 11+ keeps
     *  why the last run ended, so save it as the crash report. */
    private fun recordNativeCrash() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val info = am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return
            val prefs = getPreferences(Context.MODE_PRIVATE)
            if (info.timestamp <= prefs.getLong("exit_seen", 0)) return
            prefs.edit().putLong("exit_seen", info.timestamp).apply()
            val what = when (info.reason) {
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
                android.app.ApplicationExitInfo.REASON_ANR -> "Not responding (ANR)"
                else -> return
            }
            // ANR traces are text; a native tombstone is protobuf, so keep its readable runs (frames, libraries, abort message).
            val trace = info.traceInputStream?.use { it.readBytes() }?.let { b ->
                if (info.reason == android.app.ApplicationExitInfo.REASON_ANR) String(b)
                else Regex("[\\x20-\\x7E]{6,}").findAll(String(b, Charsets.ISO_8859_1)).joinToString("\n") { it.value }
            }.orEmpty()
            CrashLog.write("$what at ${java.util.Date(info.timestamp)}: ${info.description.orEmpty()}\n$trace")
        }
    }

    private fun hideSystemBars() {
        val c = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
    }

    // The system re-shows bars after dialogs, the keyboard, returning from another app…
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // Android 8-11: Home while anything plays -> PiP (like YouTube) instead of stopping (12+ auto-enters, above).
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT < 31 && model.nowPlaying != null) model.platform.enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        model.inSystemPip = isInPictureInPictureMode
        if (isInPictureInPictureMode) model.fullscreen = true
    }

    override fun onStart() {
        super.onStart()
        model.remoteHost?.start()
    }

    /** Connected to a TV: the phone's volume buttons are the TV's. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val by = when (event.keyCode) { android.view.KeyEvent.KEYCODE_VOLUME_UP -> 5; android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> -5; else -> 0 }
        val now = model.remote.now
        if (by == 0 || !model.remote.on || now == null || now.state !in setOf("playing", "paused") || model.nowPlaying != null) return super.dispatchKeyEvent(event)
        if (event.action == android.view.KeyEvent.ACTION_DOWN) model.remote.volume(now.volume + by)
        return true
    }

    override fun onStop() {
        model.remoteHost?.stop()
        // Leaving the app with a TV used in the last 15 min: keep serving it in the background.
        if (!isChangingConfigurations) TvAccessService.startIfTvActive(this, 15uL * 60uL)
        super.onStop()
        // PiP keeps playing; a real background (home without PiP, app switch) stops.
        if (!isChangingConfigurations && !(android.os.Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)) model.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        model.player.release()
    }
}

/**
 * TV = the system says so, OR the device has the TV feature, OR it has no
 * touchscreen at all (projectors, Android boxes, sticks). Decided once.
 */
fun detectDevice(ctx: Context): DeviceClass {
    val ui = ctx.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
    val pm = ctx.packageManager
    // Testing the TV layout on a touch device (WSA, a phone): adb shell am start ... --ez ziptv_tv true
    // (or --ez ziptv_tv false: the phone layout on a TV emulator)
    val asked = (ctx as? android.app.Activity)?.intent
    if (asked?.hasExtra("ziptv_tv") == true) return if (asked.getBooleanExtra("ziptv_tv", false)) DeviceClass.Tv else DeviceClass.Touch
    val tv = ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    return if (tv) DeviceClass.Tv else DeviceClass.Touch
}

class AndroidPlatform(private val activity: ComponentActivity) : Platform {
    override val device = detectDevice(activity)
    override val cloudPlatform = "apk"
    /** The panel's best mode: TV boxes draw their UI at 1080p on a 4K TV, but list the 4K mode. */
    @Suppress("DEPRECATION")
    override val screen4k: Boolean by lazy {
        runCatching { activity.windowManager.defaultDisplay.supportedModes.any { maxOf(it.physicalWidth, it.physicalHeight) >= 3840 } }.getOrDefault(false)
    }
    override val caps: com.ziptv.sources.DeviceCaps by lazy {
        runCatching { detectCaps() }.getOrDefault(com.ziptv.sources.DeviceCaps(screen4k = screen4k, hevc10 = false, av1 = false, hi10p = false))
    }

    override val deviceInfo: String by lazy { runCatching { describeDevice() }.getOrElse { "device info failed: $it" }.also { android.util.Log.i("ZIPTV", it) } }

    @Suppress("DEPRECATION")
    private fun describeDevice(): String {
        val v = android.os.Build.VERSION.SDK_INT
        val b = StringBuilder()
        val mem = android.app.ActivityManager.MemoryInfo().also {
            (activity.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it)
        }
        b.append("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (${android.os.Build.DEVICE}, ${android.os.Build.HARDWARE})")
            .append(" \u00b7 Android ${android.os.Build.VERSION.RELEASE} (API $v) \u00b7 RAM ${mem.totalMem shr 20} MB\n")
        val d = activity.windowManager.defaultDisplay
        val m = d.mode
        b.append("Screen: now ${m.physicalWidth}x${m.physicalHeight}@${"%.0f".format(m.refreshRate)}; modes ")
            .append(d.supportedModes.map { "${it.physicalWidth}x${it.physicalHeight}@${"%.0f".format(it.refreshRate)}" }.distinct().joinToString(" "))
            .append(" \u00b7 UI density ${activity.resources.displayMetrics.densityDpi}\n")
        if (v >= 24) b.append("HDR: ").append(d.hdrCapabilities?.supportedHdrTypes?.joinToString(" ") { when (it) {
            1 -> "DolbyVision"; 2 -> "HDR10"; 3 -> "HLG"; 4 -> "HDR10+"; else -> "type$it" } }?.ifEmpty { null } ?: "none").append('\n')
        // Hardware video decoders and what matters for 4K: HEVC Main10, Dolby Vision profiles, size limit.
        val codecs = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.filter { c ->
            !c.isEncoder && (if (v >= 29) c.isHardwareAccelerated else !c.name.startsWith("OMX.google.", true) && !c.name.startsWith("c2.android.", true))
        }
        b.append("Decoders:\n")
        for (c in codecs) for (t in c.supportedTypes.filter { it.startsWith("video/") }) {
            val cap = runCatching { c.getCapabilitiesForType(t) }.getOrNull() ?: continue
            val extra = when (t.lowercase()) {
                "video/hevc" -> if (cap.profileLevels.any { it.profile == android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 }) " Main10" else " 8-bit only"
                "video/dolby-vision" -> " profiles " + cap.profileLevels.map { Integer.numberOfTrailingZeros(it.profile) }.distinct().sorted().joinToString(",")
                else -> ""
            }
            val size = cap.videoCapabilities?.let { "${it.supportedWidths.upper}x${it.supportedHeights.upper}" }.orEmpty()
            b.append("  $t $size$extra (${c.name})\n")
        }
        // What the TV/receiver takes as a bitstream (passthrough): TrueHD/DTS films fail or go silent without it.
        if (v >= 23) {
            val names = mapOf(5 to "AC3", 6 to "EAC3", 7 to "DTS", 8 to "DTS-HD", 14 to "TrueHD", 17 to "AC4", 18 to "EAC3-JOC(Atmos)")
            val am = activity.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).forEach { o ->
                val enc = o.encodings.toList().mapNotNull { names[it] }.distinct()
                b.append("Audio out: ${o.productName} type ${o.type}: ${enc.ifEmpty { listOf("PCM only") }.joinToString(",")}\n")
            }
        }
        return b.toString().trimEnd()
    }

    /** HDR types the screen takes + hardware decoders (libVLC uses MediaCodec; software 4K/10-bit stutters on TV boxes). */
    @Suppress("DEPRECATION")
    private fun detectCaps(): com.ziptv.sources.DeviceCaps {
        val hdr = if (android.os.Build.VERSION.SDK_INT < 24) emptySet() else activity.windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes?.toSet().orEmpty()
        val hw = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.filter { c ->
            !c.isEncoder && if (android.os.Build.VERSION.SDK_INT >= 29) c.isHardwareAccelerated
            else !c.name.startsWith("OMX.google.", true) && !c.name.startsWith("c2.android.", true)
        }
        fun has(mime: String, profile: Int? = null) = hw.any { c ->
            c.supportedTypes.any { it.equals(mime, true) } && (profile == null ||
                runCatching { c.getCapabilitiesForType(mime).profileLevels.any { it.profile == profile } }.getOrDefault(false))
        }
        val dvDecoder = has("video/dolby-vision")
        return com.ziptv.sources.DeviceCaps(
            screen4k = screen4k,
            hdr10 = android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 in hdr,
            hdr10Plus = android.view.Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in hdr,
            hlg = android.view.Display.HdrCapabilities.HDR_TYPE_HLG in hdr,
            dolbyVision = dvDecoder && android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in hdr,
            hevc10 = has("video/hevc", android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10),
            av1 = has("video/av01"),
            hi10p = has("video/avc", android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10),
        ).also { android.util.Log.i("ZIPTV", "device caps: $it") }
    }

    override val appVersion: String =
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "10"

    override fun setScreenFullscreen(on: Boolean) {
        // Phones: fullscreen video turns landscape, like any video app (TVs are already landscape).
        if (device == DeviceClass.Touch) {
            activity.requestedOrientation = if (on) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    override fun enterPip(): Boolean {
        // TVs/projectors/sticks: no system PiP worth using (Fire TV has none) -> the app's own mini player.
        if (device == DeviceClass.Tv || android.os.Build.VERSION.SDK_INT < 26 ||
            !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return runCatching {
            activity.enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(16, 9)).build()
            )
        }.getOrDefault(false) // e.g. PiP turned off for this app in system settings -> in-app mini player
    }
    override fun tmdbToken(): String =
        runCatching { activity.assets.open("tmdb.token").bufferedReader().use { it.readText().trim() } }.getOrDefault("")

    override val inAppUpdate = true
    private val updateResumeFlag get() = java.io.File(activity.filesDir, "update-resume")
    override fun takeUpdateResume(): Boolean = updateResumeFlag.delete() &&
        (android.os.Build.VERSION.SDK_INT < 26 || activity.packageManager.canRequestPackageInstalls())
    override fun downloadAndInstall(url: String, progress: (Float) -> Unit): String? = runCatching {
        // Android 8+: the user must allow "install unknown apps" for us once.
        if (android.os.Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            // Allowing it kills this process; the flag lets the reopened app carry on by itself.
            updateResumeFlag.createNewFile()
            activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:${activity.packageName}")))
            return "Allow ZIPTV Pro to install apps, then press Update again"
        }
        val dir = java.io.File(activity.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val apk = java.io.File(dir, "update.apk")
        // pages.dev -> GitHub -> CDN redirects cross hosts/protocols: follow them by hand.
        var target = java.net.URL(url)
        var conn: java.net.HttpURLConnection
        var hops = 0
        while (true) {
            conn = target.openConnection() as java.net.HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000
            val code = conn.responseCode
            if (code !in 300..399 || hops++ > 6) break
            target = java.net.URL(target, conn.getHeaderField("Location"))
            conn.disconnect()
        }
        if (conn.responseCode != 200) return "Download failed (HTTP ${conn.responseCode})"
        val total = conn.contentLengthLong
        conn.inputStream.use { inp ->
            apk.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var done = 0L; var last = 0L
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    if (total > 0 && done - last > 512 * 1024) { last = done; progress(done.toFloat() / total) }
                }
            }
        }
        progress(1f)
        val uri = androidx.core.content.FileProvider.getUriForFile(activity, "${activity.packageName}.files", apk)
        activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    }.getOrElse { "Download failed: ${it.message}" }

    override fun openUrl(url: String): Boolean = runCatching {
        activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    }.isSuccess

    override val dataDir: String = activity.filesDir.path

    override val deviceName: String = runCatching { android.provider.Settings.Global.getString(activity.contentResolver, "device_name") }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL

    /** Straight to the app window in front (a dialog has its own): Android doesn't let an app inject system key presses. */
    override fun pressKey(k: com.ziptv.app.RemoteKey) = activity.runOnUiThread {
        val root = appWindows().lastOrNull { it.hasWindowFocus() } ?: return@runOnUiThread
        if (k == com.ziptv.app.RemoteKey.Back) {
            // On the first screen nothing takes it: it would close the app, and with it the phone's connection.
            root.findViewTreeOnBackPressedDispatcherOwner()?.onBackPressedDispatcher?.let { if (it.hasEnabledCallbacks()) it.onBackPressed(); return@runOnUiThread }
        }
        val (code, direction) = when (k) {
            com.ziptv.app.RemoteKey.Up -> android.view.KeyEvent.KEYCODE_DPAD_UP to android.view.View.FOCUS_UP
            com.ziptv.app.RemoteKey.Down -> android.view.KeyEvent.KEYCODE_DPAD_DOWN to android.view.View.FOCUS_DOWN
            com.ziptv.app.RemoteKey.Left -> android.view.KeyEvent.KEYCODE_DPAD_LEFT to android.view.View.FOCUS_LEFT
            com.ziptv.app.RemoteKey.Right -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT to android.view.View.FOCUS_RIGHT
            com.ziptv.app.RemoteKey.Ok -> android.view.KeyEvent.KEYCODE_DPAD_CENTER to 0
            com.ziptv.app.RemoteKey.Back -> android.view.KeyEvent.KEYCODE_BACK to 0
        }
        val t = android.os.SystemClock.uptimeMillis()
        fun send(action: Int) = root.dispatchKeyEvent(android.view.KeyEvent(t, t, action, code, 0))
        // Nothing focused yet: the system would give the first arrow press to the page, so do that here.
        if (!send(android.view.KeyEvent.ACTION_DOWN) && direction != 0 && root.findFocus() == null) root.requestFocus(direction)
        send(android.view.KeyEvent.ACTION_UP)
    }

    private fun appWindows(): List<android.view.View> =
        if (android.os.Build.VERSION.SDK_INT >= 29) android.view.inspector.WindowInspector.getGlobalWindowViews()
        else runCatching { // the same list, before it had a public name
            val c = Class.forName("android.view.WindowManagerGlobal")
            @Suppress("UNCHECKED_CAST")
            c.getDeclaredField("mViews").apply { isAccessible = true }.get(c.getMethod("getInstance").invoke(null)) as List<android.view.View>
        }.getOrElse { listOf(activity.window.decorView) }

    override val downloadsDir: String? = if (device == DeviceClass.Touch) java.io.File(activity.noBackupFilesDir, "downloads").path else null
    @Suppress("DEPRECATION")
    override fun metered(): Boolean? {
        val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        return if (cm.activeNetworkInfo?.isConnected != true) null else cm.isActiveNetworkMetered
    }
    private var askedNotifications = false
    override fun downloading(title: String?, progress: Float) {
        if (title != null && !askedNotifications && android.os.Build.VERSION.SDK_INT >= 33) {
            askedNotifications = true
            if (activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 34)
        }
        DownloadService.show(activity.applicationContext, title, progress)
    }
    override fun logoIndexJson(): String? =
        runCatching { activity.assets.open("channel-logos.json").bufferedReader().use { it.readText() } }.getOrNull()
    override fun createPlayer(): VideoPlayer = HybridPlayer(activity)
    override fun logoTransformation() = LogoContrast()

    @Composable
    override fun cutoutPadding(): androidx.compose.foundation.layout.PaddingValues {
        // Sides only (landscape keeps content off the camera); the top stays usable so the
        // header sits level with the punch-hole camera instead of dropping below it.
        val p = androidx.compose.foundation.layout.WindowInsets.displayCutout.asPaddingValues()
        val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
        return androidx.compose.foundation.layout.PaddingValues(start = p.calculateStartPadding(dir), end = p.calculateEndPadding(dir))
    }

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) =
        androidx.activity.compose.BackHandler(enabled, onBack)

    @Composable
    override fun WebPage(tab: com.ziptv.core.WebTab, adblock: com.ziptv.core.AdBlock, blockAds: Boolean, controls: com.ziptv.app.WebControls, modifier: Modifier) =
        WebTabPage(tab, adblock.takeIf { blockAds }, controls, device == DeviceClass.Tv, modifier)
}
