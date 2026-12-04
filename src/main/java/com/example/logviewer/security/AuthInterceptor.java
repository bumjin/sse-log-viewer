package com.example.logviewer.security;

import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Rejects unauthenticated requests before any controller runs and exposes the user name and
 * admin flag as request attributes.
 *
 * <p>CSRF: state-changing requests (anything but GET/HEAD/OPTIONS) must carry the custom
 * header {@code X-Requested-With: LogViewer}. A cross-site page cannot add this header
 * without a CORS preflight, which this application never approves, so browser-credential
 * (BASIC/session/SSO cookie) based forgery is blocked.</p>
 */
public class AuthInterceptor implements HandlerInterceptor {

    public static final String USER_ATTRIBUTE = "logViewer.user";
    public static final String ADMIN_ATTRIBUTE = "logViewer.admin";
    public static final String CSRF_HEADER = "X-Requested-With";
    public static final String CSRF_VALUE = "LogViewer";

    private final UserResolver userResolver;

    public AuthInterceptor(UserResolver userResolver) {
        this.userResolver = userResolver;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String user = userResolver.resolveUser(request);
        if (user == null) {
            return reject(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", "로그인이 필요합니다.");
        }
        String method = request.getMethod();
        boolean safe = "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
        if (!safe && !CSRF_VALUE.equals(request.getHeader(CSRF_HEADER))) {
            return reject(response, HttpServletResponse.SC_FORBIDDEN, "INVALID_REQUEST", "요청 값이 올바르지 않습니다.");
        }
        request.setAttribute(USER_ATTRIBUTE, user);
        request.setAttribute(ADMIN_ATTRIBUTE, userResolver.isAdmin(request));
        return true;
    }

    private static boolean reject(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
        return false;
    }
}
