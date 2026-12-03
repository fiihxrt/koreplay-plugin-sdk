package com.github.tvbox.osc.mobile.ext.webpages;

import android.app.Dialog;
import android.content.*;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import com.github.tvbox.osc.mobile.extension.ExtensionNavigator;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import okhttp3.HttpUrl;
import okhttp3.Response;
import org.json.*;

final class BrowserPanel extends LinearLayout {
    private final WebView web;
    private final boolean legacyRaster;
    private final FrameLayout frame;
    private final ReaderStyle style;
    private final Runnable switchSite;
    private final Sites.Site site;
    private final ExtensionNavigator nav;
    private final Runnable exit;
    private final WebTransport net;
    private final String prefix = "/.koreplay/" + UUID.randomUUID() + "/";
    private final String origin;
    private final View ball;
    private android.widget.PopupWindow controls;
    private Dialog immersive;
    private final Rect contentBounds = new Rect();
    private final ViewTreeObserver.OnPreDrawListener followAnchor = () -> {
        syncWindow();
        return true;
    };
    private boolean observed, shownFullscreen;
    private int normalVisibleBars;
    private boolean fullPage;
    private int backSequence, pendingBack;
    private float ballHeight = 0.62f;
    private boolean ballRight = true;
    private volatile boolean closed;
    private View fullVideo;
    private WebChromeClient.CustomViewCallback fullCallback;
    private static final Pattern HEAD = Pattern.compile("<head(?:\\s[^>]*)?>", Pattern.CASE_INSENSITIVE);

    BrowserPanel(Context c, Sites.Site site, ExtensionNavigator nav, ReaderStyle style, Runnable switchSite,
        Runnable exit) {
        super(c);
        this.site = site;
        this.nav = nav;
        this.style = style;
        this.switchSite = switchSite;
        this.exit = exit;
        origin = site.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString();
        setOrientation(VERTICAL);
        setBackgroundColor(style.surface);
        frame = new FrameLayout(c);
        addView(frame, new LayoutParams(-1, 0, 1));
        web = new WebView(c) {
            @Override
            public boolean onTouchEvent(MotionEvent event) {
                ViewParent parent = getParent();
                if (parent != null && event.getActionMasked() == MotionEvent.ACTION_DOWN)
                    parent.requestDisallowInterceptTouchEvent(true);
                boolean handled = super.onTouchEvent(event);
                if (parent != null
                    && (event.getActionMasked() == MotionEvent.ACTION_UP
                        || event.getActionMasked() == MotionEvent.ACTION_CANCEL))
                    parent.requestDisallowInterceptTouchEvent(false);
                return handled;
            }
        };
        android.content.pm.PackageInfo provider = WebView.getCurrentWebViewPackage();
        String version = provider == null ? "" : provider.versionName;
        int major = 0;
        if (version != null)
            try {
                major = Integer.parseInt(version.split("\\.", 2)[0]);
            } catch (NumberFormatException ignored) {
            }
        String abi = android.os.Build.SUPPORTED_ABIS[0];
        legacyRaster = abi.startsWith("x86") && major > 0 && major <= 110;
        // Retain accelerated scrolling; large translucent web layers are reduced in the injected legacy
        // stylesheet.
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        frame.addView(web, -1, -1);
        ball = createBall(c);
        ball.setVisibility(GONE);
        frame.addView(ball, new FrameLayout.LayoutParams(Sites.dp(c, 48), Sites.dp(c, 48)));
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> positionBall());
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        net = new WebTransport(site, settings.getUserAgentString());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame())
                    return false;
                return !sameOrigin(request.getUrl()) || request.getUrl().getPath().startsWith("/.koreplay/");
            }
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!sameOrigin(uri))
                    return null;
                try {
                    String path = uri.getPath();
                    if (path.startsWith("/.koreplay/"))
                        return bridge(request, path);
                    if (request.isForMainFrame() && request.getMethod().equals("GET"))
                        return document(uri);
                } catch (Exception failure) {
                    if (request.isForMainFrame())
                        return WebTransport.message(502, "text/html",
                            "<meta charset=utf-8><meta name=viewport content='width=device-width'><p>网页加载失败，请检查网络后点刷新。</p>");
                    return WebTransport.message(502, "text/plain", "网页请求失败：" + failure.getMessage());
                }
                return null;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                if (fullVideo != null) {
                    cb.onCustomViewHidden();
                    return;
                }
                fullVideo = view;
                fullCallback = cb;
                frame.addView(view, -1, -1);
                ball.bringToFront();
                updateChrome();
            }
            @Override
            public void onHideCustomView() {
                endFullscreen();
            }
        });
        reload();
    }
    private boolean sameOrigin(Uri uri) {
        return site.owns(HttpUrl.parse(uri.toString()));
    }
    void reload() {
        if (web.getUrl() == null)
            web.loadUrl(site.url.toString());
        else
            web.reload();
    }
    private WebResourceResponse document(Uri uri) throws Exception {
        try (Response result = net.fetch(uri.toString(), "GET", null, "", true)) {
            if (!result.isSuccessful()
                || !result.header("Content-Type", "").toLowerCase(Locale.ROOT).contains("text/html"))
                throw new java.io.IOException();
            String html =
                new String(WebTransport.read(result.body().byteStream(), 4 * 1024 * 1024), StandardCharsets.UTF_8);
            Matcher head = HEAD.matcher(html);
            if (!head.find())
                throw new java.io.IOException("页面缺少 head");
            JSONObject config = new JSONObject().put("prefix", prefix).put("title", site.title);
            String css = legacyRaster
                ? "<style>*,*::before,*::after{will-change:auto!important;backdrop-filter:none!important;-webkit-backdrop-filter:none!important;filter:none!important;scroll-behavior:auto!important}</style>"
                : "";
            String boot = css + "<script>(" + PageScript.CODE + ")(" + config + ");</script>";
            // Insert before the site's first feature detection. Keep the site's actual origin for its scripts and
            // storage.
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-store");
            headers.put("Referrer-Policy", "strict-origin-when-cross-origin");
            for (String key :
                Arrays.asList("Content-Security-Policy", "Permissions-Policy", "X-Content-Type-Options")) {
                String value = result.header(key);
                if (value != null)
                    headers.put(key, value);
            }
            return new WebResourceResponse("text/html", "UTF-8", 200, "OK", headers,
                new java.io.ByteArrayInputStream(
                    (html.substring(0, head.end()) + boot + html.substring(head.end()))
                        .getBytes(StandardCharsets.UTF_8)));
        }
    }
    private WebResourceResponse bridge(WebResourceRequest request, String path) throws Exception {
        if (closed || request.isForMainFrame() || !path.startsWith(prefix) || !"GET".equals(request.getMethod()))
            return WebTransport.message(403, "text/plain", "Forbidden");
        String route = path.substring(prefix.length());
        if (route.equals("webResource")) {
            String url = request.getUrl().getQueryParameter("url"),
                   h = request.getUrl().getQueryParameter("headers");
            JSONObject data =
                new JSONObject().put("url", url).put("headers", new JSONObject(h == null ? "{}" : h));
            return net.relay(data, true, request.getRequestHeaders().get("Range"), origin + prefix.substring(1));
        }
        String header = null;
        for (Map.Entry<String, String> h : request.getRequestHeaders().entrySet())
            if (h.getKey().equalsIgnoreCase("X-Webpages-Call"))
                header = h.getValue();
        if (header == null || header.length() > 96000)
            return WebTransport.message(400, "text/plain", "Invalid request");
        JSONObject data =
            new JSONObject(new String(Base64.decode(header, Base64.DEFAULT), StandardCharsets.UTF_8));
        if (route.equals("req"))
            return net.relay(data, false, null, origin + prefix.substring(1));
        if (!route.equals("action"))
            return WebTransport.message(404, "text/plain", "Unknown request");
        String op = data.getString("op");
        String raw = data.optString("url");
        if (op.equals("push") || op.equals("direct")) {
            if (raw.isEmpty() || raw.length() > 32000 || raw.contains("@Headers=")
                || raw.matches("(?s).*[\\r\\n].*"))
                return WebTransport.message(422, "text/plain", "播放地址无效");
            HttpUrl address = HttpUrl.parse(raw);
            if (op.equals("direct") && !net.playbackTarget(address))
                return WebTransport.message(422, "text/plain", "直链地址无效");
            // Parsing and provider selection belong to the host. The bridge never fetches a share link.
            if (op.equals("push") && address == null && !raw.startsWith("magnet:?xt=")
                && !raw.startsWith("ed2k://"))
                return WebTransport.message(422, "text/plain", "不支持此分享地址");
        }
        java.util.concurrent.FutureTask<Boolean> task =
            new java.util.concurrent.FutureTask<>(() -> !closed && apply(op, data));
        if (!post(task))
            return WebTransport.message(410, "text/plain", "页面已关闭");
        boolean accepted;
        try {
            accepted = task.get(4, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            task.cancel(false);
        }
        return accepted ? WebTransport.message(200, "application/json", "true")
                        : WebTransport.message(422, "text/plain", "应用未处理该操作");
    }
    private boolean apply(String op, JSONObject d) {
        switch (op) {
            case "push":
                Intent share = new Intent(Intent.ACTION_SEND)
                                   .setType("text/plain")
                                   .setPackage(getContext().getPackageName())
                                   .putExtra(Intent.EXTRA_TEXT, d.optString("url"))
                                   .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                try {
                    getContext().startActivity(share);
                } catch (ActivityNotFoundException e) {
                    toast("无法打开推送接口");
                    return false;
                }
                break;
            case "direct":
                JSONObject filtered = new JSONObject();
                JSONObject headers = d.optJSONObject("headers");
                if (headers != null) {
                    for (Iterator<String> keys = headers.keys(); keys.hasNext();) {
                        String key = keys.next();
                        String value = headers.optString(key);
                        if (!key.matches(
                                "(?i)Referer|Origin|User-Agent|Cookie|Accept|Accept-Language|Authorization")
                            || value.contains("\r") || value.contains("\n"))
                            continue;
                        try {
                            filtered.put(key, value);
                        } catch (JSONException e) {
                            return false;
                        }
                    }
                }
                String title = d.optString("title").replaceAll("[\\p{Cntrl}$]", " ").trim();
                if (title.isEmpty())
                    title = site.title;
                String directUrl = d.optString("url") + "@Headers=" + Uri.encode(filtered.toString()) + "@";
                nav.openVod("push_fallback", title + "$" + directUrl, title, "");
                break;
            case "search":
                nav.openSearch(d.optString("keyword"));
                break;
            case "vod":
                nav.openVod(d.optString("key"), d.optString("id"), d.optString("title"), d.optString("pic"));
                break;
            case "backResult":
                finishBack(d.optInt("id"), d.optBoolean("handled"));
                break;
            case "back":
                if (fullPage)
                    setFullPage(false);
                else if (web.canGoBack())
                    web.goBack();
                else
                    switchSite.run();
                break;
            case "toast":
                toast(d.optString("text"));
                break;
            case "chrome":
                if (d.optBoolean("userGesture"))
                    setFullPage(d.optBoolean("hidden"));
                break;
            default:
                return false;
        }
        return true;
    }
    private void toast(String msg) {
        Toast.makeText(getContext(), msg, Toast.LENGTH_SHORT).show();
    }
    void goBack() {
        if (fullVideo != null) {
            endFullscreen();
            return;
        }
        if (pendingBack != 0)
            return;
        int id = ++backSequence;
        pendingBack = id;
        web.evaluateJavascript("if(window.__webpagesBack)window.__webpagesBack(" + id + ");", null);
        postDelayed(() -> finishBack(id, false), 500);
    }
    private void finishBack(int id, boolean handled) {
        if (closed || pendingBack != id)
            return;
        pendingBack = 0;
        if (handled)
            return;
        if (web.canGoBack())
            web.goBack();
        else if (fullPage)
            setFullPage(false);
        else
            exit.run();
    }
    void setFullPage(boolean full) {
        if (closed || fullPage == full)
            return;
        fullPage = full;
        updateChrome();
        web.evaluateJavascript("if(window.__webpagesChrome)window.__webpagesChrome(" + full + ");", null);
    }
    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!observed) {
            getViewTreeObserver().addOnPreDrawListener(followAnchor);
            observed = true;
        }
        post(this::syncWindow);
    }
    @Override
    protected void onDetachedFromWindow() {
        if (observed && getViewTreeObserver().isAlive())
            getViewTreeObserver().removeOnPreDrawListener(followAnchor);
        observed = false;
        releaseWindow();
        super.onDetachedFromWindow();
    }
    @Override
    public void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (frame == null)
            return;
        if (visibility != VISIBLE)
            releaseWindow();
        else
            post(this::syncWindow);
    }
    private void updateChrome() {
        boolean full = fullPage || fullVideo != null;
        ball.setVisibility(full && !closed ? VISIBLE : GONE);
        positionBall();
        syncWindow();
    }
    private void syncWindow() {
        if (closed || !isAttachedToWindow() || getWindowVisibility() != VISIBLE || !isShown()) {
            releaseWindow();
            return;
        }
        boolean full = fullPage || fullVideo != null;
        if (!full && !getGlobalVisibleRect(contentBounds)) {
            releaseWindow();
            return;
        }
        // Keep a single opaque hardware surface for both modes. Rendering through the Compose
        // clip can evict Chromium tiles on physical devices as well as on emulators.
        if (immersive == null) {
            Dialog dialog = new Dialog(getContext(), android.R.style.Theme_Material_NoActionBar);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(false);
            dialog.setCancelable(false);
            dialog.setOnKeyListener((d, key, event) -> {
                if (key != KeyEvent.KEYCODE_BACK)
                    return false;
                if (event.getAction() == KeyEvent.ACTION_UP)
                    goBack();
                return true;
            });
            removeView(frame);
            dialog.setContentView(frame);
            Window w = dialog.getWindow();
            w.setBackgroundDrawable(new ColorDrawable(style.surface));
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (Build.VERSION.SDK_INT >= 30)
                w.setDecorFitsSystemWindows(false);
            immersive = dialog;
            applyWindowBounds(full, true);
            dialog.show();
            w.getDecorView().getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
                if (focused && immersive == dialog && shownFullscreen) applySystemBars(w, true);
            });
            if (full) applySystemBars(w, true);
        } else
            applyWindowBounds(full, false);
    }
    private void applyWindowBounds(boolean full, boolean first) {
        Window window = immersive.getWindow();
        WindowManager.LayoutParams lp = window.getAttributes();
        int x = full ? 0 : contentBounds.left, y = full ? 0 : contentBounds.top;
        int width = full ? -1 : contentBounds.width(), height = full ? -1 : contentBounds.height();
        if (!first && full == shownFullscreen && lp.x == x && lp.y == y && lp.width == width
            && lp.height == height)
            return;
        boolean modeChanged = first || shownFullscreen != full;
        shownFullscreen = full;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            if (modeChanged && (first || full)) {
                WindowInsets hostInsets = getRootWindowInsets();
                normalVisibleBars = WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars();
                if (hostInsets != null) {
                    if (!hostInsets.isVisible(WindowInsets.Type.statusBars())) normalVisibleBars &= ~WindowInsets.Type.statusBars();
                    if (!hostInsets.isVisible(WindowInsets.Type.navigationBars())) normalVisibleBars &= ~WindowInsets.Type.navigationBars();
                }
            }
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = x;
        lp.y = y;
        lp.width = width;
        lp.height = height;
        window.setAttributes(lp);
        if (modeChanged) applySystemBars(window, full);
    }
    private void applySystemBars(Window window, boolean full) {
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller == null) return;
            int bars = WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars();
            controller.setSystemBarsBehavior(full ? WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                : WindowInsetsController.BEHAVIOR_DEFAULT);
            if (full) controller.hide(bars);
            else {
                controller.show(normalVisibleBars);
                controller.hide(bars & ~normalVisibleBars);
            }
        } else {
            int hostFlags = getRootView().getSystemUiVisibility();
            decor.setSystemUiVisibility(full ? hostFlags | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE : hostFlags);
        }
    }
    private void releaseWindow() {
        if (immersive == null)
            return;
        Dialog old = immersive;
        immersive = null;
        if (controls != null)
            controls.dismiss();
        ViewParent parent = frame.getParent();
        if (parent instanceof ViewGroup)
            ((ViewGroup) parent).removeView(frame);
        old.dismiss();
        if (!closed && frame.getParent() == null)
            addView(frame, new LayoutParams(-1, 0, 1));
    }
    boolean isFull() {
        return fullPage || fullVideo != null;
    }
    private View createBall(Context c) {
        View handle = style.icon(c, "tools", "全屏工具", style.ink, this::showControls);
        android.graphics.drawable.GradientDrawable shell = style.rounded(c, style.surface, 24);
        shell.setStroke(Sites.dp(c, 1), style.outline);
        handle.setBackground(shell);
        handle.setAlpha(.90f);
        handle.setElevation(Sites.dp(c, 4));
        handle.setOnTouchListener(new OnTouchListener() {
            float startX, startY, x, y;
            boolean drag;
            public boolean onTouch(View v, android.view.MotionEvent e) {
                float dx = e.getRawX() - startX, dy = e.getRawY() - startY;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = e.getRawX();
                        startY = e.getRawY();
                        x = v.getX();
                        y = v.getY();
                        drag = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.hypot(dx, dy) > ViewConfiguration.get(c).getScaledTouchSlop())
                            drag = true;
                        if (drag) {
                            v.setX(Math.max(0, Math.min(x + dx, frame.getWidth() - v.getWidth())));
                            v.setY(Math.max(0, Math.min(y + dy, frame.getHeight() - v.getHeight())));
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!drag) {
                            v.performClick();
                            return true;
                        }
                    case MotionEvent.ACTION_CANCEL:
                        ballRight = v.getX() + v.getWidth() / 2f > frame.getWidth() / 2f;
                        ballHeight = v.getY() / Math.max(1f, frame.getHeight() - v.getHeight());
                        positionBall();
                        return true;
                    default:
                        return false;
                }
            }
        });
        return handle;
    }
    private void positionBall() {
        int padding = Sites.dp(getContext(), 8), size = Sites.dp(getContext(), 48);
        ball.setX(ballRight ? Math.max(padding, frame.getWidth() - size - padding) : padding);
        ball.setY(Math.max(
            padding, Math.min(frame.getHeight() - size - padding, ballHeight * (frame.getHeight() - size))));
    }
    private void showControls() {
        if (controls != null && controls.isShowing()) {
            controls.dismiss();
            return;
        }
        Context c = getContext();
        LinearLayout tray = new LinearLayout(c);
        tray.setPadding(Sites.dp(c, 5), Sites.dp(c, 4), Sites.dp(c, 5), Sites.dp(c, 4));
        tray.setBackground(style.rounded(c, style.surface, 20));
        controls = new PopupWindow(tray, Sites.dp(c, 198), Sites.dp(c, 55), true);
        controls.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        controls.setOutsideTouchable(true);
        controls.setElevation(Sites.dp(c, 8));
        tool(tray, "back", "后退", this::goBack);
        tool(tray, "refresh", "刷新", this::reload);
        tool(tray, "layers", "切换站点", switchSite);
        tool(tray, "collapse", "退出全屏", () -> {
            if (fullVideo != null)
                endFullscreen();
            setFullPage(false);
        });
        int[] at = new int[2];
        ball.getLocationInWindow(at);
        int max = frame.getWidth() - controls.getWidth() - Sites.dp(c, 8);
        int x = Math.max(Sites.dp(c, 8), Math.min(at[0] + (ball.getWidth() - controls.getWidth()) / 2, max));
        int y = at[1] > controls.getHeight() + Sites.dp(c, 12) ? at[1] - controls.getHeight() - Sites.dp(c, 8)
                                                               : at[1] + ball.getHeight() + Sites.dp(c, 8);
        controls.showAtLocation(frame, Gravity.TOP | Gravity.LEFT, x, y);
    }
    private void tool(LinearLayout row, String symbol, String label, Runnable run) {
        row.addView(style.icon(getContext(), symbol, label, style.ink, () -> {
            controls.dismiss();
            run.run();
        }), new LinearLayout.LayoutParams(0, -1, 1));
    }
    private void endFullscreen() {
        if (fullVideo == null)
            return;
        frame.removeView(fullVideo);
        fullVideo = null;
        WebChromeClient.CustomViewCallback cb = fullCallback;
        fullCallback = null;
        updateChrome();
        cb.onCustomViewHidden();
    }
    void close() {
        closed = true;
        pendingBack = 0;
        if (controls != null)
            controls.dismiss();
        fullPage = false;
        endFullscreen();
        updateChrome();
        net.close();
        web.stopLoading();
        frame.removeView(web);
        web.destroy();
    }
}
