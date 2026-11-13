package dev.valkdz.cdisc.audio.player;

import dev.valkdz.cdisc.util.Json;
import dev.valkdz.cdisc.util.NetProxy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * This server's own key for each backend node, asked for once and sent with every request to it.
 *
 * <p>Not a secret of the plugin's: the plugin is open source and has none. A node issues a key to
 * whichever server asks, so that it can count what one server uses rather than what one address
 * does. A node that issues no keys answers 404 to the question and is used as before.
 */
public final class BackendKeys {

    public static final String HEADER = "X-CDisc-Token";
    static final String FILE_NAME = "backend-keys.properties";

    // A second of hashing at 20. Past this a node is asking for minutes, and playing without a key is better.
    private static final int MAX_BITS = 24;
    private static final Duration TIMEOUT = Duration.ofSeconds(6);

    // origin ("https://host[:port]") -> key
    private static final Map<String, String> KEYS = new ConcurrentHashMap<>();

    private BackendKeys() {
    }

    /** Adds the key to a request bound for a node that issued one, and to no other request. */
    public static HttpRequest.Builder apply(HttpRequest.Builder request, URI target) {
        if (KEYS.isEmpty()) return request;
        String key = KEYS.get(originOf(target));
        return key == null ? request : request.setHeader(HEADER, key);
    }

    public static String keyFor(String url) {
        try {
            return KEYS.get(originOf(URI.create(url)));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // Scheme, host and port together: a key goes back to exactly what issued it.
    static String originOf(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) return "";
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String origin = scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        boolean standard = port < 0 || (port == 443 && scheme.equals("https")) || (port == 80 && scheme.equals("http"));
        return standard ? origin : origin + ":" + port;
    }

    /**
     * Makes sure there is a working key for this node. Blocks for a few seconds at most, and only the
     * first time a server meets a node; afterwards it is one request to check the stored key.
     */
    public static void ensure(String baseUrl, Path dataFolder, Logger log) {
        URI base;
        try {
            base = URI.create(baseUrl.replaceAll("/+$", ""));
        } catch (IllegalArgumentException e) {
            return;
        }
        String origin = originOf(base);
        if (origin.isEmpty()) return;

        Path store = dataFolder.resolve(FILE_NAME);
        Properties stored = read(store);
        HttpClient http = NetProxy.apply(HttpClient.newBuilder()).connectTimeout(TIMEOUT).build();

        try {
            String known = stored.getProperty(origin);
            if (known != null && !known.isBlank()) {
                int status = http.send(HttpRequest.newBuilder(URI.create(base + "/")).timeout(TIMEOUT)
                        .header(HEADER, known).GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status == 403) {
                    // Not replaced with a fresh one: a node that revoked a key meant it.
                    KEYS.remove(origin);
                    log.warning("The backend node " + origin + " has revoked this server's key. "
                            + "Its requests go without one; ask the node's owner, or use another node.");
                    return;
                }
                if (status != 401) {
                    KEYS.put(origin, known);
                    return;
                }
                KEYS.remove(origin);
            }

            String key = register(http, base);
            if (key == null) return;
            KEYS.put(origin, key);
            stored.setProperty(origin, key);
            write(store, stored);
            log.info("Backend node " + origin + " issued this server a key (kept in " + FILE_NAME + ").");
        } catch (IOException e) {
            log.fine("No backend key for " + origin + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String register(HttpClient http, URI base) throws IOException, InterruptedException {
        URI endpoint = URI.create(base + "/register");
        HttpResponse<String> asked = http.send(HttpRequest.newBuilder(endpoint).timeout(TIMEOUT).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (asked.statusCode() != 200) return null;

        Json task = Json.parse(asked.body());
        String challenge = task.get("challenge").text();
        int bits = task.get("bits").asInt(-1);
        if (challenge == null || !challenge.matches("[0-9A-Za-z._-]{1,200}") || bits < 0 || bits > MAX_BITS) return null;

        long counter = solve(challenge, bits);
        String body = "{\"challenge\":\"" + challenge + "\",\"counter\":\"" + counter + "\"}";
        HttpResponse<String> answered = http.send(HttpRequest.newBuilder(endpoint).timeout(TIMEOUT)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (answered.statusCode() != 200) return null;

        String key = Json.parse(answered.body()).get("key").text();
        return key == null || !key.matches("[0-9A-Za-z_-]{16,200}") ? null : key;
    }

    // The smallest counter whose sha256(challenge + ':' + counter) starts with that many zero bits.
    static long solve(String challenge, int bits) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        byte[] prefix = (challenge + ":").getBytes(StandardCharsets.UTF_8);
        for (long counter = 0; ; counter++) {
            sha.update(prefix);
            if (zeroBits(sha.digest(Long.toString(counter).getBytes(StandardCharsets.UTF_8))) >= bits) return counter;
        }
    }

    static int zeroBits(byte[] digest) {
        int bits = 0;
        for (byte b : digest) {
            if (b == 0) {
                bits += 8;
                continue;
            }
            return bits + Integer.numberOfLeadingZeros(b & 0xFF) - 24;
        }
        return bits;
    }

    private static Properties read(Path store) {
        Properties stored = new Properties();
        if (!Files.isRegularFile(store)) return stored;
        try (InputStream in = Files.newInputStream(store)) {
            stored.load(in);
        } catch (IOException ignored) {
        }
        return stored;
    }

    private static void write(Path store, Properties stored) {
        try {
            Files.createDirectories(store.getParent());
            if (!Files.exists(store)) {
                try {
                    Files.createFile(store, PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")));
                } catch (UnsupportedOperationException notPosix) {
                    Files.createFile(store);
                }
            }
            try (OutputStream out = Files.newOutputStream(store)) {
                stored.store(out, "Keys CDisc backend nodes issued to this server. Delete a line to ask for a new one.");
            }
        } catch (IOException ignored) {
        }
    }

    static void rememberForTests(String origin, String key) {
        if (key == null) KEYS.remove(origin);
        else KEYS.put(origin, key);
    }
}
