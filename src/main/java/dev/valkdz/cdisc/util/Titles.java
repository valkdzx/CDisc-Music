package dev.valkdz.cdisc.util;

public final class Titles {

    private Titles() {
    }

    public static String shorten(String title, int limit) {
        if (title == null || limit <= 0 || title.codePointCount(0, title.length()) <= limit) return title;
        return title.substring(0, title.offsetByCodePoints(0, limit)).stripTrailing() + "...";
    }
}
