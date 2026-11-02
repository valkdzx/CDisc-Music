package dev.valkdz.cdisc.audio.source;

import dev.valkdz.cdisc.Main;
import dev.valkdz.cdisc.util.NetProxy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Selects the fastest reachable CDisc backend node at startup. */
public final class BackendNodes {
    public record Node(String name, String url) {}
    private record Probe(Node node, boolean available, long pingMs) {}

    private final String baseUrl;
    private final String nodeName;

    public BackendNodes(Main plugin) {
        List<Node> nodes = plugin.cdiscConfig().getBackendNodes();
        int timeoutMs = plugin.cdiscConfig().getBackendNodeTimeoutMs();
        HttpClient client = NetProxy.apply(HttpClient.newBuilder())
                .connectTimeout(Duration.ofMillis(timeoutMs)).followRedirects(HttpClient.Redirect.NORMAL).build();

        List<CompletableFuture<Probe>> probes = new ArrayList<>();
        for (Node node : nodes) {
            probes.add(CompletableFuture.supplyAsync(() -> probe(client, node, timeoutMs)));
        }
        List<Probe> results = probes.stream().map(f -> {
            try { return f.get(timeoutMs + 1000L, TimeUnit.MILLISECONDS); }
            catch (Exception e) { return null; }
        }).filter(java.util.Objects::nonNull).toList();

        Probe selected = results.stream().filter(Probe::available)
                .min(Comparator.comparingLong(Probe::pingMs)).orElse(null);
        Node fallback = nodes.get(0);
        this.baseUrl = (selected == null ? fallback.url() : selected.node().url());
        this.nodeName = selected == null ? fallback.name() : selected.node().name();

        for (Probe probe : results) {
            plugin.getLogger().info("Backend node " + probe.node().name() + ": "
                    + (probe.available() ? probe.pingMs() + " ms" : "unavailable"));
        }
        plugin.getLogger().info("Backend node selected: " + nodeName + " (" + baseUrl + ")");
    }

    private static Probe probe(HttpClient client, Node node, int timeoutMs) {
        long start = System.nanoTime();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(trimSlash(node.url()) + "/"))
                    .timeout(Duration.ofMillis(timeoutMs)).GET().build();
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            long ping = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            return new Probe(node, status < 500, ping);
        } catch (Exception e) {
            return new Probe(node, false, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }
    }

    private static String trimSlash(String url) {
        String clean = url.trim();
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        return clean;
    }

    public String baseUrl() { return baseUrl; }
    public String nodeName() { return nodeName; }
}
