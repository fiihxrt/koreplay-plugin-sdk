package com.github.tvbox.osc.mobile.ext.webpages;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import java.util.ArrayList;
import java.util.List;
import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Sites {
    static final class Site {
        final String title;
        final HttpUrl url;
        Site(String title, HttpUrl url) {
            this.title = title;
            this.url = url;
        }
        boolean owns(HttpUrl other) {
            return other != null && url.scheme().equals(other.scheme()) && url.host().equals(other.host())
                && url.port() == other.port();
        }
    }
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("webpages.library", Context.MODE_PRIVATE);
    }
    static HttpUrl parse(String input) {
        String value = input.trim();
        if (!value.contains("://"))
            value = "https://" + value;
        HttpUrl parsed = HttpUrl.parse(value);
        if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()
            || value.matches("(?s).*\\s.*"))
            return null;
        return parsed;
    }
    static List<Site> load(Context c) {
        List<Site> sites = new ArrayList<>();
        try {
            JSONArray stored = new JSONArray(prefs(c).getString("sites", "[]"));
            for (int i = 0; i < stored.length(); i++) {
                JSONObject item = stored.optJSONObject(i);
                if (item == null)
                    continue;
                HttpUrl url = HttpUrl.parse(item.optString("url"));
                if (url != null)
                    sites.add(new Site(item.optString("title", url.host()), url));
            }
        } catch (JSONException ignored) {
        }
        return sites;
    }
    static void save(Context c, List<Site> sites) {
        JSONArray items = new JSONArray();
        try {
            for (Site s : sites) items.put(new JSONObject().put("title", s.title).put("url", s.url.toString()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        prefs(c).edit().putString("sites", items.toString()).apply();
    }
    static void select(Context c, Site site) {
        prefs(c).edit().putString("selected", site.url.toString()).apply();
    }
    static Site selected(Context c) {
        String selected = prefs(c).getString("selected", "");
        for (Site s : load(c))
            if (s.url.toString().equals(selected))
                return s;
        return null;
    }
    static int dp(Context c, int value) {
        return Math.round(c.getResources().getDisplayMetrics().density * value);
    }
    static GradientDrawable shape(Context c, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(c, radius));
        return shape;
    }
}
