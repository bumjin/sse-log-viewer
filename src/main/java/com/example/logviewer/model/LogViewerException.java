package com.example.logviewer.model;

/**
 * Exception carrying a safe, user-facing {@link ErrorCode}. The detail message is for the
 * server log only and must never be sent to the client. An optional {@code userMessage}
 * (admin-facing, e.g. validation hints) replaces the generic message of the error code.
 */
public class LogViewerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode errorCode;
    private final String userMessage;

    public LogViewerException(ErrorCode errorCode, String detail) {
        this(errorCode, detail, (String) null, null);
    }

    public LogViewerException(ErrorCode errorCode, String detail, Throwable cause) {
        this(errorCode, detail, (String) null, cause);
    }

    public LogViewerException(ErrorCode errorCode, String detail, String userMessage) {
        this(errorCode, detail, userMessage, null);
    }

    public LogViewerException(ErrorCode errorCode, String detail, String userMessage, Throwable cause) {
        super(detail, cause);
        this.errorCode = errorCode;
        this.userMessage = userMessage;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    /** Message safe to show to the user (custom one if set, else the code's generic text). */
    public String getUserMessage() {
        return userMessage != null ? userMessage : errorCode.getMessage();
    }
}
