package dev.valkdz.cdisc.audio.player;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendKeysTest {

    @Test
    void zeroBitsAreCountedFromTheTop() {
        assertEquals(0, BackendKeys.zeroBits(new byte[]{(byte) 0x80, 0}));
        assertEquals(1, BackendKeys.zeroBits(new byte[]{0x40, 0}));
        assertEquals(7, BackendKeys.zeroBits(new byte[]{0x01, 0}));
        assertEquals(8, BackendKeys.zeroBits(new byte[]{0x00, (byte) 0xFF}));
        assertEquals(12, BackendKeys.zeroBits(new byte[]{0x00, 0x0F}));
        assertEquals(16, BackendKeys.zeroBits(new byte[]{0, 0}));
    }

    @Test
    void theSolutionSolvesTheChallenge() throws Exception {
        String challenge = "1794000000.0123456789abcdef.00112233445566778899aabbccddeeff";
        long counter = BackendKeys.solve(challenge, 12);
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest((challenge + ":" + counter).getBytes(StandardCharsets.UTF_8));
        assertTrue(BackendKeys.zeroBits(digest) >= 12);
    }

    @Test
    void originsAreSchemeHostAndPort() {
        assertEquals("https://node.example", BackendKeys.originOf(URI.create("https://Node.Example/audio/x?proxy=true")));
        assertEquals("https://node.example", BackendKeys.originOf(URI.create("https://node.example:443/")));
        assertEquals("http://node.example:8080", BackendKeys.originOf(URI.create("http://node.example:8080/x")));
        assertEquals("", BackendKeys.originOf(URI.create("/relative")));
    }

    @Test
    void aKeyGoesOnlyToTheNodeThatIssuedIt() {
        BackendKeys.rememberForTests("https://node.example", "cd_000000000000_secret");
        try {
            assertEquals("cd_000000000000_secret", header("https://node.example/yandex/audio/1?proxy=true"));
            assertFalse(has("https://node.example.evil.test/audio/x"));
            assertFalse(has("http://node.example/audio/x"));
            assertFalse(has("https://node.example:8443/audio/x"));
            assertFalse(has("https://rr1---sn-x.googlevideo.com/videoplayback"));
        } finally {
            BackendKeys.rememberForTests("https://node.example", null);
        }
    }

    private static String header(String url) {
        URI uri = URI.create(url);
        return BackendKeys.apply(HttpRequest.newBuilder(uri), uri).build().headers()
                .firstValue(BackendKeys.HEADER).orElse(null);
    }

    private static boolean has(String url) {
        return header(url) != null;
    }
}
