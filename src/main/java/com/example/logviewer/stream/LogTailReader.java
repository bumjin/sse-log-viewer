package com.example.logviewer.stream;

import com.example.logviewer.util.LineSanitizer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reads the last N lines of a file by scanning backwards from a given end offset.
 * Memory use is bounded by {@code maxBytes} regardless of file size.
 */
public final class LogTailReader {

    private static final int BLOCK = 8192;

    private LogTailReader() {
    }

    /**
     * @param ch            open channel (only positional reads are used; channel position untouched)
     * @param end           exclusive end offset (normally the offset of the last complete line)
     * @param lines         number of lines wanted
     * @param maxBytes      max number of bytes scanned/returned
     * @param charset       file encoding (must be ASCII compatible for '\n')
     * @param maxLineLength max characters per line
     */
    public static List<String> readLastLines(FileChannel ch, long end, int lines, int maxBytes,
                                             Charset charset, int maxLineLength) throws IOException {
        if (lines <= 0 || end <= 0) {
            return Collections.emptyList();
        }
        long floor = Math.max(0, end - maxBytes);
        long from = floor;
        int newlines = 0;
        long pos = end;
        ByteBuffer buf = ByteBuffer.allocate(BLOCK);

        outer:
        while (pos > floor) {
            int len = (int) Math.min(BLOCK, pos - floor);
            pos -= len;
            buf.clear();
            buf.limit(len);
            int read = 0;
            while (read < len) {
                int n = ch.read(buf, pos + read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            byte[] b = buf.array();
            for (int i = read - 1; i >= 0; i--) {
                if (b[i] == '\n' && pos + i != end - 1) {
                    newlines++;
                    if (newlines == lines) {
                        from = pos + i + 1;
                        break outer;
                    }
                }
            }
        }

        int size = (int) (end - from);
        ByteBuffer data = ByteBuffer.allocate(size);
        int read = 0;
        while (read < size) {
            int n = ch.read(data, from + read);
            if (n < 0) {
                break;
            }
            read += n;
        }
        String text = new String(data.array(), 0, read, charset);
        List<String> out = new ArrayList<>();
        int start = 0;
        boolean dropFirst = from == floor && floor > 0; // first line is probably partial
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                if (dropFirst) {
                    dropFirst = false;
                } else {
                    out.add(LineSanitizer.sanitize(text.substring(start, i), maxLineLength));
                }
                start = i + 1;
            }
        }
        if (start < text.length() && !dropFirst) {
            out.add(LineSanitizer.sanitize(text.substring(start), maxLineLength));
        }
        if (out.size() > lines) {
            return new ArrayList<>(out.subList(out.size() - lines, out.size()));
        }
        return out;
    }
}
