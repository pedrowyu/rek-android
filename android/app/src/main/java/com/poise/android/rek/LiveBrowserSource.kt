package com.poise.android.rek

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.net.http.SslError
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.*
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Secret URLs are session-only: never include them in status, logs or preferences. */
internal class LiveBrowserConfig private constructor(val url: String, val host: String,
    val x: Float, val y: Float, val size: Float, val keyGreen: Boolean, val opacity: Float) {
    val placement get() = LiveLayerPlacement(x, y, size, opacity, keyGreen).sanitized()
    companion object {
        fun parse(url: String, x: Float = 100f, y: Float = 0f, size: Float = 40f,
                  keyGreen: Boolean = false, opacity: Float = 100f): LiveBrowserConfig? = runCatching {
            val clean = url.trim()
            require(clean.length in 9..4096 && clean.none { it.isISOControl() || it.isWhitespace() })
            val uri = URI(clean)
            require(uri.scheme.equals("https", true) && uri.host != null && uri.userInfo == null)
            require(uri.port == -1 || uri.port == 443)
            fun bound(v: Float, a: Float, b: Float, fallback: Float) =
                v.takeIf { it.isFinite() }?.coerceIn(a,b) ?: fallback
            LiveBrowserConfig(clean, uri.host, bound(x,0f,100f,100f), bound(y,0f,100f,0f),
                bound(size,10f,100f,40f), keyGreen, bound(opacity,0f,100f,100f))
        }.getOrNull()
    }
}

/** Separate private display; no second MediaProjection or widget UI on gameplay screen. */
internal class LiveBrowserSource(private val context: Context, private val config: LiveBrowserConfig,
    private val onFrame: (Bitmap) -> Unit, private val onFailure: () -> Unit) {
    companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
        private const val INTERVAL = 200L
    }
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)
    private val delivered = AtomicBoolean(false)
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var browser: WebView? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var lastFrame = 0L

    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        try {
            val worker = HandlerThread("REK widget frames").also { it.start() }
            thread = worker
            val images = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 3)
            reader = images
            val packed = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4)
            val row = ByteArray(WIDTH * 4)
            images.setOnImageAvailableListener({ source ->
                try {
                    source.acquireLatestImage()?.use { image ->
                        val now = SystemClock.elapsedRealtime()
                        if (closed.get() || !ready.get() || now - lastFrame < INTERVAL) return@use
                        val plane = image.planes[0]
                        require(plane.pixelStride == 4 && plane.rowStride >= WIDTH * 4)
                        packed.clear()
                        val buffer = plane.buffer
                        for (y in 0 until HEIGHT) {
                            buffer.position(y * plane.rowStride)
                            buffer.get(row)
                            packed.put(row)
                        }
                        packed.flip()
                        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
                        bitmap.copyPixelsFromBuffer(packed)
                        bitmap.setHasAlpha(false)
                        lastFrame = now
                        if (closed.get()) bitmap.recycle() else {
                            delivered.set(true)
                            onFrame(bitmap)
                        }
                    }
                } catch (_: Exception) { if (!closed.get()) fail() }
            }, Handler(worker.looper))
            val dm = context.getSystemService(DisplayManager::class.java)
            val privateDisplay = dm.createVirtualDisplay("REK widget", WIDTH, HEIGHT, 160, images.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION)
                ?: error("Private display unavailable")
            display = privateDisplay
            val window = Presentation(context, privateDisplay.display)
            presentation = window
            window.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            val web = WebView(window.context)
            browser = web
            web.setBackgroundColor(if (config.keyGreen) Color.GREEN else Color.BLACK)
            web.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
                safeBrowsingEnabled = true
                setGeolocationEnabled(false)
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
            web.setDownloadListener { _, _, _, _, _ -> }
            web.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) {
                    callback.invoke(origin, false, false)
                }
                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                    result.cancel(); return true
                }
                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                    result.cancel(); return true
                }
                override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
                    result.cancel(); return true
                }
                override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<android.net.Uri>>?,
                    params: FileChooserParams?): Boolean { callback?.onReceiveValue(null); return true }
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    return u.scheme != "https" || (request.isForMainFrame &&
                        (!u.host.equals(config.host, true) || u.userInfo != null || u.port !in listOf(-1,443)))
                }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url
                    val allowed = if (request.isForMainFrame) u.scheme == "https" &&
                        u.host.equals(config.host, true) && u.userInfo == null && u.port in listOf(-1,443)
                    else u.scheme in listOf("https", "data", "blob")
                    if (allowed) return null
                    return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArray(0).inputStream())
                }
                override fun onPageFinished(view: WebView, url: String?) {
                    val page = url?.let { LiveBrowserConfig.parse(it) }
                    if (page == null || !page.host.equals(config.host, true)) { fail(); return }
                    if (!closed.get()) view.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            if (!closed.get()) { ready.set(true); view.invalidate() }
                        }
                    })
                }
                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    handler.cancel(); fail()
                }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) fail()
                }
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) fail()
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    fail(); return true
                }
            }
            window.setContentView(web)
            window.show()
            web.loadUrl(config.url)
            main.postDelayed({ if (!closed.get() && !delivered.get()) fail() }, 25_000)
        } catch (_: Exception) { fail() }
    }

    private fun fail() {
        main.post {
            if (!closed.get()) {
                close()
                onFailure()
            }
        }
    }

    fun close() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!closed.compareAndSet(false, true)) return
        ready.set(false)
        main.removeCallbacksAndMessages(null)
        reader?.setOnImageAvailableListener(null, null)
        runCatching { browser?.stopLoading() }
        runCatching { presentation?.dismiss() }
        runCatching { (browser?.parent as? ViewGroup)?.removeView(browser) }
        runCatching { browser?.destroy() }
        browser = null; presentation = null
        runCatching { display?.release() }; display = null
        runCatching { reader?.close() }; reader = null
        thread?.quitSafely(); thread = null
    }
}
