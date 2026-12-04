import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Random;

/**
 * Demo log generator for trying out the Log Viewer. NOT part of the WAR.
 *
 * Run (Java 11+, no compile step):
 *   java demo/LogDemo.java C:\logtest\logs [rotateSec] [truncateSec] [burstSec]
 *
 * Writes:
 *   app.log    INFO/WARN/DEBUG/ERROR lines, multi-line stack traces, Korean text,
 *              an HTML/script line (to prove it is displayed as plain text),
 *              periodic burst of thousands of lines (backpressure demo),
 *              rotated (app.log -> app.log.1, new app.log) every rotateSec seconds
 *   error.log  ERROR lines only, truncated to 0 bytes every truncateSec seconds
 *   server.log slow heartbeat line every 5 seconds
 */
public class LogDemo {

    static final Random RND = new Random();
    static final SimpleDateFormat TS = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");

    static final String[] LEVELS = {"INFO", "INFO", "INFO", "INFO", "DEBUG", "WARN", "ERROR"};
    static final String[] MSGS = {
            "Request GET /api/orders completed in %d ms",
            "User login succeeded: userId=%d",
            "Cache refreshed: %d entries",
            "DB connection pool: active=%d idle=10",
            "스케줄러 작업 완료: 처리 건수=%d",
            "주문 처리 중 지연 발생: %d ms",
            "세션 만료 처리: sessionCount=%d",
            "Payment gateway response code=%d"
    };

    static BufferedWriter open(Path p) throws IOException {
        return Files.newBufferedWriter(p, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    static String line(String level, String msg) {
        return TS.format(new Date()) + " " + String.format("%-5s", level)
                + " [http-nio-8080-exec-" + (1 + RND.nextInt(8)) + "] com.example.demo.Service - " + msg;
    }

    static String stackTrace() {
        StringWriter sw = new StringWriter();
        new IllegalStateException("Simulated failure while processing order " + RND.nextInt(99999),
                new java.sql.SQLException("Connection reset by peer")).printStackTrace(new PrintWriter(sw));
        return sw.toString().trim();
    }

    static void rotate(Path log, BufferedWriter[] holder) throws IOException {
        holder[0].close();
        Path rotated = log.resolveSibling(log.getFileName() + ".1");
        Files.move(log, rotated, StandardCopyOption.REPLACE_EXISTING);
        holder[0] = open(log);
        System.out.println("[demo] rotated " + log.getFileName() + " -> " + rotated.getFileName());
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: java LogDemo.java <logDir> [rotateSec=120] [truncateSec=180] [burstSec=90]");
            return;
        }
        Path dir = Files.createDirectories(Paths.get(args[0]));
        long rotateSec = args.length > 1 ? Long.parseLong(args[1]) : 120;
        long truncateSec = args.length > 2 ? Long.parseLong(args[2]) : 180;
        long burstSec = args.length > 3 ? Long.parseLong(args[3]) : 90;

        Path appLog = dir.resolve("app.log");
        Path errLog = dir.resolve("error.log");
        Path srvLog = dir.resolve("server.log");
        BufferedWriter[] app = {open(appLog)};
        BufferedWriter[] err = {open(errLog)};
        BufferedWriter[] srv = {open(srvLog)};

        System.out.println("[demo] writing to " + dir.toAbsolutePath()
                + "  (rotate " + rotateSec + "s, truncate " + truncateSec + "s, burst " + burstSec + "s). Ctrl+C to stop.");

        long start = System.currentTimeMillis();
        long lastRotate = start, lastTruncate = start, lastBurst = start, lastHeartbeat = 0;
        long n = 0;

        while (true) {
            long now = System.currentTimeMillis();

            // regular traffic: 2-5 lines per tick
            int count = 2 + RND.nextInt(4);
            for (int i = 0; i < count; i++) {
                String level = LEVELS[RND.nextInt(LEVELS.length)];
                String msg = String.format(MSGS[RND.nextInt(MSGS.length)], RND.nextInt(5000));
                app[0].write(line(level, msg));
                app[0].newLine();
                if ("ERROR".equals(level)) {
                    err[0].write(line(level, msg));
                    err[0].newLine();
                }
                n++;
            }

            // occasional multi-line exception
            if (RND.nextInt(25) == 0) {
                String st = stackTrace();
                app[0].write(line("ERROR", "Unhandled exception"));
                app[0].newLine();
                app[0].write(st);
                app[0].newLine();
                err[0].write(line("ERROR", "Unhandled exception"));
                err[0].newLine();
                err[0].write(st);
                err[0].newLine();
            }

            // untrusted content: must be shown as text, never executed
            if (RND.nextInt(40) == 0) {
                app[0].write(line("WARN", "Suspicious input: <script>alert(document.cookie)</script> <img src=x onerror=alert(1)>"));
                app[0].newLine();
            }

            // very long line (truncation demo)
            if (RND.nextInt(120) == 0) {
                StringBuilder sb = new StringBuilder(line("INFO", "Large payload: "));
                for (int i = 0; i < 15000; i++) {
                    sb.append((char) ('a' + RND.nextInt(26)));
                }
                app[0].write(sb.toString());
                app[0].newLine();
            }

            // burst of lines (backpressure demo)
            if (now - lastBurst >= burstSec * 1000) {
                lastBurst = now;
                System.out.println("[demo] burst: 5000 lines");
                for (int i = 1; i <= 5000; i++) {
                    app[0].write(line("INFO", "BURST line " + i + "/5000"));
                    app[0].newLine();
                }
            }

            // slow heartbeat log
            if (now - lastHeartbeat >= 5000) {
                lastHeartbeat = now;
                srv[0].write(line("INFO", "Server heartbeat, uptime=" + (now - start) / 1000 + "s, lines=" + n));
                srv[0].newLine();
                srv[0].flush();
            }

            app[0].flush();
            err[0].flush();

            // rotation: app.log -> app.log.1, new app.log
            if (rotateSec > 0 && now - lastRotate >= rotateSec * 1000) {
                lastRotate = now;
                rotate(appLog, app);
                app[0].write(line("INFO", "Log rotated, new file started"));
                app[0].newLine();
                app[0].flush();
            }

            // truncate: error.log -> 0 bytes (copytruncate style)
            if (truncateSec > 0 && now - lastTruncate >= truncateSec * 1000) {
                lastTruncate = now;
                err[0].close();
                Files.write(errLog, new byte[0], StandardOpenOption.TRUNCATE_EXISTING);
                err[0] = open(errLog);
                System.out.println("[demo] truncated " + errLog.getFileName());
            }

            Thread.sleep(400 + RND.nextInt(400));
        }
    }
}
