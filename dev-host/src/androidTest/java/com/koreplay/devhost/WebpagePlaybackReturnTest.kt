package com.koreplay.devhost

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.os.SystemClock
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@SdkSuppress(minSdkVersion = 29)
class WebpagePlaybackReturnTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val device = InstrumentationRegistry.getInstrumentation()

    @Test fun systemBackRestoresThePageThatStartedDirectPlaybackAndPush() {
        withSite("""<html><head><title>Test</title></head><body>
            <a style="position:fixed;inset:0" href="/episodes">Episodes</a></body></html>""") { root ->
            val web = requireNotNull(liveBrowser())
            waitForJs("document.elementFromPoint(innerWidth/2, innerHeight/2)?.tagName", "\"A\"")
            val xy = app.runOnUiThread { IntArray(2).also { web.getLocationOnScreen(it) } }
            tap(xy[0] + web.width / 2f, xy[1] + web.height / 2f)
            waitForJs("location.pathname", "\"/episodes\"")
            js("window.selectedEpisode = 7") // In-memory SPA state, absent after a reload.
            for ((action, destination) in listOf(
                "fm.play('${root}video.mp4', 'Direct return test')" to "Direct return test",
                "fm.pan.play('${root}share')" to "收到推送",
            )) {
                js("void $action")
                app.waitUntil(10_000) { app.onAllNodes(hasText(destination)).fetchSemanticsNodes().isNotEmpty() }
                app.waitUntil(10_000) { liveBrowser() == null }
                device.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                waitForJs("location.pathname", "\"/episodes\"")
                assertEquals("7", js("window.selectedEpisode"))
            }
            app.waitUntil(5_000) {
                val visible = liveBrowser() ?: return@waitUntil false
                app.runOnUiThread { visible.hasWindowFocus() && visible.canGoBack() }
            }
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitForJs("location.pathname", "\"/\"")
        }
    }

    @Test fun tabSwitchKeepsTheLiveDocumentUntilExplicitRefresh() {
        val requests = AtomicInteger()
        withSite("""<html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head>
            <body style="height:600vh"><input id="draft"></body></html>""",
            onRequest = { if (it == "/episodes") requests.incrementAndGet() },
        ) {
            js("location.assign('/episodes')")
            waitForJs("location.pathname === '/episodes' && document.readyState === 'complete' && !!window.fm", "true")
            val web = requireNotNull(liveBrowser())
            js("window.selectedEpisode = 7; document.querySelector('#draft').value = 'unfinished'; scrollTo(0, 400)")
            waitForJs("scrollY > 0", "true")
            val position = js("scrollY")
            for (tab in listOf("首页", "设置", "计算器")) {
                app.onNodeWithText(tab).performClick()
                app.waitUntil(5_000) { liveBrowser() == null }
                app.onNodeWithText("网页").performClick()
                app.waitUntil(5_000) { liveBrowser() != null }
                assertSame(web, liveBrowser())
                assertEquals("\"/episodes\"", js("location.pathname"))
                assertEquals("7", js("window.selectedEpisode"))
                assertEquals("\"unfinished\"", js("document.querySelector('#draft').value"))
                assertEquals(position, js("scrollY"))
                assertEquals(1, requests.get())
            }
            app.onNodeWithContentDescription("刷新网页").performClick()
            app.waitUntil(5_000) { requests.get() == 2 }
            waitForJs("typeof window.selectedEpisode", "\"undefined\"")
        }
    }

    @Test fun navigationOverlaysLiveContentDuringScrollingAndFullscreenRoundTrips() {
        withSite("""<html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>*{margin:0} body{height:2000vh;background:#c81832}</style></head><body></body></html>""") {
            val web = requireNotNull(liveBrowser())
            val window = app.activity.window
            val bounds = app.runOnUiThread {
                assertTrue("Windowed WebView must share the navigation window", web.rootView === window.decorView)
                if (android.os.Build.SUPPORTED_ABIS.first().startsWith("arm")) {
                    assertTrue("Phones need hardware WebView rendering while embedded", web.isHardwareAccelerated)
                    assertEquals(View.LAYER_TYPE_NONE, web.layerType)
                }
                val xy = IntArray(2).also { web.getLocationInWindow(it) }
                Rect(xy[0], xy[1], xy[0] + web.width, xy[1] + web.height)
            }
            val nav = app.onNodeWithText("设置").fetchSemanticsNode().boundsInWindow.center
            assertTrue("Web content must extend behind the bottom navigation", bounds.contains(nav.x.toInt(), nav.y.toInt()))
            val frame = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888)
            try {
                val handler = Handler(Looper.getMainLooper())
                fun capture() {
                    // Sample successive display frames, including the fling after ACTION_UP.
                    val frameTime = ArrayBlockingQueue<Long>(1)
                    handler.post { android.view.Choreographer.getInstance().postFrameCallback { frameTime.offer(it) } }
                    checkNotNull(frameTime.poll(2, TimeUnit.SECONDS))
                    val status = ArrayBlockingQueue<Int>(1)
                    PixelCopy.request(window, bounds, frame, { status.offer(it) }, handler)
                    assertEquals(PixelCopy.SUCCESS, status.poll(2, TimeUnit.SECONDS))
                }
                fun tint(x: Int, y: Int): Int {
                    val color = frame.getPixel(x, y)
                    return Color.red(color) - Color.blue(color)
                }
                val navRow = ((nav.y - bounds.top) * frame.height / bounds.height()).toInt()
                app.waitUntil(5_000) { capture(); tint(32, 40) > 100 }
                repeat(30) {
                    capture()
                    assertTrue("Idle page flashed", tint(32, 40) > 100 && tint(1, navRow) > 100)
                }
                val redUnderBar = tint(32, navRow)
                js("document.body.style.background = '#184fc8'")
                app.waitUntil(5_000) { capture(); tint(32, 40) < -100 && redUnderBar - tint(32, navRow) > 25 }

                js("document.body.style.background = 'repeating-linear-gradient(#c81832 0px, #c81832 150px, #184fc8 150px, #184fc8 300px)'")
                val x = bounds.centerX().toFloat()
                repeat(3) {
                    val down = SystemClock.uptimeMillis()
                    for (step in 0..36) {
                        if (step <= 20) {
                            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 20 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                            val y = bounds.top + bounds.height() * (0.72f - step * 0.023f)
                            val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                            ev.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                            device.uiAutomation.injectInputEvent(ev, false)
                            ev.recycle()
                        }
                        capture()
                        for (row in 5..navRow step 3) {
                            // The outer gutter beside the capsule is also live webpage content.
                            for (col in if (row < navRow - 12) listOf(1, 16, 32, 48, 62) else listOf(1)) {
                                val pixel = frame.getPixel(col, row)
                                val chroma = maxOf(Color.red(pixel), Color.blue(pixel)) - Color.green(pixel)
                                assertTrue("Blank webpage tile at ($col,$row), sample $step: ${Integer.toHexString(pixel)}", chroma > 40)
                            }
                        }
                    }
                }
                assertTrue("The swipes must actually scroll the page", (js("scrollY")?.toDoubleOrNull() ?: 0.0) > 100)
                repeat(3) {
                    app.onNodeWithContentDescription("进入全屏").performClick()
                    app.waitUntil(5_000) { app.runOnUiThread { web.rootView !== window.decorView && web.hasWindowFocus() } }
                    device.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    app.waitUntil(5_000) { app.runOnUiThread { web.rootView === window.decorView && web.hasWindowFocus() } }
                    app.waitUntil(5_000) { capture(); Color.green(frame.getPixel(1, navRow)) < 120 }
                }
                tap(nav.x, nav.y)
                app.waitUntil(5_000) { app.onAllNodes(hasText("计算器 Demo")).fetchSemanticsNodes().isNotEmpty() }
            } finally { frame.recycle() }
        }
    }

    private fun tap(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            device.uiAutomation.injectInputEvent(event, true)
            event.recycle()
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(50)
        }
    }

    private fun withSite(html: String, onRequest: (String) -> Unit = {}, test: (String) -> Unit) {
        val server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                onRequest(session.uri)
                return newFixedLengthResponse(Response.Status.OK, "text/html", html)
            }
        }
        val prefs = app.activity.getSharedPreferences("webpages.library", Context.MODE_PRIVATE)
        val keys = listOf("sites", "selected", "default")
        val previous = keys.associateWith { prefs.getString(it, null) }
        server.start()
        try {
            val root = "http://127.0.0.1:${server.listeningPort}/"
            val site = JSONObject().put("title", "Web test").put("url", root)
            prefs.edit().putString("sites", JSONArray().put(site).toString()).putString("default", root).commit()
            app.onNodeWithText("网页").performClick()
            waitForJs("document.readyState === 'complete' && !!window.fm", "true")
            test(root)
        } finally {
            prefs.edit().apply { previous.forEach { (key, value) -> putString(key, value) } }.commit()
            server.stop()
        }
    }

    private fun liveBrowser(): WebView? {
        fun find(view: View): WebView? {
            if (view is WebView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        return app.runOnUiThread { WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::find) }
    }

    private fun js(expression: String): String? {
        val web = liveBrowser() ?: return null
        val result = ArrayBlockingQueue<String>(1)
        app.runOnUiThread { web.evaluateJavascript(expression) { result.offer(it ?: "null") } }
        return result.poll(2, TimeUnit.SECONDS)
    }

    private fun waitForJs(expression: String, expected: String) {
        app.waitUntil(10_000) { js(expression) == expected }
    }
}
