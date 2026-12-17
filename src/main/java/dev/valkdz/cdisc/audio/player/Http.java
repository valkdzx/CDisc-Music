package dev.valkdz.cdisc.audio.player;

import dev.valkdz.cdisc.util.Json;
import dev.valkdz.cdisc.util.NetProxy;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class Http {

    public static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final int MAX_REDIRECTS = 8;

    private static final HttpClient CLIENT = NetProxy.apply(HttpClient.newBuilder())
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private static final HttpClient NO_REDIRECTS = NetProxy.apply(HttpClient.newBuilder())
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private Http() {
    }

    public static HttpClient client() {
        return CLIENT;
    }

    public static HttpRequest.Builder request(String url, String... headers) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT)
                .header("User-Agent", USER_AGENT);
        for (int i = 0; i + 1 < headers.length; i += 2) builder.setHeader(headers[i], headers[i + 1]);
        return builder;
    }

    public static HttpResponse<byte[]> send(HttpRequest request) throws IOException {
        return send(CLIENT, request, HttpResponse.BodyHandlers.ofByteArray());
    }

    static <T> HttpResponse<T> send(HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException {
        String proxy = NetProxy.address();
        HttpResponse<T> response;
        try {
            response = exchange(client, request, handler);
        } catch (IOException e) {
            if (proxy == null || Thread.currentThread().isInterrupted()) throw e;
            NetProxy.checkAfterFailure(request.uri().getHost());
            String message = e.getMessage();
            throw new IOException((message == null || message.isBlank() ? e.getClass().getName() : message)
                    + " (through the proxy at " + proxy + ")", e);
        }
        // The JDK returns a proxy's refusal of an HTTPS tunnel with a null body and never calls the handler.
        if (response.body() == null) {
            if (proxy != null) NetProxy.checkAfterFailure(request.uri().getHost());
            throw tunnelRefused(request.uri(), response.statusCode());
        }
        return response;
    }

    private static <T> HttpResponse<T> exchange(HttpClient client, HttpRequest request,
                                                HttpResponse.BodyHandler<T> handler) throws IOException {
        try {
            return client.send(request, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for " + request.uri().getHost(), e);
        }
    }

    private static IOException tunnelRefused(URI uri, int status) {
        String proxy = NetProxy.address();
        String hint = status == 407 && proxy != null ? " Check the proxy login in tokens.yml." : "";
        return new IOException((proxy == null ? "The local IP-version relay" : "The proxy at " + proxy)
                + " refused to open a tunnel to " + uri.getHost() + ": HTTP " + status + "." + hint);
    }

    public static HttpResponse<byte[]> get(String url, String... headers) throws IOException {
        return send(request(url, headers).GET().build());
    }

    public static HttpResponse<String> post(String url, String body, String... headers) throws IOException {
        HttpRequest request = request(url, headers)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        return send(CLIENT, request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public static byte[] bytes(String url, String... headers) throws IOException {
        HttpResponse<byte[]> response = send(request(url, headers).GET().build());
        expectOk(response, url);
        return response.body();
    }

    public static String text(String url, String... headers) throws IOException {
        return new String(bytes(url, headers), StandardCharsets.UTF_8);
    }

    public static Json json(String url, String... headers) throws IOException {
        return Json.parse(text(url, headers));
    }

    public static String redirectOf(String url, String... headers) throws IOException {
        HttpResponse<Void> response = exchange(NO_REDIRECTS, request(url, headers).GET().build(),
                HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        if (status >= 300 && status < 400) {
            String location = response.headers().firstValue("Location").orElse(null);
            return location == null ? null : URI.create(url).resolve(location).toString();
        }
        return null;
    }

    public static HttpResponse<InputStream> open(String url, long from, long to, String... headers) throws IOException {
        return open(url, from, to, null, headers);
    }

    // A guard sees every hop, so a redirect cannot lead a public link somewhere it may not go.
    public static HttpResponse<InputStream> open(String url, long from, long to, Guard guard, String... headers)
            throws IOException {
        return open(url, from, to, guard, TIMEOUT, headers);
    }

    public static HttpResponse<InputStream> open(String url, long from, long to, Guard guard, Duration timeout,
                                                 String... headers) throws IOException {
        URI target = URI.create(url);
        for (int hop = 0; ; hop++) {
            if (guard != null) guard.check(target);
            HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                    .header("User-Agent", USER_AGENT)
                    .timeout(timeout);
            for (int i = 0; i + 1 < headers.length; i += 2) builder.setHeader(headers[i], headers[i + 1]);
            if (from > 0 || to >= 0) {
                builder.header("Range", "bytes=" + from + "-" + (to >= 0 ? String.valueOf(to) : ""));
            }
            HttpResponse<InputStream> response = send(guard == null ? CLIENT : NO_REDIRECTS, builder.GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            String location = response.headers().firstValue("Location").orElse(null);
            if (guard == null || status < 300 || status >= 400 || location == null) return response;
            response.body().close();
            if (hop >= MAX_REDIRECTS) throw new IOException("Too many redirects from " + url);
            target = target.resolve(location);
        }
    }

    public interface Guard {
        void check(URI target) throws IOException;
    }

    public static void expectOk(HttpResponse<?> response, String what) throws IOException {
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new IOException("HTTP " + status + " from " + URI.create(response.request().uri().toString()).getHost()
                    + (what == null ? "" : " for " + shorten(what)));
        }
    }

    private static String shorten(String url) {
        int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query);
    }
}
