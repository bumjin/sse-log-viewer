package com.example.logviewer.controller;

import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogViewerException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Converts exceptions to short, safe JSON messages. Details (paths, stack traces) go to the
 * server log only. The response is written directly so it also works for endpoints that
 * produce {@code text/event-stream}.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @ExceptionHandler(LogViewerException.class)
    public void handleLogViewer(LogViewerException e, HttpServletResponse response) throws IOException {
        if (e.getErrorCode().getHttpStatus() >= 500) {
            log.error("Log viewer error [{}]: {}", e.getErrorCode(), e.getMessage(), e);
        } else {
            log.warn("Log viewer request rejected [{}]: {}", e.getErrorCode(), e.getMessage());
        }
        write(response, e.getErrorCode(), e.getUserMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    public void handleBadBody(Exception e, HttpServletResponse response) throws IOException {
        log.warn("Bad request body: {}", e.toString());
        write(response, ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_REQUEST.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public void handleAny(Exception e, HttpServletResponse response) throws IOException {
        log.error("Unexpected error", e);
        write(response, ErrorCode.INTERNAL, ErrorCode.INTERNAL.getMessage());
    }

    private void write(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.reset();
        response.setStatus(code.getHttpStatus());
        response.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code.name());
        body.put("message", message);
        response.getWriter().write(mapper.writeValueAsString(body));
    }
}
