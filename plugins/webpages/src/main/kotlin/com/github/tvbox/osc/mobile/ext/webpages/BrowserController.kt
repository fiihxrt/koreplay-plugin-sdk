package com.github.tvbox.osc.mobile.ext.webpages

import android.app.Dialog
import android.content.Intent
import android.content.ActivityNotFoundException
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.github.tvbox.osc.mobile.extension.ExtensionNavigator
import dev.chrisbanes.haze.HazeState
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import okhttp3.HttpUrl
import org.json.JSONException
import org.json.JSONObject

/**
 * Owns one open site's WebView plus its bridge, network transport and the fullscreen
 * presentation window. The webview's own floating controls (ball + action card) are real
 * Compose (see [BrowserChrome]) hosted in a [ComposeView] inside [stage].
 *
 * Two-layer container, mirroring the original View implementation: [frame] is the stable
 * anchor embedded once via Compose's `AndroidView` and never reparented, so its position in the
 * host's layout stays a reliable reference point. [stage] holds the actual WebView + chrome and
 * is the piece that gets pulled out into a separate hardware-accelerated [Dialog] window (needed
 * because this reader lives inside a host tab rather than its own Activity, and rendering WebView
 * through Compose's clip can evict Chromium tiles). Reading position/visibility from `frame`
 * (rather than from `stage`, which moves) is what keeps the floating window correctly anchored.
 */
internal class BrowserController(
    private val host: android.content.Context,
    val site: Site,
    private val nav: ExtensionNavigator,
    private val switchSite: () -> Unit,
    private val exit: () -> Unit,
    private val surfaceColor: Int,
) {
    private val owners = HostOwners()
    private val hazeState = HazeState()
    private val fullVisible = mutableStateOf(false)
    /** Mirrors webView.canGoBack(); plain function calls aren't observable by Compose, so the
     * floating chrome's back button would otherwise never update after the first draw. */
    private val canGoBackState = mutableStateOf(false)
    val frame: FrameLayout = HostFrame(host, this)
    private val stage: FrameLayout = FrameLayout(host)
    val webView: WebView
    private val net: WebTransport
    private val legacyRaster: Boolean
    private val prefix = "/.koreplay/" + UUID.randomUUID() + "/"
    private val origin: String = site.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()

    private var observed = false
    private var shownFullscreen = false
    private var normalVisibleBars = 0
    private var fullPage = false
    private var backSequence = 0
    private var pendingBack = 0
    private var closed = false
    private var fullVideo: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var immersive: Dialog? = null
    private val contentBounds = Rect()
    private val followAnchor = ViewTreeObserver.OnPreDrawListener { syncWindow(); true }

    companion object {
        private val HEAD: Pattern = Pattern.compile("<head(?:\\s[^>]*)?>", Pattern.CASE_INSENSITIVE)
    }

    init {
        frame.addView(stage, FrameLayout.LayoutParams(-1, -1))
        webView = object : WebView(host) {
            override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
                val parent = parent
                if (parent != null && event.actionMasked == android.view.MotionEvent.ACTION_DOWN)
                    parent.requestDisallowInterceptTouchEvent(true)
                val handled = super.onTouchEvent(event)
                if (parent != null
                    && (event.actionMasked == android.view.MotionEvent.ACTION_UP
                        || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL))
                    parent.requestDisallowInterceptTouchEvent(false)
                return handled
            }
        }
        val provider = WebView.getCurrentWebViewPackage()
        val version = provider?.versionName
        var major = 0
        if (version != null) {
            try {
                major = version.split(".", limit = 2)[0].toInt()
            } catch (ignored: NumberFormatException) {
            }
        }
        val abi = Build.SUPPORTED_ABIS[0]
        legacyRaster = abi.startsWith("x86") && major in 1..110
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        stage.addView(webView, FrameLayout.LayoutParams(-1, -1))
        stage.setViewTreeLifecycleOwner(owners)
        stage.setViewTreeViewModelStoreOwner(owners)
        stage.setViewTreeSavedStateRegistryOwner(owners)
        stage.addView(
            ComposeView(host).apply {
                // Default strategy (DisposeOnDetachedFromWindowOrReleasedCompositionContext) is
                // fine here: `stage` is explicitly torn down and its owners destroyed in close(),
                // so no custom lifecycle-tied disposal strategy is needed.
                setContent {
                    if (fullVisible.value) {
                        BrowserChrome(
                            hazeState = hazeState,
                            canGoBack = canGoBackState.value,
                            onBack = ::goBack,
                            onReload = ::reload,
                            onSwitchSite = switchSite,
                            onExitFullscreen = {
                                if (fullVideo != null) endFullscreen()
                                setFullPage(false)
                            },
                        )
                    }
                }
            },
            FrameLayout.LayoutParams(-1, -1),
        )
        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
        net = WebTransport(site, settings.userAgentString)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                canGoBackState.value = view.canGoBack()
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                canGoBackState.value = view.canGoBack()
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                return !sameOrigin(request.url) || request.url.path.orEmpty().startsWith("/.koreplay/")
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val uri = request.url
                if (!sameOrigin(uri)) return null
                return try {
                    val path = uri.path.orEmpty()
                    if (path.startsWith("/.koreplay/")) bridge(request, path)
                    else if (request.isForMainFrame && request.method == "GET") document(uri)
                    else null
                } catch (failure: Exception) {
                    if (request.isForMainFrame)
                        WebTransport.message(502, "text/html",
                            "<meta charset=utf-8><meta name=viewport content='width=device-width'><p>网页加载失败，请检查网络后点击刷新。</p>")
                    else
                        WebTransport.message(502, "text/plain", "网页请求失败：" + failure.message)
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (fullVideo != null) {
                    cb.onCustomViewHidden()
                    return
                }
                fullVideo = view
                fullCallback = cb
                stage.addView(view, -1, -1)
                updateChrome()
            }
            override fun onHideCustomView() {
                endFullscreen()
            }
        }
        reload()
    }

    private fun sameOrigin(uri: Uri): Boolean = site.owns(HttpUrl.parse(uri.toString()))

    fun reload() {
        if (webView.url == null) webView.loadUrl(site.url.toString()) else webView.reload()
    }

    private fun document(uri: Uri): WebResourceResponse {
        net.fetch(uri.toString(), "GET", null, "", true).use { result ->
            if (!result.isSuccessful || !result.header("Content-Type", "").orEmpty()
                    .lowercase(Locale.ROOT).contains("text/html"))
                throw java.io.IOException()
            val html = String(WebTransport.read(result.body()!!.byteStream(), 4 * 1024 * 1024), StandardCharsets.UTF_8)
            val head = HEAD.matcher(html)
            if (!head.find()) throw java.io.IOException("页面缺少 head")
            val config = JSONObject().put("prefix", prefix).put("title", site.title)
            val css = if (legacyRaster)
                "<style>*,*::before,*::after{will-change:auto!important;backdrop-filter:none!important;-webkit-backdrop-filter:none!important;filter:none!important;scroll-behavior:auto!important}</style>"
            else ""
            val boot = "$css<script>(${PageScript.CODE})($config);</script>"
            val headers = HashMap<String, String>()
            headers["Cache-Control"] = "no-store"
            headers["Referrer-Policy"] = "strict-origin-when-cross-origin"
            for (key in listOf("Content-Security-Policy", "Permissions-Policy", "X-Content-Type-Options")) {
                result.header(key)?.let { headers[key] = it }
            }
            return WebResourceResponse("text/html", "UTF-8", 200, "OK", headers,
                ByteArrayInputStream(
                    (html.substring(0, head.end()) + boot + html.substring(head.end()))
                        .toByteArray(StandardCharsets.UTF_8)))
        }
    }

    private fun bridge(request: WebResourceRequest, path: String): WebResourceResponse {
        if (closed || request.isForMainFrame || !path.startsWith(prefix) || request.method != "GET")
            return WebTransport.message(403, "text/plain", "Forbidden")
        val route = path.substring(prefix.length)
        if (route == "webResource") {
            val url = request.url.getQueryParameter("url")
            val h = request.url.getQueryParameter("headers")
            val data = JSONObject().put("url", url).put("headers", JSONObject(h ?: "{}"))
            return net.relay(data, true, request.requestHeaders["Range"], origin + prefix.substring(1))
        }
        var header: String? = null
        for ((key, value) in request.requestHeaders) if (key.equals("X-Webpages-Call", true)) header = value
        if (header == null || header.length > 96000) return WebTransport.message(400, "text/plain", "Invalid request")
        val data = JSONObject(String(Base64.decode(header, Base64.DEFAULT), StandardCharsets.UTF_8))
        if (route == "req") return net.relay(data, false, null, origin + prefix.substring(1))
        if (route != "action") return WebTransport.message(404, "text/plain", "Unknown request")
        val op = data.getString("op")
        val raw = data.optString("url")
        if (op == "push" || op == "direct") {
            if (raw.isEmpty() || raw.length > 32000 || raw.contains("@Headers=") || raw.contains(Regex("(?s).*[\\r\\n].*")))
                return WebTransport.message(422, "text/plain", "播放地址无效")
            val address = HttpUrl.parse(raw)
            if (op == "direct" && !net.playbackTarget(address)) return WebTransport.message(422, "text/plain", "直链地址无效")
            if (op == "push" && address == null && !raw.startsWith("magnet:?xt=") && !raw.startsWith("ed2k://"))
                return WebTransport.message(422, "text/plain", "不支持此分享地址")
        }
        val task = FutureTask { !closed && apply(op, data) }
        if (!stage.post(task)) return WebTransport.message(410, "text/plain", "页面已关闭")
        val accepted: Boolean
        try {
            accepted = task.get(4, TimeUnit.SECONDS)
        } finally {
            task.cancel(false)
        }
        return if (accepted) WebTransport.message(200, "application/json", "true")
        else WebTransport.message(422, "text/plain", "应用未处理该操作")
    }

    private fun apply(op: String, d: JSONObject): Boolean {
        when (op) {
            "push" -> {
                val share = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .setPackage(host.packageName)
                    .putExtra(Intent.EXTRA_TEXT, d.optString("url"))
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                try {
                    host.startActivity(share)
                } catch (e: ActivityNotFoundException) {
                    toast("无法打开推送接口")
                    return false
                }
            }
            "direct" -> {
                val filtered = JSONObject()
                val headers = d.optJSONObject("headers")
                if (headers != null) {
                    val keys = headers.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = headers.optString(key)
                        if (!key.matches(Regex("(?i)Referer|Origin|User-Agent|Cookie|Accept|Accept-Language|Authorization"))
                            || value.contains("\r") || value.contains("\n")) continue
                        try {
                            filtered.put(key, value)
                        } catch (e: JSONException) {
                            return false
                        }
                    }
                }
                var title = d.optString("title").replace(Regex("[\\p{Cntrl}$]"), " ").trim()
                if (title.isEmpty()) title = site.title
                val directUrl = d.optString("url") + "@Headers=" + Uri.encode(filtered.toString()) + "@"
                nav.openVod("push_fallback", "$title$$directUrl", title, "")
            }
            "search" -> nav.openSearch(d.optString("keyword"))
            "vod" -> nav.openVod(d.optString("key"), d.optString("id"), d.optString("title"), d.optString("pic"))
            "backResult" -> finishBack(d.optInt("id"), d.optBoolean("handled"))
            "back" -> {
                if (fullPage) setFullPage(false)
                else if (webView.canGoBack()) webView.goBack()
                else switchSite()
            }
            "toast" -> toast(d.optString("text"))
            "chrome" -> if (d.optBoolean("userGesture")) setFullPage(d.optBoolean("hidden"))
            else -> return false
        }
        return true
    }

    private fun toast(msg: String) = Toast.makeText(host, msg, Toast.LENGTH_SHORT).show()

    fun goBack() {
        if (fullVideo != null) {
            endFullscreen()
            return
        }
        if (pendingBack != 0) return
        val id = ++backSequence
        pendingBack = id
        webView.evaluateJavascript("if(window.__webpagesBack)window.__webpagesBack($id);", null)
        stage.postDelayed({ finishBack(id, false) }, 500)
    }

    private fun finishBack(id: Int, handled: Boolean) {
        if (closed || pendingBack != id) return
        pendingBack = 0
        if (handled) return
        if (webView.canGoBack()) webView.goBack()
        else if (fullPage) setFullPage(false)
        else exit()
    }

    fun setFullPage(full: Boolean) {
        if (closed || fullPage == full) return
        fullPage = full
        updateChrome()
        webView.evaluateJavascript("if(window.__webpagesChrome)window.__webpagesChrome($full);", null)
    }

    fun isFull(): Boolean = fullPage || fullVideo != null

    fun attach() {
        if (!observed) {
            frame.viewTreeObserver.addOnPreDrawListener(followAnchor)
            observed = true
        }
        frame.post { syncWindow() }
    }

    fun detach() {
        if (observed && frame.viewTreeObserver.isAlive) frame.viewTreeObserver.removeOnPreDrawListener(followAnchor)
        observed = false
        releaseWindow()
    }

    fun onWindowVisibilityChanged(visibility: Int) {
        if (visibility != View.VISIBLE) releaseWindow() else frame.post { syncWindow() }
    }

    private fun updateChrome() {
        val full = fullPage || fullVideo != null
        fullVisible.value = full && !closed
        syncWindow()
    }

    private fun syncWindow() {
        if (closed || !frame.isAttachedToWindow || frame.windowVisibility != View.VISIBLE || !frame.isShown) {
            releaseWindow()
            return
        }
        val full = fullPage || fullVideo != null
        if (!full && !frame.getGlobalVisibleRect(contentBounds)) {
            releaseWindow()
            return
        }
        val existing = immersive
        if (existing == null) {
            val dialog = Dialog(host, android.R.style.Theme_Material_NoActionBar)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setCanceledOnTouchOutside(false)
            dialog.setCancelable(false)
            dialog.setOnKeyListener { _, key, event ->
                if (key != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_UP) goBack()
                true
            }
            (stage.parent as? ViewGroup)?.removeView(stage)
            dialog.setContentView(stage)
            val w = dialog.window!!
            w.setBackgroundDrawable(ColorDrawable(surfaceColor))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            )
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false)
            immersive = dialog
            applyWindowBounds(full, true)
            dialog.show()
            w.decorView.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
                if (focused && immersive === dialog && shownFullscreen) applySystemBars(w, true)
            }
            if (full) applySystemBars(w, true)
        } else {
            applyWindowBounds(full, false)
        }
    }

    private fun applyWindowBounds(full: Boolean, first: Boolean) {
        val window = immersive!!.window!!
        val lp = window.attributes
        val x = if (full) 0 else contentBounds.left
        val y = if (full) 0 else contentBounds.top
        val width = if (full) -1 else contentBounds.width()
        val height = if (full) -1 else contentBounds.height()
        if (!first && full == shownFullscreen && lp.x == x && lp.y == y && lp.width == width && lp.height == height) return
        val modeChanged = first || shownFullscreen != full
        shownFullscreen = full
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            if (modeChanged && (first || full)) {
                val hostInsets = frame.rootWindowInsets
                normalVisibleBars = WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                if (hostInsets != null) {
                    if (!hostInsets.isVisible(WindowInsets.Type.statusBars())) normalVisibleBars = normalVisibleBars and WindowInsets.Type.statusBars().inv()
                    if (!hostInsets.isVisible(WindowInsets.Type.navigationBars())) normalVisibleBars = normalVisibleBars and WindowInsets.Type.navigationBars().inv()
                }
            }
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        lp.gravity = Gravity.TOP or Gravity.LEFT
        lp.x = x
        lp.y = y
        lp.width = width
        lp.height = height
        window.attributes = lp
        if (modeChanged) applySystemBars(window, full)
    }

    private fun applySystemBars(window: Window, full: Boolean) {
        val decor = window.decorView
        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController ?: return
            val bars = WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
            controller.systemBarsBehavior = if (full) WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            else WindowInsetsController.BEHAVIOR_DEFAULT
            if (full) controller.hide(bars)
            else {
                controller.show(normalVisibleBars)
                controller.hide(bars and normalVisibleBars.inv())
            }
        } else {
            @Suppress("DEPRECATION")
            val hostFlags = frame.rootView.systemUiVisibility
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = if (full)
                hostFlags or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            else hostFlags
        }
    }

    private fun releaseWindow() {
        val old = immersive ?: return
        immersive = null
        val parent = stage.parent
        if (parent is ViewGroup) parent.removeView(stage)
        old.dismiss()
        if (!closed && stage.parent == null) frame.addView(stage, FrameLayout.LayoutParams(-1, -1))
    }

    private fun endFullscreen() {
        val video = fullVideo ?: return
        stage.removeView(video)
        fullVideo = null
        val cb = fullCallback
        fullCallback = null
        updateChrome()
        cb?.onCustomViewHidden()
    }

    fun close() {
        closed = true
        pendingBack = 0
        fullPage = false
        endFullscreen()
        updateChrome()
        net.close()
        webView.stopLoading()
        stage.removeView(webView)
        webView.destroy()
        owners.destroy()
    }
}

/** Plain FrameLayout wrapper so [BrowserController] gets attach/detach/visibility callbacks. */
private class HostFrame(context: android.content.Context, private val controller: BrowserController) :
    FrameLayout(context) {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        controller.attach()
    }
    override fun onDetachedFromWindow() {
        controller.detach()
        super.onDetachedFromWindow()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        controller.onWindowVisibilityChanged(visibility)
    }
}

/**
 * Self-contained Lifecycle/ViewModelStore/SavedStateRegistry trio set directly on [BrowserController.stage]
 * and its Compose chrome child, independent of the ambient view tree. Needed because `stage` is
 * repeatedly reparented between the inline embedding and a bare fullscreen [Dialog], and a bare
 * Dialog's decor view has no ViewTree owners of its own for [ComposeView] to find.
 */
private class HostOwners : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    override val viewModelStore = ViewModelStore()
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
    init {
        controller.performAttach()
        controller.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }
    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
