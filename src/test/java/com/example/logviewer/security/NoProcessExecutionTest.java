package com.example.logviewer.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Guard rail: production code must never start OS processes or touch files for writing. */
class NoProcessExecutionTest {

    /** Never allowed anywhere. */
    private static final Pattern[] EXEC = {
            Pattern.compile("Runtime\\s*\\.\\s*getRuntime"),
            Pattern.compile("\\bProcessBuilder\\b"),
            Pattern.compile("\\bnew\\s+ProcessImpl\\b"),
            Pattern.compile("javax\\.script|ScriptEngine"),
    };

    /** File mutation: allowed ONLY in RegistryStore (its own registry file). */
    private static final Pattern[] FILE_MUTATION = {
            Pattern.compile("Files\\s*\\.\\s*(delete|deleteIfExists|write|writeString|newBufferedWriter|newOutputStream|createFile|createDirectory|createDirectories|move|copy|createSymbolicLink|setPosixFilePermissions)\\s*\\("),
            Pattern.compile("\\bFileOutputStream\\b"),
            Pattern.compile("\\bFileWriter\\b"),
            Pattern.compile("\\bRandomAccessFile\\b"),
            Pattern.compile("\\bStandardOpenOption\\s*\\.\\s*(WRITE|APPEND|CREATE|TRUNCATE_EXISTING|DELETE_ON_CLOSE)"),
    };

    private static final String FILE_MUTATION_ALLOWED_IN = "RegistryStore.java";

    @Test
    void mainSourcesContainNoExecOrFileMutation() throws IOException {
        Path root = Paths.get("src/main/java");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".java")).collect(Collectors.toList())) {
                String src = stripComments(new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                for (Pattern pat : EXEC) {
                    if (pat.matcher(src).find()) {
                        violations.add(p + " matches " + pat);
                    }
                }
                if (p.getFileName().toString().equals(FILE_MUTATION_ALLOWED_IN)) {
                    continue;
                }
                for (Pattern pat : FILE_MUTATION) {
                    if (pat.matcher(src).find()) {
                        violations.add(p + " matches " + pat);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "Forbidden API usage: " + violations);
    }

    @Test
    void registryStoreOnlyWritesItsOwnFile() throws IOException {
        // The single writer must stay tiny and must never see a user-supplied log path.
        String src = stripComments(new String(Files.readAllBytes(
                Paths.get("src/main/java/com/example/logviewer/service/RegistryStore.java")), StandardCharsets.UTF_8));
        assertTrue(!src.contains("SecurePathResolver") && !src.contains("LogService"),
                "RegistryStore must not depend on log path handling");
        for (Pattern pat : EXEC) {
            assertTrue(!pat.matcher(src).find(), "RegistryStore must not execute processes");
        }
    }

    @Test
    void webResourcesNeverUseInnerHtml() throws IOException {
        Path js = Paths.get("src/main/webapp/resources/js/viewer.js");
        String src = stripComments(new String(Files.readAllBytes(js), StandardCharsets.UTF_8));
        for (String bad : new String[]{"innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "eval("}) {
            assertTrue(!src.contains(bad), "viewer.js must not use " + bad);
        }
    }

    @Test
    void jspOutputsAreEscaped() throws IOException {
        Path jsp = Paths.get("src/main/webapp/WEB-INF/views/index.jsp");
        String src = new String(Files.readAllBytes(jsp), StandardCharsets.UTF_8);
        for (String line : src.split("\n")) {
            if (line.contains("${")) {
                assertTrue(line.contains("<c:out") || line.contains("<c:when") || line.contains("<c:if test="),
                        "Unescaped EL expression: " + line.trim());
            }
        }
        assertTrue(!src.contains("<%="), "No scriptlet output allowed");
    }

    private static String stripComments(String s) {
        return s.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }
}
