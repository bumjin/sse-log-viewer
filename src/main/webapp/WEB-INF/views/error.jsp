<%@ page contentType="text/html; charset=UTF-8" pageEncoding="UTF-8" isErrorPage="true" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<!DOCTYPE html>
<html lang="ko">
<head>
    <meta charset="UTF-8">
    <title>오류 - Log Viewer</title>
    <link rel="stylesheet" href="<c:url value='/resources/css/viewer.css'/>">
</head>
<body>
<header class="topbar"><h1>Java Server Log Viewer</h1></header>
<main class="error-page">
    <h2>요청을 처리할 수 없습니다.</h2>
    <p>페이지를 찾을 수 없거나 서버에서 오류가 발생했습니다. 관리자에게 문의하세요.</p>
    <p><a href="<c:url value='/'/>">처음으로</a></p>
</main>
</body>
</html>
