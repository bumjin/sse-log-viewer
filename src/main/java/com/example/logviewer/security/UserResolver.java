package com.example.logviewer.security;

import javax.servlet.http.HttpServletRequest;

/**
 * Hook to connect the viewer to the host application's authentication.
 *
 * <p>Provide your own implementation (and register it in {@code WebMvcConfig}) to integrate
 * Spring Security, SSO, an in-house session check, etc. The rest of the application only
 * relies on the returned user name (or {@code null} when not authenticated).</p>
 */
public interface UserResolver {

    /** @return the authenticated user name, or {@code null} if the request is not authenticated */
    String resolveUser(HttpServletRequest request);

    /**
     * @return true if the (already authenticated) user may register/remove logs in the
     *         browser. Default: nobody. Override to map your own roles/groups.
     */
    default boolean isAdmin(HttpServletRequest request) {
        return false;
    }
}
