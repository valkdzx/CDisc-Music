package dev.valkdz.cdisc.audio.player;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpStreamTest {

    private static final byte[] BODY = new byte[50_000];

    static {
        for (int i = 0; i < BODY.length; i++) BODY[i] = (byte) (i * 31 + 7);
    }

    private HttpServer server;
    private String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/loop", exchange -> {
            exchange.getResponseHeaders().set("Location", "/loop");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/audio", HttpStreamTest::serveRange);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void anAddressThatOnlyRedirectsIsReplacedByAFreshOne() throws IOException {
        AtomicInteger refreshed = new AtomicInteger();
        try (HttpStream stream = new HttpStream(base + "/loop", BODY.length, 0, () -> {
            refreshed.incrementAndGet();
            return base + "/audio";
        })) {
            assertArrayEquals(BODY, readAll(stream));
        }
        assertEquals(1, refreshed.get());
    }

    @Test
    void withoutAFreshAddressTheRedirectIsReported() {
        try (HttpStream stream = new HttpStream(base + "/loop", BODY.length, 0, null)) {
            IOException failed = assertThrows(IOException.class, () -> readAll(stream));
            assertTrue(failed.getMessage().contains("302"), failed.getMessage());
            assertTrue(failed.getMessage().contains("127.0.0.1"), failed.getMessage());
        }
    }

    private static byte[] readAll(HttpStream stream) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = stream.read(buffer, 0, buffer.length)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    private static void serveRange(HttpExchange exchange) throws IOException {
        String range = exchange.getRequestHeaders().getFirst("Range");
        int from = 0;
        int to = BODY.length - 1;
        if (range != null && range.startsWith("bytes=")) {
            String[] parts = range.substring(6).split("-", -1);
            from = Integer.parseInt(parts[0]);
            if (!parts[1].isEmpty()) to = Math.min(to, Integer.parseInt(parts[1]));
        }
        exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + BODY.length);
        exchange.sendResponseHeaders(range == null ? 200 : 206, to - from + 1);
        try (OutputStream body = exchange.getResponseBody()) {
            body.write(BODY, from, to - from + 1);
        }
    }
}
