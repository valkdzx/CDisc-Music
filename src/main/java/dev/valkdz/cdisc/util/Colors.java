package dev.valkdz.cdisc.util;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Colors {

    // Unicode noncharacters: no text and no resource pack font uses them.
    private static final char OPEN = '\uFDD0';
    private static final char SPLIT = '\uFDD1';
    private static final char CLOSE = '\uFDD2';

    public static final String MARK = OPEN + "w?[0-9a-f]*" + SPLIT + "|" + CLOSE;

    private static final Pattern MARKS = Pattern.compile(MARK);

    private static final Pattern MARKERS = Pattern.compile("[" + OPEN + SPLIT + CLOSE + "]");

    private static final Pattern HEX = Pattern.compile("[&§]#([0-9A-Fa-f]{6})");

    private static final Pattern SPELLED = Pattern.compile("[&§][xX]((?:[&§][0-9A-Fa-f]){6})");

    private static final Pattern TAG = Pattern.compile("<(/?)(#[0-9A-Fa-f]{6}|[A-Za-z_]+)((?::[#A-Za-z0-9_]+)*)>");

    private static final int MAX_STOPS = 8;

    private static final char WAVE = 'w';

    // Stands before the HEX codes of a lyrics colour whose gradient moves. Minecraft has no such code.
    public static final String MOVING = "§" + WAVE;

    private static final int TICK_MS = 50;

    private record Motion(int roundMs, boolean left, int ticks) {
    }

    private static volatile Motion motion = new Motion(3000, false, 2);

    private static final String RESET = "§r";

    private static final Map<String, Integer> NAMED = Map.ofEntries(
            Map.entry("black", 0x000000), Map.entry("dark_blue", 0x0000AA),
            Map.entry("dark_green", 0x00AA00), Map.entry("dark_aqua", 0x00AAAA),
            Map.entry("dark_red", 0xAA0000), Map.entry("dark_purple", 0xAA00AA),
            Map.entry("gold", 0xFFAA00), Map.entry("gray", 0xAAAAAA),
            Map.entry("dark_gray", 0x555555), Map.entry("blue", 0x5555FF),
            Map.entry("green", 0x55FF55), Map.entry("aqua", 0x55FFFF),
            Map.entry("red", 0xFF5555), Map.entry("light_purple", 0xFF55FF),
            Map.entry("yellow", 0xFFFF55), Map.entry("white", 0xFFFFFF));

    private static final Map<String, String> FORMATS = Map.ofEntries(
            Map.entry("bold", "§l"), Map.entry("b", "§l"),
            Map.entry("italic", "§o"), Map.entry("i", "§o"), Map.entry("em", "§o"),
            Map.entry("underlined", "§n"), Map.entry("u", "§n"),
            Map.entry("strikethrough", "§m"), Map.entry("st", "§m"),
            Map.entry("obfuscated", "§k"), Map.entry("obf", "§k"));

    private Colors() {
    }

    public static String translate(String raw) {
        return finish(parse(raw));
    }

    // A gradient has to wait for the words that fill %s, so parse only marks it and finish paints it.
    public static String parse(String raw) {
        return raw == null ? "" : new Parser(MARKERS.matcher(raw).replaceAll("")).run();
    }

    public static String finish(String parsed) {
        return finish(parsed, 0);
    }

    public static boolean moves(String parsed) {
        return motion.roundMs > 0 && parsed.indexOf("" + OPEN + WAVE) >= 0;
    }

    // Below a second a round is a flicker, not a wave; 0 stops it.
    public static void setWave(double seconds, boolean left, int ticks) {
        double round = seconds > 0 ? Math.max(1, Math.min(60, seconds)) : 0;
        motion = new Motion((int) Math.round(round * 1000), left, Math.max(1, Math.min(10, ticks)));
    }

    public static int waveTicks() {
        return motion.ticks;
    }

    public static long beat() {
        Motion now = motion;
        return now.roundMs > 0 ? System.currentTimeMillis() / (now.ticks * TICK_MS) : 0;
    }

    public static double phase() {
        return phase(System.currentTimeMillis());
    }

    static double phase(long millis) {
        Motion now = motion;
        if (now.roundMs == 0) return 0;
        double phase = millis % now.roundMs / (double) now.roundMs;
        return now.left ? 1 - phase : phase;
    }

    public static String finish(String parsed, double phase) {
        if (parsed.indexOf(OPEN) < 0) return parsed;

        StringBuilder out = new StringBuilder(parsed.length() * 8);
        int at = 0;
        int open;
        while ((open = parsed.indexOf(OPEN, at)) >= 0) {
            out.append(parsed, at, open);
            int split = parsed.indexOf(SPLIT, open);
            int close = parsed.indexOf(CLOSE, split);
            int end = close < 0 ? parsed.length() : close;
            boolean wave = parsed.charAt(open + 1) == WAVE;
            int[] stops = stops(parsed.substring(open + (wave ? 2 : 1), split));
            out.append(paint(parsed.substring(split + 1, end), stops, wave, phase));
            at = close < 0 ? end : end + 1;
        }
        return out.append(parsed, at, parsed.length()).toString();
    }

    public static String withoutMarkers(String text) {
        return MARKERS.matcher(text).replaceAll("");
    }

    public static String stylingOf(String text, boolean codes) {
        if (codes) return text.replaceAll("\\s", "");
        StringBuilder out = new StringBuilder();
        Matcher mark = MARKS.matcher(text);
        while (mark.find()) out.append(mark.group());
        return out.toString();
    }

    // Two or more HEX codes in a row are how a stored lyrics colour spells a gradient.
    public static String prefix(String raw) {
        return MARKS.matcher(parse(raw)).replaceAll(mark -> {
            if (mark.group().charAt(0) == CLOSE) return "";
            boolean wave = mark.group().charAt(1) == WAVE;
            StringBuilder codes = new StringBuilder(wave ? MOVING : "");
            for (int stop : stops(mark.group().substring(wave ? 2 : 1, mark.group().length() - 1))) codes.append(hex(stop));
            return codes.toString();
        });
    }

    public static String hex(int rgb) {
        return spell(String.format(Locale.ROOT, "%06x", rgb & 0xFFFFFF));
    }

    private static String spell(String digits) {
        StringBuilder out = new StringBuilder(14).append("§x");
        for (int i = 0; i < 6; i++) out.append('§').append(digits.charAt(i));
        return out.toString();
    }

    private static int[] stops(String digits) {
        int[] stops = new int[digits.length() / 6];
        for (int i = 0; i < stops.length; i++) stops[i] = Integer.parseInt(digits.substring(i * 6, i * 6 + 6), 16);
        return stops;
    }

    public static int at(int[] stops, double place) {
        double scaled = Math.max(0, Math.min(1, place)) * (stops.length - 1);
        int from = Math.min((int) scaled, stops.length - 1);
        int to = Math.min(from + 1, stops.length - 1);
        double part = scaled - from;
        int rgb = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int a = (stops[from] >> shift) & 0xFF;
            int b = (stops[to] >> shift) & 0xFF;
            rgb |= (int) Math.round(a + part * (b - a)) << shift;
        }
        return rgb;
    }

    // A colour code inside the text wins over the gradient until §r hands the text back to it.
    public static String paint(String text, int[] stops, boolean wave, double phase) {
        int length = 0;
        for (int i = 0; i < text.length(); ) {
            int code = codeLength(text, i);
            if (code > 0) {
                i += code;
                continue;
            }
            int point = text.codePointAt(i);
            if (!joins(text, i)) length++;
            i += Character.charCount(point);
        }

        StringBuilder out = new StringBuilder(text.length() * 15);
        String formats = "";
        String last = "";
        boolean own = false;
        int seen = 0;
        for (int i = 0; i < text.length(); ) {
            int code = codeLength(text, i);
            if (code > 0) {
                char kind = Character.toLowerCase(text.charAt(i + 1));
                if (kind == 'r') {
                    own = false;
                    formats = "";
                    last = "";
                } else if ("klmno".indexOf(kind) < 0) {
                    own = true;
                    formats = "";
                    out.append(text, i, i + code);
                } else if (own) {
                    out.append(text, i, i + code);
                } else {
                    formats += "§" + kind;
                }
                i += code;
                continue;
            }

            int point = text.codePointAt(i);
            if (!joins(text, i)) {
                double place = wave ? seen / (double) length - phase : length < 2 ? 0 : seen / (double) (length - 1);
                String style = hex(at(stops, wave ? place - Math.floor(place) : place)) + formats;
                boolean invisible = Character.isWhitespace(point) && formats.isEmpty() && !last.isEmpty();
                if (!own && !invisible && !style.equals(last)) {
                    out.append(style);
                    last = style;
                }
                seen++;
            }
            out.appendCodePoint(point);
            i += Character.charCount(point);
        }
        return out.toString();
    }

    // Accents, skin tones and joined emoji fall apart when a colour code lands inside them.
    private static boolean joins(String text, int at) {
        if (at == 0) return false;
        int point = text.codePointAt(at);
        int type = Character.getType(point);
        return text.charAt(at - 1) == '\u200D' || point == 0x200D
                || type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK || (point >= 0x1F3FB && point <= 0x1F3FF);
    }

    private static int codeLength(String text, int at) {
        if (text.charAt(at) != '§' || at + 1 >= text.length()) return 0;
        char kind = Character.toLowerCase(text.charAt(at + 1));
        if (kind == 'x') return SPELLED.matcher(text).region(at, text.length()).lookingAt() ? 14 : 0;
        return "0123456789abcdefklmnor".indexOf(kind) >= 0 ? 2 : 0;
    }

    private static final class Parser {

        private record Tag(String name, String colourBefore) {
        }

        private final String raw;
        private final StringBuilder out = new StringBuilder();
        private final Deque<Tag> tags = new ArrayDeque<>();
        private String colour = RESET;
        private String formats = "";
        private boolean gradient;

        private Parser(String raw) {
            this.raw = raw;
        }

        private String run() {
            int i = 0;
            while (i < raw.length()) {
                char c = raw.charAt(i);
                int taken = c == '&' || c == '§' ? code(i) : c == '<' ? tag(i) : 0;
                if (taken == 0) {
                    out.append(c == '&' ? '§' : c);
                    taken = 1;
                }
                i += taken;
            }
            return out.toString();
        }

        private int code(int at) {
            Matcher hex = HEX.matcher(raw).region(at, raw.length());
            if (hex.lookingAt()) return recolour(spell(hex.group(1)), hex.end() - at);

            Matcher spelled = SPELLED.matcher(raw).region(at, raw.length());
            if (spelled.lookingAt()) return recolour(spell(spelled.group(1).replaceAll("[&§]", "")), 14);

            if (at + 1 >= raw.length()) return 0;
            String code = "§" + raw.charAt(at + 1);
            char kind = Character.toLowerCase(raw.charAt(at + 1));
            if ("0123456789abcdefr".indexOf(kind) >= 0) return recolour(code, 2);
            if ("klmno".indexOf(kind) < 0) return 0;
            format("§" + kind);
            out.append(code);
            return 2;
        }

        private int recolour(String code, int taken) {
            colour = code;
            formats = "";
            out.append(code);
            return taken;
        }

        private void format(String code) {
            if (!formats.contains(code)) formats += code;
        }

        private int tag(int at) {
            Matcher tag = TAG.matcher(raw).region(at, raw.length());
            if (!tag.lookingAt()) return 0;

            String name = tag.group(2).toLowerCase(Locale.ROOT);
            boolean known = tag.group(1).isEmpty() ? open(name, tag.group(3)) : tag.group(3).isEmpty() && close(name);
            return known ? tag.end() - at : 0;
        }

        private boolean open(String name, String arguments) {
            if (name.equals("gradient") || name.equals("wave")) return openGradient(name, arguments);
            if (!arguments.isEmpty()) return false;

            if (name.equals("reset")) {
                tags.clear();
                endGradient();
                recolour(RESET, 0);
                return true;
            }
            if (FORMATS.containsKey(name)) {
                tags.push(new Tag(name, null));
                format(FORMATS.get(name));
                out.append(FORMATS.get(name));
                return true;
            }
            int rgb = rgb(name);
            if (rgb < 0) return false;
            tags.push(new Tag(name, colour));
            colour = hex(rgb);
            out.append(colour).append(formats);
            return true;
        }

        private boolean openGradient(String name, String arguments) {
            int[] stops = arguments.isEmpty() ? new int[0]
                    : Arrays.stream(arguments.substring(1).split(":")).mapToInt(Colors::rgb).toArray();
            if (stops.length < 2 || stops.length > MAX_STOPS) return false;
            for (int stop : stops) if (stop < 0) return false;

            endGradient();
            tags.push(new Tag(name, colour));
            boolean wave = name.equals("wave");
            out.append(OPEN).append(wave ? "w" : "");
            for (int stop : stops) out.append(String.format(Locale.ROOT, "%06x", stop));
            // A wave ends on the colour it starts with, or a seam would run along the text.
            if (wave) out.append(String.format(Locale.ROOT, "%06x", stops[0]));
            out.append(SPLIT).append(formats);
            colour = RESET;
            gradient = true;
            return true;
        }

        private void endGradient() {
            if (gradient) out.append(CLOSE);
            gradient = false;
        }

        private boolean close(String name) {
            Tag opened = null;
            for (Iterator<Tag> it = tags.iterator(); it.hasNext(); ) {
                Tag tag = it.next();
                if (!tag.name().equals(name)) continue;
                opened = tag;
                it.remove();
                break;
            }
            if (opened == null) return false;

            if (name.equals("gradient") || name.equals("wave")) endGradient();
            if (opened.colourBefore() == null) formats = formats.replace(FORMATS.get(name), "");
            else colour = opened.colourBefore();
            out.append(colour).append(formats);
            return true;
        }
    }

    private static int rgb(String name) {
        if (name.matches("#[0-9A-Fa-f]{6}")) return Integer.parseInt(name.substring(1), 16);
        return NAMED.getOrDefault(name.toLowerCase(Locale.ROOT), -1);
    }
}
