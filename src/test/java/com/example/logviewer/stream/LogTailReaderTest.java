package com.example.logviewer.stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LogTailReaderTest {

    @TempDir
    Path tmp;

    private List<String> tail(String content, int n, int maxBytes) throws IOException {
        Path f = tmp.resolve("t.log");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Files.write(f, bytes);
        try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
            return LogTailReader.readLastLines(ch, bytes.length, n, maxBytes, StandardCharsets.UTF_8, 1000);
        }
    }

    @Test
    void lastNLines() throws IOException {
        assertEquals(Arrays.asList("c", "d", "e"), tail("a\nb\nc\nd\ne\n", 3, 1 << 20));
    }

    @Test
    void fileShorterThanRequested() throws IOException {
        assertEquals(Arrays.asList("a", "b"), tail("a\nb\n", 200, 1 << 20));
    }

    @Test
    void noTrailingNewline() throws IOException {
        assertEquals(Arrays.asList("b", "c"), tail("a\nb\nc", 2, 1 << 20));
    }

    @Test
    void emptyFile() throws IOException {
        assertEquals(Collections.<String>emptyList(), tail("", 10, 1 << 20));
    }

    @Test
    void crlfIsStripped() throws IOException {
        assertEquals(Arrays.asList("a", "b"), tail("a\r\nb\r\n", 5, 1 << 20));
    }

    @Test
    void keepsEmptyLines() throws IOException {
        assertEquals(Arrays.asList("a", "", "b"), tail("a\n\nb\n", 5, 1 << 20));
    }

    @Test
    void largeFileIsBoundedByMaxBytesAndDropsPartialFirstLine() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            sb.append("line-").append(i).append('\n');
        }
        List<String> out = tail(sb.toString(), 100000, 4096);
        // bounded: far fewer than 20000 lines, all complete, ending with the last line
        assertEquals("line-19999", out.get(out.size() - 1));
        for (String l : out) {
            assertEquals(true, l.startsWith("line-"), l);
        }
        assertEquals(true, out.size() < 1000);
    }

    @Test
    void multibyteBoundaryIsDecodedCorrectly() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            sb.append("한글로그-").append(i).append('\n');
        }
        List<String> out = tail(sb.toString(), 50, 1 << 20);
        assertEquals(50, out.size());
        assertEquals("한글로그-2999", out.get(49));
        assertEquals("한글로그-2950", out.get(0));
    }
}
