package com.github.tvbox.osc.mobile.ext.webpages;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.Response;
import org.junit.Test;

public class WebTransportTest {

    private static ProxySelector fixedProxy(Proxy proxy) {
        return new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return Collections.singletonList(proxy);
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            }
        };
    }

    @Test
    public void fetchSucceedsThroughLoopbackClashHttpProxy() throws Exception {
        try (ServerSocket proxyServer = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            AtomicReference<String> receivedRequestLine = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try (Socket client = proxyServer.accept()) {
                    BufferedReader reader = new BufferedReader(
                        new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                    receivedRequestLine.set(reader.readLine());
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        // Drain request headers.
                    }
                    byte[] body = "<html><head></head><body>proxied</body></html>".getBytes(StandardCharsets.UTF_8);
                    String headers = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: " + body.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                    OutputStream out = client.getOutputStream();
                    out.write(headers.getBytes(StandardCharsets.US_ASCII));
                    out.write(body);
                    out.flush();
                } catch (IOException ignored) {
                }
            });
            worker.start();

            Site site = new Site("Example", HttpUrl.parse("http://example.com/"));
            Proxy clashProxy = new Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", proxyServer.getLocalPort()));
            AtomicReference<ProxySelector> selector = new AtomicReference<>(fixedProxy(Proxy.NO_PROXY));
            WebTransport transport = new WebTransport(
                site,
                "TestAgent",
                host -> {
                    if ("127.0.0.1".equals(host))
                        return Collections.singletonList(InetAddress.getByName("127.0.0.1"));
                    throw new UnknownHostException("Local DNS unavailable for " + host);
                },
                selector::get,
                () -> false);

            // Toggle Clash proxy ON after WebTransport is already constructed.
            selector.set(fixedProxy(clashProxy));

            try (Response response = transport.fetch("http://example.com/home", "GET", null, "", true)) {
                assertEquals(200, response.code());
                assertEquals("<html><head></head><body>proxied</body></html>", response.body().string());
            }
            worker.join(3000);
            assertEquals("GET http://example.com/home HTTP/1.1", receivedRequestLine.get());
        }
    }

    @Test
    public void vpnModeAllowsClashFakeIpRangesWhileStillBlockingLoopbackAndLinkLocal() throws Exception {
        Site site = new Site("Example", HttpUrl.parse("https://example.com/"));
        Dns fakeIpDns = host -> {
            switch (host) {
                case "dual.example":
                    return Arrays.asList(
                        InetAddress.getByName("198.18.0.15"),
                        InetAddress.getByName("fc00::15"));
                case "ipv6-ula.example":
                    return Collections.singletonList(InetAddress.getByName("fdfe:dcba:9876::15"));
                case "cgnat.example":
                    return Collections.singletonList(InetAddress.getByName("100.64.0.15"));
                case "rfc1918.example":
                    return Collections.singletonList(InetAddress.getByName("172.18.0.15"));
                case "loopback.evil":
                    return Collections.singletonList(InetAddress.getByName("127.0.0.1"));
                case "metadata.evil":
                    return Collections.singletonList(InetAddress.getByName("169.254.169.254"));
                default:
                    throw new UnknownHostException(host);
            }
        };
        WebTransport transport = new WebTransport(
            site, "TestAgent", fakeIpDns, () -> fixedProxy(Proxy.NO_PROXY), () -> true);

        assertEquals(2, transport.client.dns().lookup("dual.example").size());
        assertEquals(1, transport.client.dns().lookup("ipv6-ula.example").size());
        assertEquals(1, transport.client.dns().lookup("cgnat.example").size());
        assertEquals(1, transport.client.dns().lookup("rfc1918.example").size());
        assertTrue(transport.playbackTarget(HttpUrl.parse("https://dual.example/video.m3u8")));

        try {
            transport.client.dns().lookup("loopback.evil");
            fail("Loopback DNS rebinding must remain blocked under VPN");
        } catch (UnknownHostException expected) {
            assertEquals("Private address", expected.getMessage());
        }

        try {
            transport.client.dns().lookup("metadata.evil");
            fail("Link-local DNS rebinding must remain blocked under VPN");
        } catch (UnknownHostException expected) {
            assertEquals("Private address", expected.getMessage());
        }
    }

    @Test
    public void routerOpenClashMixedIpv4FakeIpAndIpv6UlaKeepsAllowedIpWithoutVpn() throws Exception {
        Site site = new Site("Example", HttpUrl.parse("https://example.com/"));
        Dns routerDns = host -> {
            if ("example.com".equals(host)) {
                return Arrays.asList(
                    InetAddress.getByName("198.18.0.22"),
                    InetAddress.getByName("fc00::22"));
            }
            if ("mixed.evil".equals(host)) {
                return Arrays.asList(
                    InetAddress.getByName("93.184.216.34"),
                    InetAddress.getByName("192.168.1.1"));
            }
            if ("lan.evil".equals(host)) {
                return Collections.singletonList(InetAddress.getByName("192.168.1.1"));
            }
            throw new UnknownHostException(host);
        };
        WebTransport transport = new WebTransport(
            site, "TestAgent", routerDns, () -> fixedProxy(Proxy.NO_PROXY), () -> false);

        List<InetAddress> resolved = transport.client.dns().lookup("example.com");
        assertEquals(Collections.singletonList(InetAddress.getByName("198.18.0.22")), resolved);

        List<InetAddress> mixed = transport.client.dns().lookup("mixed.evil");
        assertEquals(Collections.singletonList(InetAddress.getByName("93.184.216.34")), mixed);

        try {
            transport.client.dns().lookup("lan.evil");
            fail("Pure private DNS result must be blocked without VPN");
        } catch (UnknownHostException expected) {
            assertEquals("Private address", expected.getMessage());
        }
    }

    @Test
    public void privateLiteralCrossOriginTargetsStayBlockedEvenWithHttpProxyOrVpn() throws Exception {
        Site site = new Site("Example", HttpUrl.parse("https://example.com/"));
        Proxy clashProxy = new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", 7890));
        WebTransport transport = new WebTransport(
            site,
            "TestAgent",
            host -> { throw new UnknownHostException("Local DNS unavailable"); },
            () -> fixedProxy(clashProxy),
            () -> true);

        assertFalse(transport.allowed(HttpUrl.parse("https://127.0.0.1/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://localhost/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://192.168.1.1/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://10.0.0.1/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://100.64.0.1/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://[::1]/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://[fc00::1]/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://2130706433/admin")));
        assertFalse(transport.allowed(HttpUrl.parse("https://0x7f000001/admin")));

        assertFalse(transport.playbackTarget(HttpUrl.parse("https://127.0.0.1/video.mp4")));
        assertFalse(transport.playbackTarget(HttpUrl.parse("https://192.168.1.1/video.mp4")));
        assertFalse(transport.playbackTarget(HttpUrl.parse("http://localhost/video.mp4")));

        // Public domain playback target succeeds via system HTTP proxy without requiring local DNS.
        assertTrue(transport.playbackTarget(HttpUrl.parse("https://cdn.blocked.example/video.m3u8")));
        assertTrue(transport.allowed(HttpUrl.parse("https://api.other.example/v1")));
    }

    @Test
    public void userChosenLocalSiteRemainsAllowed() throws Exception {
        Site localSite = new Site("Local", HttpUrl.parse("http://192.168.1.5:8080/"));
        WebTransport transport = new WebTransport(
            localSite,
            "TestAgent",
            host -> Collections.singletonList(InetAddress.getByName("192.168.1.5")),
            () -> fixedProxy(Proxy.NO_PROXY),
            () -> false);

        assertTrue(transport.allowed(HttpUrl.parse("http://192.168.1.5:8080/index.html")));
        assertTrue(transport.playbackTarget(HttpUrl.parse("http://192.168.1.5:8080/video.mp4")));
        assertEquals(
            Collections.singletonList(InetAddress.getByName("192.168.1.5")),
            transport.client.dns().lookup("192.168.1.5"));
    }
}
