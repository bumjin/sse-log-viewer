package com.example.logviewer.service;

import com.example.logviewer.model.LogEntry;
import com.example.logviewer.util.SecurePathResolver;

import java.nio.file.Path;

/**
 * Initial policy: one common allowed-path rule for all authenticated users
 * (user home directory OR administrator-registered base directories).
 */
public class CommonAllowedPathPolicy implements LogAccessPolicy {

    private final SecurePathResolver resolver;

    public CommonAllowedPathPolicy(SecurePathResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public boolean canAccess(String user, LogEntry entry, Path realPath) {
        return user != null && resolver.isAllowed(realPath);
    }
}
