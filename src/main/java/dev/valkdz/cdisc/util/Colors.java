package dev.valkdz.cdisc.util;

import java.util.regex.Pattern;

public final class Colors {

    private static final String DIGITS = "([0-9A-Fa-f])".repeat(6);

    private static final String SECTIONS = "§x§$1§$2§$3§$4§$5§$6";

    private static final Pattern AMPERSAND_HEX = Pattern.compile("[&§]#" + DIGITS);

    private static final Pattern TAG_HEX = Pattern.compile("<#" + DIGITS + ">");

    private Colors() {
    }

    public static String translate(String raw) {
        if (raw == null) return "";
        String text = AMPERSAND_HEX.matcher(raw).replaceAll(SECTIONS);
        return TAG_HEX.matcher(text).replaceAll(SECTIONS).replace('&', '§');
    }
}
