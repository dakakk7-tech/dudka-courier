package ru.dudka.courier

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** Оболочка курьерского приложения: открывает страницу курьера с вашего сервера. Звонки и карты открываются во внешних приложениях. */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private val home: String = BuildConfig.COURIER_URL
    private val updater by lazy {
        val uri = Uri.parse(home)
        ShellUpdater(this, uri.scheme + "://" + uri.authority)
    }

    /** Мост для страницы: версия приложения и запуск обновления. Параметров нет — ставится только файл, который указал наш сервер */
    inner class Bridge {
        @JavascriptInterface
        fun version(): Int = updater.currentVersion().toInt()

        @JavascriptInterface
        fun update() {
            Thread { updater.run() }.start()
        }

        // Состояние геолокации для страницы (экран «Включите геолокацию»)
        @JavascriptInterface
        fun hasLocationPermission(): Boolean =
            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        @JavascriptInterface
        fun locationEnabled(): Boolean {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }

        @JavascriptInterface
        fun openAppSettings() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        }

        @JavascriptInterface
        fun openLocationSettings() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
        }

        // Фоновая навигация: постоянное уведомление + положение от Android при свёрнутом приложении
        @JavascriptInterface
        fun navStart() {
            runOnUiThread {
                navActive = true
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                NavService.onLoc = { lat, lon, acc ->
                    runOnUiThread { web.evaluateJavascript("window.onNativeLoc && window.onNativeLoc($lat,$lon,$acc)", null) }
                }
                NavService.start(this@MainActivity, "Навигация", "Строю маршрут…")
            }
        }

        @JavascriptInterface
        fun navUpdate(title: String, text: String) {
            NavService.update(this@MainActivity, title, text)
        }

        @JavascriptInterface
        fun navStop() {
            runOnUiThread {
                navActive = false
                NavService.onLoc = null
                NavService.stop(this@MainActivity)
            }
        }

        // Голос работает и при свёрнутом приложении (системный синтезатор речи)
        @JavascriptInterface
        fun speak(text: String) {
            runOnUiThread {
                val t = tts ?: TextToSpeech(this@MainActivity) { st ->
                    if (st == TextToSpeech.SUCCESS) tts?.language = Locale("ru", "RU")
                }.also { tts = it }
                t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nav")
            }
        }
    }

    private var navActive = false
    private var tts: TextToSpeech? = null
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // Геопозиция для карты и показа курьера клиенту: сначала спрашиваем разрешение у Android, потом отвечаем странице
    private var geoCallback: GeolocationPermissions.Callback? = null
    private var geoOrigin: String? = null
    // Выбор фото профиля: открываем системный выбор файла и возвращаем результат странице
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    // CAMERA_V1: камера для сканера QR
    private var camRequest: android.webkit.PermissionRequest? = null
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val r = camRequest
        camRequest = null
        if (r != null) { if (granted) r.grant(arrayOf(android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else r.deny() }
    }

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        geoCallback?.invoke(geoOrigin, granted, false)
        geoCallback = null
        geoOrigin = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Пока приложение открыто — экран не гаснет (курьер ведёт заказ)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(0xFF0B0D16.toInt())

        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.textZoom = 100
        s.setGeolocationEnabled(true)

        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                runOnUiThread {
                    if (request.resources.contains(android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                        if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            request.grant(arrayOf(android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                        } else {
                            camRequest?.deny()
                            camRequest = request
                            cameraPermission.launch(android.Manifest.permission.CAMERA)
                        }
                    } else {
                        request.deny()
                    }
                }
            }

            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: WebChromeClient.FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    fileChooser.launch(params.createIntent())
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val granted = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    callback.invoke(origin, true, false)
                } else {
                    geoCallback = callback
                    geoOrigin = origin
                    locationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                }
            }
        }

        web.addJavascriptInterface(Bridge(), "DudkaShell")
        UpdateBus.listener = { message ->
            runOnUiThread {
                web.evaluateJavascript("window.onShellUpdate && window.onShellUpdate(" + JSONObject.quote(message) + ")", null)
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val ownHost = Uri.parse(home).host
                val isWeb = uri.scheme == "http" || uri.scheme == "https"
                if (isWeb && uri.host == ownHost) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (e: ActivityNotFoundException) {
                    // подходящего приложения нет — ничего не делаем
                }
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    val html = "<html><head><meta name='viewport' content='width=device-width, initial-scale=1'></head>" +
                        "<body style='background:#0b0d16;color:#eef0f8;font-family:sans-serif;text-align:center;padding-top:30vh'>" +
                        "<h2>Нет связи с сервером</h2><p style='color:#8b90a8'>Проверьте интернет и попробуйте снова</p>" +
                        "<p><a href='" + home + "' style='color:#5bd0f0;font-size:20px'>Повторить</a></p></body></html>"
                    view.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) {
                    web.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        if (savedInstanceState == null) web.loadUrl(home) else web.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onDestroy() {
        UpdateBus.listener = null
        tts?.shutdown(); tts = null
        if (isFinishing) { NavService.onLoc = null; NavService.stop(this) }
        super.onDestroy()
    }

    override fun onPause() {
        // пока ведёт навигация, страница должна работать и при свёрнутом приложении
        if (navActive) web.resumeTimers() else web.onPause()
        super.onPause()
    }
}
