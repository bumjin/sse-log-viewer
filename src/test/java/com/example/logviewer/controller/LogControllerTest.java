package com.example.logviewer.controller;

import com.example.logviewer.config.LogViewerProperties;
import com.example.logviewer.security.AuthInterceptor;
import com.example.logviewer.security.ContainerUserResolver;
import com.example.logviewer.service.CommonAllowedPathPolicy;
import com.example.logviewer.service.ConnectionLimiter;
import com.example.logviewer.service.LogService;
import com.example.logviewer.service.LogStreamService;
import com.example.logviewer.stream.LogFileStreamManager;
import com.example.logviewer.stream.StreamSettings;
import com.example.logviewer.util.SecurePathResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.Collections;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LogControllerTest {

    @TempDir
    Path tmp;

    MockMvc mvc;
    LogFileStreamManager manager;
    Path logFile;

    @BeforeEach
    void setUp() throws IOException {
        Path dir = Files.createDirectories(tmp.resolve("logs")).toRealPath();
        logFile = Files.write(dir.resolve("app.log"), "hello\n".getBytes("UTF-8"));
        Path outside = Files.write(Files.createDirectories(tmp.resolve("other")).resolve("secret.log"), "s\n".getBytes("UTF-8"));

        Properties p = new Properties();
        p.setProperty("log.entry.app.path", logFile.toString());
        p.setProperty("log.entry.app.name", "app.log");
        p.setProperty("log.entry.secret.path", outside.toString());
        p.setProperty("log.max.connections.per.user", "1");
        LogViewerProperties props = new LogViewerProperties(p);

        SecurePathResolver resolver = new SecurePathResolver(Collections.singletonList(dir.toString()));
        LogService logService = new LogService(props, resolver, new CommonAllowedPathPolicy(resolver));
        StreamSettings settings = StreamSettings.from(props);
        manager = new LogFileStreamManager(settings, resolver::resolve);
        LogStreamService streams = new LogStreamService(logService, manager,
                new ConnectionLimiter(1, 10), props);

        mvc = MockMvcBuilders.standaloneSetup(new LogController(logService, streams, props))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new AuthInterceptor(new ContainerUserResolver(props)))
                .build();
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    private static Principal user(final String name) {
        return () -> name;
    }

    @Test
    void unauthenticatedIsRejected() throws Exception {
        mvc.perform(get("/api/logs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/stream").param("id", "app")).andExpect(status().isUnauthorized());
    }

    @Test
    void listContainsOnlyAllowedLogsAndNoServerErrors() throws Exception {
        MvcResult r = mvc.perform(get("/api/logs").principal(user("bob")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value("app"))
                .andReturn();
        assertFalse(r.getResponse().getContentAsString().contains("secret"));
    }

    @Test
    void unknownAndForbiddenIdsGetSafeErrors() throws Exception {
        mvc.perform(get("/api/stream").principal(user("bob")).param("id", "nope"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("로그 파일을 찾을 수 없습니다."));

        MvcResult r = mvc.perform(get("/api/stream").principal(user("bob")).param("id", "secret"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("로그 파일에 접근할 수 없습니다."))
                .andReturn();
        String body = r.getResponse().getContentAsString();
        assertFalse(body.contains(tmp.toString()), "file system path leaked");
        assertFalse(body.contains("Exception"), "stack trace leaked");
    }

    @Test
    void pathParameterIsNotAccepted() throws Exception {
        mvc.perform(get("/api/stream").principal(user("bob")).param("id", "/etc/passwd"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/stream").principal(user("bob")).param("id", "../../etc/passwd"))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ administration

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return r -> {
            ((org.springframework.mock.web.MockHttpServletRequest) r).addUserRole("logviewer-admin");
            return r;
        };
    }

    private String json(String type, String path) {
        return "{\"type\":\"" + type + "\",\"path\":\"" + path.replace("\\", "\\\\") + "\",\"name\":\"등록 로그\"}";
    }

    @Test
    void adminEndpointsRequireAdminRole() throws Exception {
        mvc.perform(get("/api/admin/entries").principal(user("bob")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        mvc.perform(get("/api/admin/entries").principal(user("root")).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedBases.length()").value(1));
    }

    @Test
    void postWithoutCsrfHeaderIsRejectedEvenForAdmin() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/entries")
                        .principal(user("root")).with(admin())
                        .contentType("application/json").content(json("file", logFile.toString())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/logs").principal(user("bob")))
                .andExpect(jsonPath("$.length()").value(1)); // nothing was registered
    }

    @Test
    void nonAdminCannotRegister() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/entries")
                        .principal(user("bob")).header("X-Requested-With", "LogViewer")
                        .contentType("application/json").content(json("file", logFile.toString())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    @Test
    void adminRegistersAndRemovesALog() throws Exception {
        Path extra = Files.write(logFile.resolveSibling("extra.log"), "x\n".getBytes("UTF-8"));
        MvcResult r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/entries")
                        .principal(user("root")).with(admin()).header("X-Requested-With", "LogViewer")
                        .contentType("application/json").content(json("file", extra.toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.editable").value(true))
                .andReturn();
        String id = com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/logs").principal(user("bob")))
                .andExpect(jsonPath("$.length()").value(2));

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/admin/entries/" + id)
                        .principal(user("root")).with(admin()).header("X-Requested-With", "LogViewer"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/logs").principal(user("bob")))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void adminCannotRegisterForbiddenPaths() throws Exception {
        for (String bad : new String[]{"/etc/passwd", "../../etc/passwd", tmp.resolve("other/secret.log").toString()}) {
            MvcResult r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/entries")
                            .principal(user("root")).with(admin()).header("X-Requested-With", "LogViewer")
                            .contentType("application/json").content(json("file", bad)))
                    .andExpect(status().isForbidden())
                    .andReturn();
            String body = r.getResponse().getContentAsString();
            assertFalse(body.contains("Exception"), body);
        }
    }

    @Test
    void malformedBodyIsA400() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/entries")
                        .principal(user("root")).with(admin()).header("X-Requested-With", "LogViewer")
                        .contentType("application/json").content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void connectionLimitReturns429() throws Exception {
        mvc.perform(get("/api/stream").principal(user("bob")).param("id", "app"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/stream").principal(user("bob")).param("id", "app"))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith("application/json"));
        // another user is unaffected
        mvc.perform(get("/api/stream").principal(user("alice")).param("id", "app"))
                .andExpect(status().isOk());
        assertTrue(manager.getOpenFileCount() == 1);
    }
}
