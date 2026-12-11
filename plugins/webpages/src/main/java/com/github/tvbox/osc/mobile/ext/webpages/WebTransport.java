package com.github.tvbox.osc.mobile.ext.webpages;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import okhttp3.*;
import org.json.JSONObject;

/** One cookie-free HTTP client per open site. Every redirect goes through the same destination policy. */
final class WebTransport {
    final Site site;
    final OkHttpClient client;
    private final String agent;
    private final Dns systemDns;
    private final Supplier<ProxySelector> proxySelectorProvider;
    private final BooleanSupplier vpnActive;
    private final ThreadLocal<Set<String>> activeProxyHosts = new ThreadLocal<>();
    private volatile boolean closed;
    private static final Set<String> HEADERS = new HashSet<>(
        Arrays.asList("accept", "accept-language", "content-type", "user-agent", "referer", "origin", "range"));

    WebTransport(Context context, Site site, String agent) {
        this(site, agent, Dns.SYSTEM, ProxySelector::getDefault, () -> detectVpn(context));
    }

    WebTransport(
        Site site,
        String agent,
        Dns systemDns,
        Supplier<ProxySelector> proxySelectorProvider,
        BooleanSupplier vpnActive) {
        this.site = site;
        this.agent = agent;
        this.systemDns = systemDns;
        this.proxySelectorProvider = proxySelectorProvider;
        this.vpnActive = vpnActive;
        ProxySelector dynamicProxySelector = new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                List<Proxy> proxies = selectProxies(uri);
                Set<String> hosts = null;
                for (Proxy proxy : proxies) {
                    String host = proxyHost(proxy);
                    if (host != null) {
                        if (hosts == null)
                            hosts = new HashSet<>();
                        hosts.add(host);
                    }
                }
                if (hosts == null)
                    activeProxyHosts.remove();
                else
                    activeProxyHosts.set(hosts);
                return proxies;
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                ProxySelector delegate = proxySelectorProvider.get();
                if (delegate != null)
                    delegate.connectFailed(uri, sa, ioe);
            }
        };
        client = new OkHttpClient.Builder()
                     .followRedirects(false)
                     .followSslRedirects(false)
                     .proxySelector(dynamicProxySelector)
                     .dns(this::lookupHost)
                     .connectTimeout(10, TimeUnit.SECONDS)
                     .readTimeout(25, TimeUnit.SECONDS)
                     .build();
    }

    private List<Proxy> selectProxies(URI uri) {
        ProxySelector delegate = proxySelectorProvider.get();
        List<Proxy> proxies = null;
        if (delegate != null && uri != null) {
            try {
                proxies = delegate.select(uri);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (proxies == null || proxies.isEmpty())
            return Collections.singletonList(Proxy.NO_PROXY);
        return proxies;
    }

    private boolean usesProxy(HttpUrl url) {
        for (Proxy proxy : selectProxies(url.uri())) {
            if (proxy != null && proxy.type() != Proxy.Type.DIRECT)
                return true;
        }
        return false;
    }

    private static String proxyHost(Proxy proxy) {
        if (proxy == null || proxy.type() == Proxy.Type.DIRECT)
            return null;
        SocketAddress address = proxy.address();
        if (!(address instanceof InetSocketAddress))
            return null;
        InetSocketAddress isa = (InetSocketAddress) address;
        InetAddress inet = isa.getAddress();
        String host = inet == null ? isa.getHostName() : inet.getHostAddress();
        return host == null ? null : host.toLowerCase(Locale.ROOT);
    }

    private List<InetAddress> lookupHost(String host) throws UnknownHostException {
        if (host == null || host.isEmpty())
            throw new UnknownHostException("Empty host");
        String normalized = host.toLowerCase(Locale.ROOT);
        Set<String> proxyHosts = activeProxyHosts.get();
        if (proxyHosts != null && proxyHosts.contains(normalized))
            return systemDns.lookup(host);

        boolean chosenLocal = site.getUrl().host().equalsIgnoreCase(normalized)
            && (normalized.equals("localhost") || normalized.indexOf(':') >= 0 || normalized.matches("[0-9.]+"));
        if (chosenLocal)
            return systemDns.lookup(host);

        if (isLocalOrPrivateLiteralHost(normalized))
            throw new UnknownHostException("Private address");

        List<InetAddress> ips = systemDns.lookup(host);
        boolean vpn = vpnActive.getAsBoolean();
        List<InetAddress> allowedIps = new ArrayList<>(ips.size());
        for (InetAddress ip : ips) {
            if (vpn ? !isAlwaysBlockedAddress(ip) : !isPrivateAddress(ip))
                allowedIps.add(ip);
        }
        if (allowedIps.isEmpty())
            throw new UnknownHostException("Private address");
        return allowedIps;
    }

    static boolean isAlwaysBlockedAddress(InetAddress ip) {
        byte[] bytes = ip.getAddress();
        return ip.isAnyLocalAddress()
            || ip.isLoopbackAddress()
            || ip.isLinkLocalAddress()
            || ip.isMulticastAddress()
            || (bytes.length == 4 && (bytes[0] & 255) == 0);
    }

    static boolean isPrivateAddress(InetAddress ip) {
        if (isAlwaysBlockedAddress(ip))
            return true;
        byte[] bytes = ip.getAddress();
        return ip.isSiteLocalAddress()
            || (bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc)
            || (bytes.length == 4 && (bytes[0] & 255) == 100 && (bytes[1] & 0xc0) == 64);
    }

    static boolean isLocalOrPrivateLiteralHost(String host) {
        if (host == null || host.isEmpty())
            return true;
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]"))
            h = h.substring(1, h.length() - 1);
        if (h.equals("localhost") || h.endsWith(".localhost"))
            return true;
        byte[] ipv4 = parseIpv4Literal(h);
        if (ipv4 != null) {
            try {
                return isPrivateAddress(InetAddress.getByAddress(ipv4));
            } catch (UnknownHostException ignored) {
                return true;
            }
        }
        if (h.indexOf(':') >= 0) {
            try {
                return isPrivateAddress(InetAddress.getByName(h));
            } catch (UnknownHostException ignored) {
                return true;
            }
        }
        int lastDot = h.lastIndexOf('.');
        String lastLabel = lastDot >= 0 ? h.substring(lastDot + 1) : h;
        return lastLabel.matches("[0-9]+") || lastLabel.matches("0x[0-9a-f]+");
    }

    private static byte[] parseIpv4Literal(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4)
            return null;
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3)
                return null;
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9')
                    return null;
                value = value * 10 + (c - '0');
            }
            if (value > 255)
                return null;
            out[i] = (byte) value;
        }
        return out;
    }

    private static boolean detectVpn(Context context) {
        if (context != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    Network active = cm.getActiveNetwork();
                    if (active != null) {
                        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                        if (caps != null)
                            return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
                    }
                }
            } catch (SecurityException ignored) {
                // Hosts without ACCESS_NETWORK_STATE fall back to active TUN interface inspection.
            } catch (Throwable ignored) {
            }
        }
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback())
                    continue;
                String name = iface.getName();
                if (name != null) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (lower.startsWith("tun") || lower.startsWith("ppp")
                        || lower.startsWith("wg") || lower.startsWith("utun"))
                        return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    boolean allowed(HttpUrl url) {
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty())
            return false;
        if (site.owns(url))
            return true;
        return url.isHttps() && url.port() == 443
            && !site.getUrl().host().equalsIgnoreCase(url.host())
            && !isLocalOrPrivateLiteralHost(url.host());
    }

    boolean playbackTarget(HttpUrl target) throws UnknownHostException {
        if (target == null || !target.username().isEmpty() || !target.password().isEmpty())
            return false;
        if (site.owns(target))
            return true;
        if (site.getUrl().host().equalsIgnoreCase(target.host()) || (target.port() != 443 && target.port() != 80))
            return false;
        if (isLocalOrPrivateLiteralHost(target.host()))
            return false;
        if (usesProxy(target))
            return true;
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
            Response response;
            try {
                response = client.newCall(request.method(method, payload).build()).execute();
            } finally {
                activeProxyHosts.remove();
            }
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
    void resetConnections() {
        if (closed || client.connectionPool().idleConnectionCount() == 0)
            return;
        new Thread(() -> client.connectionPool().evictAll(), "webpages-evict").start();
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
