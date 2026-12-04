package com.example.logviewer.service;

import com.example.logviewer.model.LogEntry;

import java.nio.file.Path;

/**
 * Per-user authorization for log files.
 *
 * <p>Called <em>after</em> the path has passed {@code SecurePathResolver} (which enforces the
 * global allowed-path policy). The default implementation, {@link CommonAllowedPathPolicy},
 * grants every authenticated user access to every allowed file.</p>
 *
 * <p>Extension point (TODO): implement User → Role → Allowed Log Directory → Log File, e.g.
 * by reading {@code log.role.<role>.paths=/home/user/app1/logs} and checking
 * {@code HttpServletRequest#isUserInRole} via the {@code UserResolver}.</p>
 */
public interface LogAccessPolicy {

    /**
     * @param user     authenticated user name
     * @param entry    catalog entry
     * @param realPath validated real path of the file
     * @return true if the user may read the file
     */
    boolean canAccess(String user, LogEntry entry, Path realPath);
}
