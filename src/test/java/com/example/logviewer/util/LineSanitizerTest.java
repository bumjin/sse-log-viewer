package com.example.logviewer.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LineSanitizerTest {

    @Test
    void stripsCarriageReturnAnsiAndControlChars() {
        assertEquals("hello", LineSanitizer.sanitize("hello\r", 100));
        assertEquals("red text", LineSanitizer.sanitize("\u001B[31mred text\u001B[0m", 100));
        assertEquals("a b", LineSanitizer.sanitize("a\u0007b", 100));
        assertEquals("a\tb", LineSanitizer.sanitize("a\tb", 100));
    }

    @Test
    void doesNotEscapeHtmlBecauseBrowserUsesTextContent() {
        assertEquals("<script>alert(1)</script>", LineSanitizer.sanitize("<script>alert(1)</script>", 100));
    }

    @Test
    void truncatesLongLines() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            sb.append('a');
        }
        String out = LineSanitizer.sanitize(sb.toString(), 50);
        assertTrue(out.startsWith("aaaa"));
        assertTrue(out.endsWith(LineSanitizer.TRUNCATED_SUFFIX));
        assertEquals(50 + LineSanitizer.TRUNCATED_SUFFIX.length(), out.length());
    }

    @Test
    void doesNotSplitSurrogatePairs() {
        String s = "ab😀cd"; // emoji at index 2-3
        String out = LineSanitizer.sanitize(s, 3);
        assertTrue(out.startsWith("ab"));
        assertTrue(!out.contains("\uD83D") || out.contains("😀"));
    }
}
