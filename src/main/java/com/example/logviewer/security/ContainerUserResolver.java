package com.example.logviewer.security;

import com.example.logviewer.config.LogViewerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import java.util.List;

/**
 * Default resolver based on container authentication (Servlet {@code getUserPrincipal()}):
 * works with Tomcat/JEUS BASIC/FORM/client-cert login, Spring Security's servlet integration,
 * and most SSO agents that populate the principal.
 *
 * <p>Modes ({@code log.auth.mode}):</p>
 * <ul>
 *   <li>{@code container} (default) – a principal is required.</li>
 *   <li>{@code anonymous-dev} – DEVELOPMENT ONLY: everyone is user "anonymous-dev".</li>
 * </ul>
 * <p>If {@code log.auth.roles} is set the user must additionally be in one of those roles.</p>
 */
public class ContainerUserResolver implements UserResolver {

    private static final Logger log = LoggerFactory.getLogger(ContainerUserResolver.class);

    static final String DEV_USER = "anonymous-dev";

    private final boolean anonymousDev;
    private final List<String> requiredRoles;
    private final List<String> adminRoles;

    public ContainerUserResolver(LogViewerProperties props) {
        this.anonymousDev = "anonymous-dev".equalsIgnoreCase(props.getAuthMode());
        this.requiredRoles = props.getRequiredRoles();
        this.adminRoles = props.getAdminRoles();
        if (anonymousDev) {
            log.warn("*** log.auth.mode=anonymous-dev: AUTHENTICATION IS DISABLED. Never use in production. ***");
        }
    }

    @Override
    public boolean isAdmin(HttpServletRequest request) {
        if (anonymousDev) {
            return true;
        }
        for (String role : adminRoles) {
            if (request.isUserInRole(role)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String resolveUser(HttpServletRequest request) {
        if (anonymousDev) {
            return DEV_USER;
        }
        String name = request.getUserPrincipal() != null ? request.getUserPrincipal().getName() : null;
        if (name == null || name.isEmpty()) {
            name = request.getRemoteUser();
        }
        if (name == null || name.isEmpty()) {
            return null;
        }
        if (!requiredRoles.isEmpty()) {
            boolean ok = false;
            for (String role : requiredRoles) {
                if (request.isUserInRole(role)) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                log.warn("User {} lacks required role(s) {}", name, requiredRoles);
                return null;
            }
        }
        return name;
    }
}
