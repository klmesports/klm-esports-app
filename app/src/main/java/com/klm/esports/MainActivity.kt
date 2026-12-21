package com.klm.esports

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.speech.tts.TextToSpeech
import android.view.Surface
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), SensorEventListener, TextToSpeech.OnInitListener {

    private lateinit var webView: WebView
    private lateinit var sensorManager: SensorManager
    private var gyroSensor: Sensor? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private val MIC_PERMISSION_REQUEST = 1001

    private val CURRENT_VERSION = "1.4"
    private val GITHUB_REPO = "klmesports/klm-esports-app"

    inner class TTSBridge {
        @JavascriptInterface
        fun speak(text: String) {
            if (isTtsReady && text.isNotBlank()) {
                runOnUiThread {
                    tts?.stop()
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "klm_tts")
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tts = TextToSpeech(this, this)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                MIC_PERMISSION_REQUEST
            )
        }

        webView = findViewById(R.id.webview)

        val webSettings: WebSettings = webView.settings
        webSettings.javaScriptEnabled = true
        webSettings.userAgentString = webSettings.userAgentString + " KLM_ESPORTS_APP"
        webSettings.domStorageEnabled = true
        webSettings.databaseEnabled = true
        webSettings.allowFileAccess = true
        webSettings.allowContentAccess = true
        webSettings.mediaPlaybackRequiresUserGesture = false
        webSettings.javaScriptCanOpenWindowsAutomatically = true
        webSettings.setSupportMultipleWindows(true)
        webSettings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

        webView.addJavascriptInterface(TTSBridge(), "AndroidTTS")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                runOnUiThread {
                    request?.grant(request.resources)
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val newWebView = WebView(this@MainActivity)
                newWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val url = request?.url?.toString() ?: return false
                        return handleUrl(url, webView)
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport
                transport?.webView = newWebView
                resultMsg?.sendToTarget()
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                return handleUrl(url, view)
            }
        }

        webView.loadUrl("https://klmesports.github.io")
        checkForUpdates()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("ml", "IN"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale("en", "IN"))
            }
            tts?.setSpeechRate(0.96f)
            tts?.setPitch(1.02f)
            isTtsReady = true
        }
    }

    override fun onResume() {
        super.onResume()
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        tts?.stop()
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        val rateX = event.values[1]
        val rateY = event.values[0]
        val rotation = windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_90
        val angle = when (rotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 90
        }
        webView.post {
            webView.evaluateJavascript(
                "if(window.onNativeGyro) window.onNativeGyro($rateX, $rateY, $angle);",
                null
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun checkForUpdates() {
        thread {
            try {
                val url = URL("https://api.github.com/repos/$GITHUB_REPO/releases/latest")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 5000
                conn.readTimeout = 5000

                if (conn.responseCode == 200) {
                    val response = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(response)
                    val latestTag = json.optString("tag_name", "").removePrefix("v")
                    val htmlUrl = json.optString("html_url", "")

                    if (latestTag.isNotEmpty() && latestTag != CURRENT_VERSION) {
                        var downloadUrl = htmlUrl
                        val assets = json.optJSONArray("assets")
                        if (assets != null && assets.length() > 0) {
                            downloadUrl = assets.getJSONObject(0).optString("browser_download_url", htmlUrl)
                        }

                        runOnUiThread {
                            AlertDialog.Builder(this)
                                .setTitle("Update Available (v$latestTag)")
                                .setMessage("A new version of KLM Esports app is available. Download and install now?")
                                .setPositiveButton("Update Now") { _, _ ->
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl))
                                    startActivity(intent)
                                }
                                .setNegativeButton("Later", null)
                                .show()
                        }
                    }
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun handleUrl(url: String, targetView: WebView?): Boolean {
        val isExternalApp = url.startsWith("whatsapp:") ||
                url.startsWith("https://wa.me/") ||
                url.startsWith("https://api.whatsapp.com/") ||
                url.startsWith("upi:") ||
                url.startsWith("tel:") ||
                url.startsWith("mailto:") ||
                url.startsWith("intent:") ||
                url.contains("instagram.com/") ||
                url.contains("youtube.com/") ||
                url.contains("youtu.be/")

        if (isExternalApp) {
            return try {
                val intent = if (url.startsWith("intent:")) {
                    Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                } else {
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                }
                startActivity(intent)
                true
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "App not installed on this device", Toast.LENGTH_SHORT).show()
                true
            } catch (e: Exception) {
                true
            }
        }

        targetView?.loadUrl(url)
        return true
    }

    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
