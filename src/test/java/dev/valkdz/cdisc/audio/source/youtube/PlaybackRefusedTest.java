package dev.valkdz.cdisc.audio.source.youtube;

import dev.valkdz.cdisc.util.Json;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlaybackRefusedTest {

    @Test
    void aVideoThatDoesNotExistIsMissing() throws Exception {
        assertTrue(refused("ERROR", "Video unavailable").missing());
        assertTrue(refused("ERROR", "This video is unavailable").missing());
    }

    @Test
    void aVideoKeptFromThisServerIsNotMissing() throws Exception {
        assertFalse(refused("UNPLAYABLE", "The uploader has not made this video available in your country").missing());
        assertFalse(refused("LOGIN_REQUIRED", "Sign in to confirm you're not a bot").missing());
        assertFalse(refused("LOGIN_REQUIRED", "Sign in to confirm your age").missing());
    }

    private static PlaybackRefused refused(String status, String reason) throws Exception {
        String json = "{\"playabilityStatus\":{\"status\":\"" + status + "\",\"reason\":\"" + reason + "\"}}";
        return new PlaybackRefused("zzzzzzzzzzz", InnerTubePlayer.parse(Json.parse(json)));
    }
}
