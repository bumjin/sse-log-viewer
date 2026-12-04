<%@ page contentType="text/html; charset=UTF-8" pageEncoding="UTF-8" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<!DOCTYPE html>
<html lang="ko">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>Java Server Log Viewer</title>
    <link rel="stylesheet" href="<c:url value='/resources/css/viewer.css'/>">
</head>
<body id="app"
      data-api-logs="<c:url value='/api/logs'/>"
      data-api-stream="<c:url value='/api/stream'/>"
      data-api-check="<c:url value='/api/check'/>"
      data-initial-lines="<c:out value='${initialLines}'/>"
      data-api-admin="<c:url value='/api/admin/entries'/>"
      data-admin="<c:out value='${admin}'/>"
      data-enabled="<c:out value='${enabled}'/>">

<header class="topbar">
    <h1>Java Server Log Viewer</h1>
    <span class="user">사용자: <c:out value="${user}"/></span>
</header>

<nav class="toolbar">
    <button type="button" id="btn-add">로그 추가</button>
    <button type="button" id="btn-layout-1" data-cols="1">1분할</button>
    <button type="button" id="btn-layout-2" data-cols="2">2분할</button>
    <button type="button" id="btn-layout-4" data-cols="4">4분할</button>
    <button type="button" id="btn-refresh">새로고침</button>
    <c:if test="${admin}"><button type="button" id="btn-manage">로그 경로 관리</button></c:if>
    <span id="global-msg" class="global-msg" role="status"></span>
</nav>

<main id="grid" class="grid layout-2" aria-live="off">
    <div id="empty-hint" class="empty-hint">
        <c:choose>
            <c:when test="${enabled}">[로그 추가] 버튼으로 로그를 선택하세요.</c:when>
            <c:otherwise>로그 뷰어가 비활성화되어 있습니다.</c:otherwise>
        </c:choose>
    </div>
</main>

<!-- Log selection dialog: content is filled by viewer.js using textContent only -->
<div id="dialog-backdrop" class="backdrop hidden">
    <div class="dialog" role="dialog" aria-modal="true" aria-labelledby="dialog-title">
        <h2 id="dialog-title">로그 파일 선택</h2>
        <div id="dialog-list" class="dialog-list"></div>
        <div class="dialog-actions">
            <button type="button" id="dialog-cancel">취소</button>
        </div>
    </div>
</div>

<!-- Log path management (administrators only; filled by viewer.js using textContent) -->
<c:if test="${admin}">
<div id="manage-backdrop" class="backdrop hidden">
    <div class="dialog dialog-wide" role="dialog" aria-modal="true" aria-labelledby="manage-title">
        <h2 id="manage-title">로그 경로 관리</h2>
        <div id="manage-bases" class="manage-bases"></div>
        <div id="manage-list" class="dialog-list"></div>
        <form id="manage-form" class="manage-form" autocomplete="off">
            <h3>새 로그 등록</h3>
            <div class="form-row">
                <label for="f-type">종류</label>
                <select id="f-type">
                    <option value="file">파일</option>
                    <option value="dir">디렉터리</option>
                </select>
            </div>
            <div class="form-row">
                <label for="f-path">경로</label>
                <input id="f-path" type="text" maxlength="1024" placeholder="/home/user/app1/logs/app.log" required>
            </div>
            <div class="form-row" id="row-pattern">
                <label for="f-pattern">파일 패턴</label>
                <input id="f-pattern" type="text" maxlength="200" placeholder="*.log,*.out">
            </div>
            <div class="form-row">
                <label for="f-name">이름</label>
                <input id="f-name" type="text" maxlength="100" placeholder="(선택) 표시 이름">
            </div>
            <div class="form-row">
                <label for="f-group">분류</label>
                <input id="f-group" type="text" maxlength="100" placeholder="(선택) 예: Tomcat">
            </div>
            <div class="form-row">
                <label for="f-app">애플리케이션</label>
                <input id="f-app" type="text" maxlength="100" placeholder="(선택) 예: APP1">
            </div>
            <div class="form-row">
                <label for="f-desc">설명</label>
                <input id="f-desc" type="text" maxlength="100" placeholder="(선택)">
            </div>
            <div id="manage-msg" class="manage-msg" role="status"></div>
            <div class="dialog-actions">
                <button type="submit" id="manage-add">등록</button>
                <button type="button" id="manage-close">닫기</button>
            </div>
        </form>
    </div>
</div>
</c:if>

<script src="<c:url value='/resources/js/viewer.js'/>"></script>
</body>
</html>
