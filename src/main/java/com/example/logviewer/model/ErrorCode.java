package com.example.logviewer.model;

/**
 * User-facing error codes. Messages are intentionally generic: file system details and
 * stack traces are only written to the server log, never returned to the browser.
 */
public enum ErrorCode {
    UNAUTHORIZED(401, "로그인이 필요합니다."),
    NOT_FOUND(404, "로그 파일을 찾을 수 없습니다."),
    ACCESS_DENIED(403, "로그 파일에 접근할 수 없습니다."),
    TOO_MANY_CONNECTIONS(429, "동시 접속 수가 제한을 초과했습니다. 다른 로그 창을 닫은 뒤 다시 시도하세요."),
    TOO_MANY_OPEN_FILES(429, "열 수 있는 로그 파일 수가 제한을 초과했습니다."),
    DISABLED(503, "로그 뷰어가 비활성화되어 있습니다."),
    ADMIN_REQUIRED(403, "관리 권한이 필요합니다."),
    INVALID_REQUEST(400, "요청 값이 올바르지 않습니다."),
    DUPLICATE(409, "이미 등록된 경로입니다."),
    READ_ONLY_ENTRY(400, "설정 파일에 정의된 항목은 화면에서 삭제할 수 없습니다."),
    REGISTRY_ERROR(500, "등록 정보를 저장할 수 없습니다."),
    READ_ERROR(500, "로그 파일을 읽을 수 없습니다."),
    INTERNAL(500, "요청을 처리할 수 없습니다.");

    private final int httpStatus;
    private final String message;

    ErrorCode(int httpStatus, String message) {
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getMessage() {
        return message;
    }
}
