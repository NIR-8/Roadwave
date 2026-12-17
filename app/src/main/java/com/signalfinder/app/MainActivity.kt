package com.signalfinder.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

/** RoadWave: maps, speed, FM-style spoken announcements, friends, Wi-Fi scanner, call and message announcer, signal finder. */
class MainActivity : Activity() {
    companion object {
        @Volatile var inst: MainActivity? = null

        /** The drive service hands every GPS fix to the page, so announcements and navigation keep working with the screen off. */
        fun feed(l: Location) {
            val a = inst ?: return
            val js = "window.__nf&&window.__nf(${l.latitude},${l.longitude},${if (l.hasSpeed()) l.speed else -1f},${if (l.hasBearing()) l.bearing else -1f},${l.accuracy},${if (l.hasAltitude()) l.altitude else 0.0},${l.time})"
            a.runOnUiThread { try { a.wv.evaluateJavascript(js, null) } catch (e: Exception) { } }
        }
    }

    private lateinit var wv: WebView
    private var topDp = 0
    private var bottomDp = 0
    private var geoCb: GeolocationPermissions.Callback? = null
    private var geoOrigin: String? = null
    private var phoneId = -1
    private var locId = -1
    private var driveId = -1
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var focus: AudioFocusRequest? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        inst = this
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

        val root = FrameLayout(this)
        wv = WebView(this)
        wv.setBackgroundColor(Color.TRANSPARENT)
        root.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val appInfo = packageManager.getPackageInfo(packageName, 0)
        val versionLabel = android.widget.TextView(this).apply {
            text = "Roadwave ${appInfo.versionName}  •  Released ${BuildConfig.RELEASE_DATE}"
            textSize = 10f; setTextColor(Color.WHITE); gravity = android.view.Gravity.CENTER
            setPadding(10, 5, 10, 5); alpha = 0.82f
            setBackgroundColor(Color.rgb(24, 35, 45)); isClickable = false
        }
        root.addView(versionLabel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 6 })
        setContentView(root)

        // The page draws under the system bars and keeps clear of them with these two values.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val i = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val d = resources.displayMetrics.density
            topDp = Math.round(i.top / d)
            bottomDp = Math.round(i.bottom / d)
            pushInsets()
            ins
        }

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.setGeolocationEnabled(true)
        s.mediaPlaybackRequiresUserGesture = true

        wv.addJavascriptInterface(Bridge(), "SFBridge")
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url) ?: TileCache.get(this@MainActivity, request)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.host == "appassets.androidplatform.net") return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (e: Exception) { }
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) { pushInsets() }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    callback.invoke(origin, true, false)
                } else {
                    geoOrigin = origin; geoCb = callback
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 78)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { goBackOrFinish() }
        }
        initTts()
        val page = assets.open("signalfinder/index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
            .replace("__FIREBASE_API_KEY__", BuildConfig.FIREBASE_API_KEY)
        wv.loadDataWithBaseURL("https://appassets.androidplatform.net/assets/signalfinder/", page, "text/html", "UTF-8", null)
        autoCheckForUpdates()
    }

    /** Checks the latest APK release at most twice a day; Android still asks the user to approve installation. */
    private fun autoCheckForUpdates() {
        val prefs = getSharedPreferences("roadwave_updates", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_checked", 0L) < 12 * 60 * 60 * 1000L) return
        prefs.edit().putLong("last_checked", now).apply()
        Thread {
            var connection: java.net.HttpURLConnection? = null
            try {
                connection = (java.net.URL("https://api.github.com/repos/NIR-8/Roadwave/releases?per_page=10")
                    .openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    useCaches = false
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "RoadWave-Android")
                }
                if (connection.responseCode !in 200..299) return@Thread
                val releases = org.json.JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                var availableName = ""
                var downloadUrl = ""
                var availableCode = 0L
                for (i in 0 until releases.length()) {
                    val release = releases.optJSONObject(i) ?: continue
                    val tag = release.optString("tag_name")
                    val number = tag.substringAfterLast('-').toIntOrNull() ?: continue
                    val assets = release.optJSONArray("assets") ?: continue
                    for (j in 0 until assets.length()) {
                        val asset = assets.optJSONObject(j) ?: continue
                        if (!asset.optString("name").endsWith(".apk")) continue
                        val candidate = asset.optString("browser_download_url")
                        val uri = android.net.Uri.parse(candidate)
                        if (uri.scheme == "https" && uri.host == "github.com") {
                            availableName = release.optString("name", "RoadWave APK $number")
                            downloadUrl = candidate
                            availableCode = 1000L + number
                        }
                        break
                    }
                    if (downloadUrl.isNotBlank()) break
                }
                if (downloadUrl.isBlank()) return@Thread
                val info = packageManager.getPackageInfo(packageName, 0)
                val installedCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                if (availableCode <= installedCode) return@Thread
                val installedName = info.versionName ?: "unknown"
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        android.app.AlertDialog.Builder(this)
                            .setTitle("RoadWave update available")
                            .setMessage("$availableName is available. Installed version: $installedName.")
                            .setNegativeButton("Later", null)
                            .setPositiveButton("Download APK") { _, _ ->
                                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(downloadUrl)))
                            }
                            .show()
                    }
                }
            } catch (_: Exception) {
                // Update checks must never interfere with GPS, navigation or announcements.
            } finally {
                connection?.disconnect()
            }
        }.start()
    }

    private val navAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun initTts() { Speech.init(applicationContext) }

    private fun speak(text: String, flush: Boolean, rate: Float, pitch: Float, pause: Int) {
        Speech.say(this, text, flush, rate, pitch, pause)
    }

    private fun releaseFocus() {
        try {
            val f = focus ?: return
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(f)
        } catch (e: Exception) { }
    }

    private fun goBackOrFinish() {
        // The page decides first: it closes a tab, a route or a search before the app exits.
        wv.evaluateJavascript("(typeof RW!=='undefined'&&RW.back&&RW.back())?'1':'0'") { r ->
            if (r == null || !r.contains("1")) { if (wv.canGoBack()) wv.goBack() else finish() }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT >= 33) super.onBackPressed() else goBackOrFinish()
    }

    private fun hideBars() {
        try {
            val c = WindowCompat.getInsetsController(window, window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } catch (e: Exception) { }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun pushInsets() {
        wv.evaluateJavascript(
            "document.documentElement.style.setProperty('--safe-area-inset-top','${topDp}px');" +
            "document.documentElement.style.setProperty('--safe-area-inset-bottom','${bottomDp}px');", null)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        val ok = res.any { it == PackageManager.PERMISSION_GRANTED }
        if (code == 78) {
            try { geoCb?.invoke(geoOrigin, ok, false) } catch (e: Exception) { }
            geoCb = null; geoOrigin = null
        } else if (code == 79) {
            if (locId >= 0) reply(locId, true, "{\"granted\":$ok}")
            locId = -1
        } else if (code == 77) {
            if (phoneId >= 0) reply(phoneId, true, "{\"granted\":$ok}")
            phoneId = -1
        } else if (code == 80) {
            val id = driveId
            driveId = -1
            if (id >= 0) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    startDriveService(id)
                } else {
                    reply(id, false, JSONObject.quote("Precise location permission is required for screen-off driving mode"))
                }
            }
        }
    }

    private fun startDriveService(id: Int) {
        if (DriveService.running) {
            reply(id, true, "{}")
            return
        }
        try {
            val service = Intent(this, DriveService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (DriveService.running) {
                    reply(id, true, "{}")
                } else {
                    val reason = DriveService.startError.ifBlank { "Driving service did not start. Check Location and battery settings." }
                    reply(id, false, JSONObject.quote(reason))
                }
            }, 1200L)
        } catch (e: Exception) {
            reply(id, false, JSONObject.quote(e.message ?: "Could not start driving service"))
        }
    }

    private var resumed = true
    private fun syncPause() {
        try {
            if (!resumed && !DriveService.running) { wv.onPause(); wv.pauseTimers() }
            else { wv.onResume(); wv.resumeTimers() }
        } catch (e: Exception) { }
    }
    override fun onResume() { super.onResume(); resumed = true; syncPause(); autoCheckForUpdates() }
    override fun onPause() { resumed = false; syncPause(); super.onPause() }

    override fun onDestroy() {
        inst = null
        try { stopService(Intent(this, DriveService::class.java)) } catch (e: Exception) { }
        try { tts?.stop(); tts?.shutdown() } catch (e: Exception) { }
        try { wv.removeJavascriptInterface("SFBridge"); (wv.parent as? ViewGroup)?.removeView(wv); wv.destroy() } catch (e: Exception) { }
        super.onDestroy()
    }


    private fun reply(id: Int, ok: Boolean, json: String) {
        runOnUiThread { try { wv.evaluateJavascript("window.__pf($id,$ok,$json)", null) } catch (e: Exception) { } }
    }

    inner class Bridge {
        @JavascriptInterface
        fun call(id: Int, plugin: String, method: String, args: String) {
            try {
                when ("$plugin.$method") {
                    "SignalInfo.getSignal" -> Thread {
                        try { reply(id, true, SignalReader.read(this@MainActivity).toString()) }
                        catch (e: Throwable) { reply(id, true, "{}") }
                    }.start()
                    "SignalInfo.requestPhone" -> runOnUiThread {
                        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                            reply(id, true, "{\"granted\":true}")
                        } else {
                            phoneId = id
                            requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 77)
                        }
                    }
                    "SignalInfo.keepAwake" -> {
                        val on = JSONObject(args).optBoolean("on", true)
                        runOnUiThread {
                            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                        reply(id, true, "{}")
                    }
                    "Net.get" -> Thread {
                        try {
                            val u = JSONObject(args).optString("url")
                            val host = android.net.Uri.parse(u).host ?: ""
                            if (u.startsWith("https://") && host == "news.google.com") {
                                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                                c.connectTimeout = 8000
                                c.readTimeout = 8000
                                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) RoadWave")
                                val body = c.inputStream.bufferedReader().use { it.readText() }
                                reply(id, true, JSONObject.quote(body.take(400000)))
                            } else reply(id, true, "\"\"")
                        } catch (e: Throwable) { reply(id, true, "\"\"") }
                    }.start()
                    "Tts.voices" -> reply(id, true, Speech.voicesJson())
                    "Tts.setVoice" -> {
                        Speech.setVoice(JSONObject(args).optString("name"))
                        reply(id, true, "{}")
                    }
                    "Tts.stop" -> {
                        Speech.stop()
                        reply(id, true, "{}")
                    }
                    "Drive.start" -> runOnUiThread {
                        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                            startDriveService(id)
                        } else if (driveId >= 0) {
                            reply(id, false, JSONObject.quote("A location permission request is already in progress"))
                        } else {
                            driveId = id
                            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 80)
                        }
                    }
                    "Drive.stop" -> runOnUiThread {
                        try { stopService(Intent(this@MainActivity, DriveService::class.java)) } catch (e: Exception) { }
                        wv.postDelayed({ syncPause() }, 600)
                        reply(id, true, "{}")
                    }
                    "Drive.dark" -> runOnUiThread {
                        val on = JSONObject(args).optBoolean("on")
                        val lp = window.attributes
                        lp.screenBrightness = if (on) 0.0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        window.attributes = lp
                        reply(id, true, "{}")
                    }
                    "Wifi.scan" -> Thread {
                        try {
                            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) reply(id, true, "{\"error\":\"permission\"}")
                            else reply(id, true, WifiReader.safe(WifiReader.scan(this@MainActivity)))
                        } catch (e: Throwable) { reply(id, true, "{\"error\":\"fail\"}") }
                    }.start()
                    "Wifi.info" -> Thread {
                        try { reply(id, true, WifiReader.safe(WifiReader.info(this@MainActivity))) }
                        catch (e: Throwable) { reply(id, true, "{}") }
                    }.start()
                    "Wifi.requestLocation" -> runOnUiThread {
                        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                            reply(id, true, "{\"granted\":true}")
                        } else {
                            locId = id
                            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 79)
                        }
                    }
                    "Sys.open" -> {
                        val what = JSONObject(args).optString("what")
                        val act: String? = when (what) {
                            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                            "wifi" -> Settings.ACTION_WIFI_SETTINGS
                            else -> null
                        }
                        if (act != null) runOnUiThread { try { startActivity(Intent(act)) } catch (e: Exception) { } }
                        reply(id, true, "{}")
                    }
                    "Tts.speak" -> {
                        val a = JSONObject(args)
                        speak(a.optString("text"), a.optBoolean("flush", false), a.optDouble("rate", 1.0).toFloat(), a.optDouble("pitch", 1.0).toFloat(), a.optInt("pause", 300))
                        reply(id, true, "{}")
                    }
                    "Share.share" -> {
                        val a = JSONObject(args)
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, a.optString("title"))
                            .putExtra(Intent.EXTRA_TEXT, a.optString("text"))
                        runOnUiThread { try { startActivity(Intent.createChooser(send, a.optString("dialogTitle", "Share"))) } catch (e: Exception) { } }
                        reply(id, true, "{}")
                    }
                    else -> reply(id, false, JSONObject.quote("Not supported: $plugin.$method"))
                }
            } catch (e: Throwable) {
                reply(id, false, JSONObject.quote(e.message ?: "error"))
            }
        }

        /** The page tells us whether its background is light, so the status and navigation bar icons stay readable. */
        @JavascriptInterface
        fun bars(light: Boolean) {
            runOnUiThread {
                try {
                    val c = WindowCompat.getInsetsController(window, window.decorView)
                    c.isAppearanceLightStatusBars = light
                    c.isAppearanceLightNavigationBars = light
                } catch (e: Exception) { }
            }
        }
    }
}
