package dev.valkdz.cdisc.feature.lyrics;

import dev.valkdz.cdisc.util.Colors;

import java.util.Arrays;

public final class LyricsStyle {

    private static final int[] LEGACY_RGB = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA,
            0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF,
            0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
    };

    private static final String FORMAT_CODES = "klmnor";

    private final String currentPrefix;
    private final String otherPrefix;
    private final int[] currentStops;
    private final int[] otherStops;
    private final String currentFormats;
    private final String otherFormats;

    private LyricsStyle(String currentPrefix, String otherPrefix,
                        int[] currentStops, int[] otherStops,
                        String currentFormats, String otherFormats) {
        this.currentPrefix = currentPrefix;
        this.otherPrefix = otherPrefix;
        this.currentStops = currentStops;
        this.otherStops = otherStops;
        this.currentFormats = currentFormats;
        this.otherFormats = otherFormats;
    }

    public static LyricsStyle of(String current, String other) {
        Parsed lit = parse(current);
        Parsed dim = parse(other);
        return new LyricsStyle(current, other, lit.stops, dim.stops, lit.formats, dim.formats);
    }

    public String current() {
        return currentPrefix;
    }

    public String other() {
        return otherPrefix;
    }

    public boolean canBlend() {
        return currentStops.length > 0 && otherStops.length > 0;
    }

    public String rising(float progress) {
        if (!canBlend()) return progress >= 1f ? currentPrefix : otherPrefix;
        return between(otherStops, currentStops, clamp(progress))
                + (progress >= 0.5f ? currentFormats : otherFormats);
    }

    public String falling(float progress) {
        if (!canBlend()) return progress >= 1f ? otherPrefix : currentPrefix;
        return between(currentStops, otherStops, clamp(progress))
                + (progress >= 0.5f ? otherFormats : currentFormats);
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static int blend(int from, int to, float t) {
        int r = channel(from, to, 16, t);
        int g = channel(from, to, 8, t);
        int b = channel(from, to, 0, t);
        return (r << 16) | (g << 8) | b;
    }

    private static int channel(int from, int to, int shift, float t) {
        int a = (from >> shift) & 0xFF;
        int b = (to >> shift) & 0xFF;
        return Math.round(a + t * (b - a));
    }

    // Enough places to land on every stop of both sides, so neither gradient changes as a fade starts.
    private static String between(int[] from, int[] to, float t) {
        int places = from.length == 1 ? to.length : to.length == 1 ? from.length
                : from.length == to.length ? from.length : (from.length - 1) * (to.length - 1) + 1;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < places; i++) {
            double place = places == 1 ? 0 : i / (double) (places - 1);
            out.append(Colors.hex(blend(Colors.at(from, place), Colors.at(to, place), t)));
        }
        return out.toString();
    }

    public static String paint(String prefix, String text) {
        Parsed parsed = parse(prefix);
        return parsed.stops.length < 2 ? prefix + text : Colors.paint(parsed.formats + text, parsed.stops);
    }

    public LyricsStyle withoutGradients() {
        return of(firstColour(currentPrefix), firstColour(otherPrefix));
    }

    private static String firstColour(String prefix) {
        Parsed parsed = parse(prefix);
        return parsed.stops.length < 2 ? prefix : Colors.hex(parsed.stops[0]) + parsed.formats;
    }

    public static String withOpacity(String prefix, int opacity) {
        int alpha = Math.max(0, Math.min(255, opacity));
        if (alpha >= 255) return prefix;

        Parsed parsed = parse(prefix);
        if (parsed.stops.length == 0) return prefix;

        return between(new int[]{0x000000}, parsed.stops, alpha / 255f) + parsed.formats;
    }

    public static char colorCode(String prefix) {
        if (prefix == null) return 0;
        for (int i = 0; i + 1 < prefix.length(); i++) {
            if (prefix.charAt(i) != '§') continue;
            char code = Character.toLowerCase(prefix.charAt(i + 1));
            if (code == 'x' || code == '#') return 0;
            if (Character.digit(code, 16) >= 0) return code;
        }
        return 0;
    }

    public static String withColor(String prefix, char code) {
        return '§' + String.valueOf(code) + formatsOf(prefix);
    }

    public static boolean hasFormat(String prefix, char code) {
        return formatsOf(prefix).indexOf(Character.toLowerCase(code)) >= 0;
    }

    public static String toggleFormat(String prefix, char code) {
        char clean = Character.toLowerCase(code);
        if (FORMAT_CODES.indexOf(clean) < 0) return prefix;

        String colour = colourPartOf(prefix);
        String formats = parse(prefix).formats;

        String one = "§" + clean;
        formats = formats.contains(one) ? formats.replace(one, "") : formats + one;
        return colour + formats;
    }

    private static String formatsOf(String prefix) {
        return parse(prefix).formats;
    }

    private static String colourPartOf(String prefix) {
        if (prefix == null) return "";
        StringBuilder out = new StringBuilder();
        int hexEnd = -1;
        for (int i = 0; i + 1 < prefix.length(); i++) {
            if (prefix.charAt(i) != '§') continue;
            char code = Character.toLowerCase(prefix.charAt(i + 1));

            if (code == 'x' && i + 13 < prefix.length()) {
                if (i != hexEnd) out.setLength(0);
                out.append(prefix, i, i + 14);
                hexEnd = i + 14;
                i += 13;
                continue;
            }
            if (Character.digit(code, 16) >= 0) {
                out.setLength(0);
                out.append('§').append(code);
                i++;
            }
        }
        return out.toString();
    }

    private record Parsed(int[] stops, String formats) {
    }

    private static Parsed parse(String prefix) {
        if (prefix == null || prefix.isEmpty()) return new Parsed(new int[0], "");

        int[] stops = new int[0];
        int hexEnd = -1;
        StringBuilder formats = new StringBuilder();

        for (int i = 0; i < prefix.length(); i++) {
            if (prefix.charAt(i) != '§' || i + 1 >= prefix.length()) continue;
            char code = Character.toLowerCase(prefix.charAt(i + 1));

            if (code == 'x' && i + 13 < prefix.length()) {

                StringBuilder digits = new StringBuilder(6);
                for (int d = 0; d < 6; d++) {
                    digits.append(prefix.charAt(i + 3 + d * 2));
                }
                int rgb = parseHex(digits.toString(), -1);
                if (rgb >= 0) {
                    stops = i == hexEnd ? Arrays.copyOf(stops, stops.length + 1) : new int[1];
                    stops[stops.length - 1] = rgb;
                }
                hexEnd = i + 14;
                i += 13;
                continue;
            }

            if (code == '#' && i + 7 < prefix.length()) {
                int rgb = parseHex(prefix.substring(i + 2, i + 8), -1);
                if (rgb >= 0) stops = new int[]{rgb};
                i += 7;
                continue;
            }

            int index = Character.digit(code, 16);
            if (index >= 0) {
                stops = new int[]{LEGACY_RGB[index]};
                i++;
                continue;
            }

            if (FORMAT_CODES.indexOf(code) >= 0) {
                formats.append('§').append(code);
                i++;
            }
        }

        return new Parsed(stops, formats.toString());
    }

    private static int parseHex(String digits, int fallback) {
        try {
            return Integer.parseInt(digits, 16);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
