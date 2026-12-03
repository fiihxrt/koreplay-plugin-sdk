package com.github.tvbox.osc.mobile.ext.webpages;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.github.tvbox.osc.mobile.extension.ExtensionNavigator;
import java.util.*;
import okhttp3.HttpUrl;

final class SiteLibrary extends LinearLayout {
    private final ReaderStyle style;
    private final ExtensionNavigator nav;
    private final List<Sites.Site> sites;
    private final SharedPreferences prefs;
    private String defaultUrl;
    private Sites.Site active;
    private BrowserPanel browser;
    private Dialog sheet;
    private Runnable parentBack;
    private boolean closed;
    private final TextView siteName;
    private final LinearLayout bar;
    private final FrameLayout body;
    SiteLibrary(Context c, ReaderStyle style, ExtensionNavigator nav) {
        super(c);
        this.style = style;
        this.nav = nav;
        sites = Sites.load(c);
        prefs = c.getSharedPreferences("webpages.library", Context.MODE_PRIVATE);
        defaultUrl = prefs.getString("default", "");
        setOrientation(VERTICAL);
        setBackgroundColor(style.surface);
        bar = new LinearLayout(c);
        bar.setPadding(dp(12), 0, dp(6), 0);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        addView(bar, -1, dp(54));
        LinearLayout selector = new LinearLayout(c);
        selector.setGravity(Gravity.CENTER_VERTICAL);
        style.touch(selector, Color.TRANSPARENT, 16);
        selector.setOnClickListener(v -> showSites());
        selector.setContentDescription("切换站点");
        ReaderStyle.Glyph badge = style.icon(c, "globe", null, style.accent, null);
        badge.setBackground(style.rounded(c, style.tint, 11));
        selector.addView(badge, dp(34), dp(34));
        siteName = style.text(c, "网页", 19, style.ink, true);
        siteName.setPadding(dp(10), 0, 0, 0);
        selector.addView(siteName, new LayoutParams(-2, -2));
        selector.addView(style.icon(c, "down", null, style.muted, null), dp(26), dp(40));
        bar.addView(selector, new LayoutParams(-2, dp(46)));
        bar.addView(new View(c), new LayoutParams(0, 1, 1));
        bar.addView(style.icon(c, "refresh", "刷新网页", style.ink, () -> {
            if (browser != null)
                browser.reload();
        }), dp(44), dp(46));
        bar.addView(style.icon(c, "expand", "进入全屏", style.ink, () -> {
            if (browser != null)
                browser.setFullPage(true);
        }), dp(44), dp(46));
        View line = new View(c);
        line.setBackgroundColor(style.outline);
        addView(line, -1, 1);
        body = new FrameLayout(c);
        addView(body, new LayoutParams(-1, 0, 1));
        Sites.Site first = find(defaultUrl);
        if (first == null)
            first = Sites.selected(c);
        if (first == null && !sites.isEmpty())
            first = sites.get(0);
        display(first);
    }
    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int maximum = Math.max(dp(58), MeasureSpec.getSize(widthSpec) - dp(192));
        if (siteName.getMaxWidth() != maximum)
            siteName.setMaxWidth(maximum);
        super.onMeasure(widthSpec, heightSpec);
    }
    private int dp(int n) {
        return Sites.dp(getContext(), n);
    }
    private Sites.Site find(String url) {
        for (Sites.Site s : sites)
            if (s.url.toString().equals(url))
                return s;
        return null;
    }
    private void setDefault(Sites.Site s) {
        defaultUrl = s == null ? "" : s.url.toString();
        prefs.edit().putString("default", defaultUrl).apply();
    }
    private void loadSelection() {
        Sites.Site s = Sites.selected(getContext());
        if (s == null)
            s = find(defaultUrl);
        if (s == null && !sites.isEmpty())
            s = sites.get(0);
        display(s);
    }
    private void display(Sites.Site site) {
        if (browser != null && site != null && active != null && active.url.equals(site.url)
            && active.title.equals(site.title))
            return;
        boolean reopenFull = browser != null && browser.isFull();
        if (browser != null) {
            browser.close();
            browser = null;
        }
        body.removeAllViews();
        active = site;
        siteName.setText(site == null ? "网页" : site.title);
        for (int i = bar.getChildCount() - 2; i < bar.getChildCount(); i++) {
            View action = bar.getChildAt(i);
            action.setEnabled(site != null);
            action.setAlpha(site != null ? 1f : 0.28f);
        }
        if (site != null) {
            Sites.select(getContext(), site);
            if (defaultUrl.isEmpty() || find(defaultUrl) == null)
                setDefault(site);
            browser = new BrowserPanel(getContext(), site, nav, style, this::showSites, this::fallbackBack);
            body.addView(browser, -1, -1);
            if (reopenFull)
                browser.setFullPage(true);
            return;
        }
        Context c = getContext();
        LinearLayout empty = new LinearLayout(c);
        empty.setOrientation(VERTICAL);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), 0, dp(24), dp(40));
        body.addView(empty, -1, -1);
        View globe = style.icon(c, "globe", null, style.accent, null);
        globe.setBackground(style.rounded(c, style.tint, 19));
        empty.addView(globe, dp(58), dp(58));
        TextView title = style.text(c, "添加第一个网页", 22, style.ink, true);
        title.setPadding(0, dp(18), 0, dp(7));
        empty.addView(title);
        empty.addView(style.text(c, "支持单个链接，也可以每行粘贴一个。", 14, style.muted, false));
        TextView add = style.text(c, "添加网页", 16, style.accent, true);
        add.setGravity(Gravity.CENTER);
        style.touch(add, style.tint, 24);
        add.setOnClickListener(v -> edit(-1));
        LayoutParams size = new LayoutParams(dp(120), dp(44));
        size.topMargin = dp(22);
        empty.addView(add, size);
    }
    void setParentBack(Runnable fallback) {
        parentBack = fallback;
    }
    void back() {
        if (browser == null)
            fallbackBack();
        else
            browser.goBack();
    }
    private void fallbackBack() {
        Runnable r = parentBack;

        if (r != null)
            r.run();
    }
    void close() {
        closed = true;
        if (sheet != null)
            sheet.dismiss();
        if (browser != null) {
            browser.close();
            browser = null;
        }
    }
    private void dismissSheet() {
        if (sheet != null)
            sheet.dismiss();
    }
    private LinearLayout newSheet(String heading, boolean addButton) {
        dismissSheet();
        Context c = getContext();
        sheet = new Dialog(c);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(c);
        panel.setOrientation(VERTICAL);
        panel.setPadding(dp(16), dp(9), dp(16), dp(16));
        panel.setBackground(style.rounded(c, style.surface, 24));
        View grip = new View(c);
        grip.setBackground(style.rounded(c, style.outline, 3));
        LayoutParams mark = new LayoutParams(dp(32), dp(4));
        mark.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(grip, mark);
        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(8), 0, 0);
        panel.addView(header, -1, dp(56));
        header.addView(style.text(c, heading, 20, style.ink, true), new LayoutParams(0, -2, 1));
        if (addButton) {
            TextView add = style.text(c, "＋ 添加", 14, style.accent, true);
            add.setGravity(Gravity.CENTER);
            style.touch(add, style.tint, 18);
            add.setOnClickListener(v -> {
                dismissSheet();
                edit(-1);
            });
            header.addView(add, dp(76), dp(36));
        }
        sheet.setContentView(panel);
        return panel;
    }
    private void present() {
        Window w = sheet.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);
        w.setDimAmount(.32f);
        w.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels, dp(560)), -2);
        sheet.show();
    }
    private void showSites() {
        if (closed)
            return;
        Context c = getContext();
        LinearLayout panel = newSheet("切换站点", true);
        ScrollView scroller = new ScrollView(c);
        int height = Math.min(sites.size() * dp(58), getResources().getDisplayMetrics().heightPixels / 2);
        panel.addView(scroller, -1, height);
        LinearLayout entries = new LinearLayout(c);
        entries.setOrientation(VERTICAL);
        scroller.addView(entries);
        for (int i = 0; i < sites.size(); i++) {
            int index = i;
            Sites.Site s = sites.get(i);
            boolean selected = active != null && s.url.equals(active.url);
            LinearLayout row = new LinearLayout(c);
            row.setPadding(dp(9), 0, dp(2), 0);
            row.setGravity(Gravity.CENTER_VERTICAL);
            style.touch(row, selected ? style.tint : Color.TRANSPARENT, 13);
            row.setSelected(selected);
            row.setOnClickListener(v -> {
                dismissSheet();
                display(s);
            });
            entries.addView(row, -1, dp(58));
            row.addView(
                style.icon(c, selected ? "check" : "globe", null, selected ? style.accent : style.muted, null),
                dp(29), dp(44));
            LinearLayout labels = new LinearLayout(c);
            labels.setOrientation(VERTICAL);
            labels.setPadding(dp(8), 0, 0, 0);
            row.addView(labels, new LayoutParams(0, -2, 1));
            labels.addView(style.text(c, s.title, 16, style.ink, selected));
            if (!s.title.equals(s.url.host()))
                labels.addView(style.text(c, s.url.host(), 12, style.muted, false));
            if (s.url.toString().equals(defaultUrl))
                row.addView(style.text(c, "默认", 12, style.accent, true));
            row.addView(
                style.icon(c, "more", "管理 " + s.title, style.muted, () -> options(index)), dp(44), dp(44));
        }
        present();
    }
    private void options(int i) {
        Sites.Site s = sites.get(i);
        LinearLayout panel = newSheet(s.title, false);
        option(panel, "star", "设为默认站点", () -> {
            setDefault(s);
            showSites();
        });
        option(panel, "globe", "编辑名称和地址", () -> {
            dismissSheet();
            edit(i);
        });
        option(panel, "more", "移除站点", () -> {
            dismissSheet();
            new AlertDialog.Builder(getContext())
                .setTitle("移除“" + s.title + "”？")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除",
                    (d, w) -> {
                        sites.remove(i);
                        Sites.save(getContext(), sites);
                        if (s.url.toString().equals(defaultUrl))
                            setDefault(sites.isEmpty() ? null : sites.get(0));
                        loadSelection();
                    })
                .show();
        });
        present();
    }
    private void option(LinearLayout panel, String icon, String label, Runnable action) {
        Context c = getContext();
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        style.touch(row, Color.TRANSPARENT, 12);
        row.setOnClickListener(v -> action.run());
        row.addView(style.icon(c, icon, null, style.accent, null), dp(44), dp(44));
        row.addView(style.text(c, label, 16, style.ink, false));
        panel.addView(row, -1, dp(52));
    }
    private void edit(int index) {
        Context c = getContext();
        boolean editing = index >= 0;
        Sites.Site previous = editing ? sites.get(index) : null;
        LinearLayout fields = new LinearLayout(c);
        fields.setOrientation(VERTICAL);
        fields.setPadding(dp(22), dp(8), dp(22), 0);
        EditText name = new EditText(c);
        name.setSingleLine();
        name.setHint("名称（可选）");
        fields.addView(name);
        EditText urls = new EditText(c);
        urls.setHint(editing ? "网页地址" : "网页地址，每行一个");
        urls.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
            | (editing ? 0 : InputType.TYPE_TEXT_FLAG_MULTI_LINE));
        urls.setMinLines(editing ? 1 : 3);
        urls.setMaxLines(6);
        fields.addView(urls);
        if (editing) {
            name.setText(sites.get(index).title);
            urls.setText(sites.get(index).url.toString());
        }
        AlertDialog dialog = new AlertDialog.Builder(c)
                                 .setTitle(editing ? "编辑网页" : "添加网页")
                                 .setView(fields)
                                 .setNegativeButton("取消", null)
                                 .setPositiveButton("保存", null)
                                 .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String[] lines = urls.getText().toString().trim().split("\\r?\\n+");
            String title = name.getText().toString().trim();
            if (lines.length > 1 && (editing || !title.isEmpty())) {
                name.setError("单条链接可设置名称");
                return;
            }
            List<Sites.Site> next = new ArrayList<>(sites);
            int additions = 0;
            for (String line : lines) {
                if (line.trim().isEmpty())
                    continue;
                HttpUrl url = Sites.parse(line);
                if (url == null) {
                    urls.setError("请输入有效的 HTTP 或 HTTPS 地址");
                    return;
                }
                for (int i = 0; i < next.size(); i++)
                    if (i != index && next.get(i).url.equals(url)) {
                        url = null;
                        break;
                    }
                if (url == null)
                    continue;
                Sites.Site s = new Sites.Site(title.isEmpty() ? url.host() : title, url);
                if (editing)
                    next.set(index, s);
                else
                    next.add(s);
                additions++;
            }
            if (additions == 0) {
                urls.setError(urls.getText().toString().trim().isEmpty() ? "请输入网页地址" : "这个网页已经添加");
                return;
            }
            Sites.save(c, next);
            sites.clear();
            sites.addAll(next);
            if (!editing && active == null)
                Sites.select(c, next.get(0));
            if (editing && active != null && active.url.equals(previous.url))
                Sites.select(c, next.get(index));
            if (editing && previous.url.toString().equals(defaultUrl))
                setDefault(next.get(index));
            loadSelection();
            dialog.dismiss();
        });
    }
}
