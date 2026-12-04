package com.example.logviewer.util;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Resolves a configured log path to its real, validated location.
 *
 * <p>A path is accepted only if <em>all</em> of the following hold:</p>
 * <ol>
 *   <li>it is absolute and contains no {@code ..} segment and no NUL character;</li>
 *   <li>{@link Path#toRealPath} succeeds (the file exists; all symlinks are followed);</li>
 *   <li>the real path is a regular, readable file;</li>
 *   <li>the real path is located under one of the allowed base directories (themselves
 *       real paths), compared component-wise with {@link Path#startsWith(Path)};</li>
 *   <li>the real path is not under a system directory on the hard deny list.</li>
 * </ol>
 *
 * <p>Because the comparison is made on the real path, a symlink inside an allowed directory
 * that points outside of it (e.g. {@code logs/link.log -> /etc/passwd}) is rejected.</p>
 *
 * <p>This class never opens, creates, modifies or deletes files.</p>
 */
public class SecurePathResolver {

    private static final Logger log = LoggerFactory.getLogger(SecurePathResolver.class);

    /** System locations that are never served, even if an administrator misconfigures a base. */
    static final List<String> DENIED_PREFIXES = Collections.unmodifiableList(java.util.Arrays.asList(
            "/proc", "/sys", "/dev", "/etc", "/root", "/boot", "/run", "/var/run"));

    private final List<Path> allowedBases;

    /**
     * @param basePaths allowed base directories (home directory and/or administrator paths).
     *                  Non-existent, relative, root or denied bases are skipped with a warning.
     */
    public SecurePathResolver(Collection<String> basePaths) {
        List<Path> bases = new ArrayList<>();
        for (String raw : basePaths) {
            Path base = toRealBase(raw);
            if (base != null && !bases.contains(base)) {
                bases.add(base);
            }
        }
        this.allowedBases = Collections.unmodifiableList(bases);
        log.info("Log viewer allowed base directories: {}", allowedBases);
    }

    private static Path toRealBase(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            Path p = Paths.get(raw.trim());
            if (!p.isAbsolute() || hasParentSegment(p)) {
                log.warn("Ignoring allowed path (must be absolute, without '..'): {}", raw);
                return null;
            }
            Path real = p.toRealPath();
            if (!Files.isDirectory(real)) {
                log.warn("Ignoring allowed path (not a directory): {}", raw);
                return null;
            }
            if (real.getParent() == null) {
                log.warn("Ignoring allowed path (file system root is never allowed): {}", raw);
                return null;
            }
            if (isDenied(real)) {
                log.warn("Ignoring allowed path (system directory): {}", raw);
                return null;
            }
            return real;
        } catch (InvalidPathException | IOException e) {
            log.warn("Ignoring allowed path (cannot resolve): {} ({})", raw, e.toString());
            return null;
        }
    }

    public List<Path> getAllowedBases() {
        return allowedBases;
    }

    /**
     * Validates the given path and returns its real path.
     *
     * @throws LogViewerException NOT_FOUND / ACCESS_DENIED / READ_ERROR
     */
    public Path resolve(String requested) {
        if (requested == null || requested.trim().isEmpty() || requested.indexOf('\0') >= 0) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Empty or invalid path");
        }
        final Path p;
        try {
            p = Paths.get(requested);
        } catch (InvalidPathException e) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Invalid path: " + requested, e);
        }
        return resolve(p);
    }

    /** @see #resolve(String) */
    public Path resolve(Path p) {
        if (!p.isAbsolute()) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Relative path rejected: " + p);
        }
        if (hasParentSegment(p)) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Path traversal rejected: " + p);
        }
        // Cheap pre-check on the lexical path, before touching the file system.
        if (isDenied(p.normalize())) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "System path rejected: " + p);
        }

        final Path real;
        try {
            real = p.toRealPath();
        } catch (NoSuchFileException e) {
            throw new LogViewerException(ErrorCode.NOT_FOUND, "No such file: " + p, e);
        } catch (AccessDeniedException e) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Permission denied: " + p, e);
        } catch (IOException | SecurityException e) {
            throw new LogViewerException(ErrorCode.READ_ERROR, "Cannot resolve: " + p, e);
        }

        if (!isAllowed(real)) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED,
                    "Real path outside allowed directories: " + p + " -> " + real);
        }
        if (!Files.isRegularFile(real)) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Not a regular file: " + real);
        }
        if (!Files.isReadable(real)) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "File not readable by WAS user: " + real);
        }
        return real;
    }

    /**
     * Validates a directory (for directory-type log entries) and returns its real path. The
     * directory must be an allowed base or located under one. Files inside it must still be
     * validated individually with {@link #resolve(Path)}.
     */
    public Path resolveDirectory(String requested) {
        if (requested == null || requested.trim().isEmpty() || requested.indexOf('\0') >= 0) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Empty or invalid directory");
        }
        final Path real;
        try {
            Path p = Paths.get(requested);
            if (!p.isAbsolute() || hasParentSegment(p)) {
                throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Invalid directory: " + requested);
            }
            real = p.toRealPath();
        } catch (InvalidPathException e) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Invalid directory: " + requested, e);
        } catch (NoSuchFileException e) {
            throw new LogViewerException(ErrorCode.NOT_FOUND, "No such directory: " + requested, e);
        } catch (IOException | SecurityException e) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Cannot resolve directory: " + requested, e);
        }
        if (!Files.isDirectory(real) || !insideBase(real, true)) {
            throw new LogViewerException(ErrorCode.ACCESS_DENIED, "Not an allowed directory: " + real);
        }
        return real;
    }

    /** True if an already-real path is under an allowed base and not on the deny list. */
    public boolean isAllowed(Path realPath) {
        return insideBase(realPath, false);
    }

    /**
     * Under an allowed base, not on the deny list and without hidden path segments below the
     * base. Hidden (dot) directories/files such as {@code ~/.ssh}, {@code ~/.aws} or
     * {@code ~/.log-viewer} are never served, even though the home directory is allowed.
     */
    private boolean insideBase(Path real, boolean allowBaseItself) {
        if (isDenied(real)) {
            return false;
        }
        for (Path base : allowedBases) {
            if (!real.startsWith(base)) {
                continue;
            }
            if (real.equals(base)) {
                return allowBaseItself;
            }
            for (Path part : base.relativize(real)) {
                if (part.toString().startsWith(".")) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    static boolean isDenied(Path p) {
        for (String prefix : DENIED_PREFIXES) {
            if (p.startsWith(Paths.get(prefix))) {
                return true;
            }
        }
        return false;
    }

    static boolean hasParentSegment(Path p) {
        for (Path part : p) {
            String s = part.toString();
            if ("..".equals(s)) {
                return true;
            }
        }
        return false;
    }
}
