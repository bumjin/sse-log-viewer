package com.example.logviewer.util;

/**
 * Normalizes a single log line before it is sent to the browser.
 *
 * <ul>
 *   <li>removes a trailing CR (CRLF files);</li>
 *   <li>strips ANSI color escape sequences;</li>
 *   <li>replaces remaining control characters (except TAB) with a space;</li>
 *   <li>truncates to {@code maxLength} characters.</li>
 * </ul>
 *
 * <p>HTML escaping is NOT done here: lines are transported as JSON strings and rendered
 * with {@code textContent} in the browser, so no markup is ever interpreted.</p>
 */
public final class LineSanitizer {

    public static final String TRUNCATED_SUFFIX = " …[truncated]";

    private LineSanitizer() {
    }

    public static String sanitize(String line, int maxLength) {
        if (line == null) {
            return "";
        }
        int len = line.length();
        if (len > 0 && line.charAt(len - 1) == '\r') {
            len--;
        }
        boolean truncated = false;
        StringBuilder sb = new StringBuilder(Math.min(len, maxLength) + 16);
        for (int i = 0; i < len; i++) {
            char c = line.charAt(i);
            if (c == 0x1B) {
                // ANSI CSI sequence: ESC [ ... final byte (0x40-0x7E)
                if (i + 1 < len && line.charAt(i + 1) == '[') {
                    int j = i + 2;
                    while (j < len && (line.charAt(j) < 0x40 || line.charAt(j) > 0x7E)) {
                        j++;
                    }
                    i = j;
                }
                continue;
            }
            if (sb.length() >= maxLength) {
                truncated = true;
                break;
            }
            if ((c < 0x20 && c != '\t') || c == 0x7F) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        if (truncated) {
            // do not leave a dangling high surrogate
            int last = sb.length() - 1;
            if (last >= 0 && Character.isHighSurrogate(sb.charAt(last))) {
                sb.setLength(last);
            }
            sb.append(TRUNCATED_SUFFIX);
        }
        return sb.toString();
    }
}
