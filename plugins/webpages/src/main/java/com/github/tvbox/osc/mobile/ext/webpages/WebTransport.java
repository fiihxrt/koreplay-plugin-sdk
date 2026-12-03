package com.github.tvbox.osc.mobile.ext.webpages;

import android.webkit.WebResourceResponse;
import java.io.*;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import org.json.JSONObject;

/** One cookie-free HTTP client per open site. Every redirect goes through the same destination policy. */
final class WebTransport {
    final Site site;
    final OkHttpClient client;
    private final String agent;
    private volatile boolean closed;
    private static final Set<String> HEADERS = new HashSet<>(
        Arrays.asList("accept", "accept-language", "content-type", "user-agent", "referer", "origin", "range"));

    WebTransport(Site site, String agent) {
        this.site = site;
        this.agent = agent;
        client = new OkHttpClient.Builder()
                     .followRedirects(false)
                     .followSslRedirects(false)
                     .dns(host -> {
                         List<InetAddress> ips = Dns.SYSTEM.lookup(host);
                         boolean chosenLocal = site.getUrl().host().equals(host)
                             && (host.equals("localhost") || host.indexOf(':') >= 0 || host.matches("[0-9.]+"));
                         if (!chosenLocal)
                             for (InetAddress ip : ips) {
                                 byte[] bytes = ip.getAddress();
                                 if (ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                                     || ip.isSiteLocalAddress() || ip.isMulticastAddress()
                                     || (bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc)
                                     || (bytes.length == 4
                                         && ((bytes[0] & 255) == 0
                                             || ((bytes[0] & 255) == 100 && (bytes[1] & 0xc0) == 64))))
                                     throw new UnknownHostException("Private address");
                             }
                         return ips;
                     })
                     .connectTimeout(10, TimeUnit.SECONDS)
                     .readTimeout(25, TimeUnit.SECONDS)
                     .build();
    }
    boolean allowed(HttpUrl url) {
        return url != null && url.username().isEmpty() && url.password().isEmpty()
            && (site.owns(url) || (url.isHttps() && url.port() == 443 && !site.getUrl().host().equals(url.host())));
    }
    boolean playbackTarget(HttpUrl target) throws UnknownHostException {
        if (target == null || !target.username().isEmpty() || !target.password().isEmpty())
            return false;
        if (site.owns(target))
            return true;
        if (site.getUrl().host().equals(target.host()) || (target.port() != 443 && target.port() != 80))
            return false;
        client.dns().lookup(target.host());
        return true;
    }
    Response fetch(String target, String method, JSONObject headers, String body, boolean document)
        throws IOException {
        HttpUrl url = HttpUrl.parse(target);
        if (!method.equals("GET") && !method.equals("POST") && !method.equals("HEAD"))
            throw new IOException("不支持该请求方法");
        for (int redirects = 0; redirects < 6; redirects++) {
            if (closed)
                throw new IOException("页面已关闭");
            if (!allowed(url) || (document && !site.owns(url)))
                throw new IOException("不支持该地址或重定向");
            Request.Builder request = new Request.Builder().url(url).header("User-Agent", agent);
            if (headers != null) {
                for (Iterator<String> keys = headers.keys(); keys.hasNext();) {
                    String name = keys.next();
                    if (HEADERS.contains(name.toLowerCase(Locale.ROOT)))
                        request.header(name, headers.optString(name));
                }
            }
            RequestBody payload = method.equals("POST") ? RequestBody.create(null, body) : null;
            Response response = client.newCall(request.method(method, payload).build()).execute();
            if (!response.isRedirect())
                return response;
            String next = response.header("Location");
            int code = response.code();
            response.close();
            if (next == null)
                throw new IOException("重定向缺少地址");
            url = url.resolve(next);
            if (code == 303 || ((code == 301 || code == 302) && method.equals("POST")))
                method = "GET";
        }
        throw new IOException("重定向次数过多");
    }
    static byte[] read(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (out.size() + count > limit)
                throw new IOException("响应过大");
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }
    static WebResourceResponse message(int status, String mime, String value) {
        return new WebResourceResponse(mime, "UTF-8", status, status < 400 ? "OK" : "Error",
            Collections.singletonMap("Cache-Control", "no-store"),
            new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8)));
    }
    private String mediaUrl(String prefix, HttpUrl base, String path, JSONObject headers) {
        HttpUrl url = base.resolve(path);
        if (url == null || !allowed(url))
            return url == null ? path : url.toString();
        return android.net.Uri.parse(prefix + "webResource")
            .buildUpon()
            .appendQueryParameter("url", url.toString())
            .appendQueryParameter("headers", headers.toString())
            .build()
            .toString();
    }
    // Media requests use a virtual URL inside the WebView. Resolve segments, child playlists,
    // and HLS key/map attributes against the upstream playlist, retaining its request headers.
    private byte[] playlist(Response response, JSONObject headers, String prefix) throws IOException {
        String source = new String(read(response.body().byteStream(), 2 * 1024 * 1024), StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder();
        java.util.regex.Pattern attr = java.util.regex.Pattern.compile("\\bURI=\"([^\"]+)\"");
        for (String line : source.split("\\r?\\n")) {
            if (line.startsWith("#")) {
                java.util.regex.Matcher matcher = attr.matcher(line);
                StringBuffer replaced = new StringBuffer();
                while (matcher.find()) {
                    String resolved = mediaUrl(prefix, response.request().url(), matcher.group(1), headers);
                    matcher.appendReplacement(
                        replaced, java.util.regex.Matcher.quoteReplacement("URI=\"" + resolved + "\""));
                }
                matcher.appendTail(replaced);
                out.append(replaced);
            } else if (!line.trim().isEmpty())
                out.append(mediaUrl(prefix, response.request().url(), line.trim(), headers));
            out.append('\n');
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }
    WebResourceResponse relay(JSONObject options, boolean media, String range, String prefix) throws Exception {
        JSONObject headers = options.optJSONObject("headers");
        if (headers == null)
            headers = new JSONObject();
        JSONObject upstreamHeaders = new JSONObject(headers.toString());
        if (media && range != null)
            upstreamHeaders.put("Range", range);
        Response response = fetch(options.getString("url"), media ? "GET" : options.optString("method", "GET"),
            upstreamHeaders, options.optString("body"), false);
        try {
            String contentType = response.header("Content-Type", "application/octet-stream");
            String mime = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            boolean passive = (mime.startsWith("image/") && !mime.equals("image/svg+xml"))
                || mime.startsWith("audio/") || mime.startsWith("video/") || mime.contains("mpegurl")
                || mime.equals("application/octet-stream") || mime.equals("application/dash+xml");
            Map<String, String> result = new HashMap<>();
            result.put("X-Content-Type-Options", "nosniff");
            result.put("Content-Security-Policy", "sandbox; default-src 'none'");
            result.put("Cache-Control", "no-store");
            result.put("X-Media-Type", contentType);
            result.put("X-Final-Url", response.request().url().toString());
            for (String name : Arrays.asList("Content-Range", "Accept-Ranges", "Content-Length")) {
                String value = response.header(name);
                if (value != null)
                    result.put(name, value);
            }
            if (media && !passive)
                throw new IOException("该响应不是媒体资源");
            InputStream stream = response.body().byteStream();
            if (media && (mime.contains("mpegurl") || response.request().url().encodedPath().endsWith(".m3u8"))) {
                byte[] data = playlist(response, headers, prefix);
                response.close();
                stream = new ByteArrayInputStream(data);
                mime = "application/vnd.apple.mpegurl";
                result.put("Content-Length", String.valueOf(data.length));
            } else if (!media) {
                byte[] data = read(stream, 12 * 1024 * 1024);
                response.close();
                stream = new ByteArrayInputStream(data);
            }
            return new WebResourceResponse(
                media ? mime : "application/octet-stream", null, response.code(), "Upstream", result, stream);
        } catch (Exception failure) {
            response.close();
            throw failure;
        }
    }
    void close() {
        closed = true;
        // Closing pooled TLS sockets can write close_notify to the network.
        new Thread(() -> {
            client.dispatcher().cancelAll();
            client.connectionPool().evictAll();
        }, "webpages-close").start();
    }
}
