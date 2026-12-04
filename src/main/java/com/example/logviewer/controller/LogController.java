package com.example.logviewer.controller;

import com.example.logviewer.config.LogViewerProperties;
import com.example.logviewer.model.ErrorCode;
import com.example.logviewer.model.LogEntry;
import com.example.logviewer.model.LogViewerException;
import com.example.logviewer.security.AuthInterceptor;
import com.example.logviewer.service.LogService;
import com.example.logviewer.service.LogStreamService;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin web layer: parameter handling only. Security checks, limits and streaming live in the
 * service layer. The browser only ever sends a log <em>id</em>, never a file path.
 */
@Controller
public class LogController {

    private final LogService logService;
    private final LogStreamService streamService;
    private final LogViewerProperties props;

    public LogController(LogService logService, LogStreamService streamService, LogViewerProperties props) {
        this.logService = logService;
        this.streamService = streamService;
        this.props = props;
    }

    /** Main page (JSP). */
    @GetMapping("/")
    public String index(@RequestAttribute(AuthInterceptor.USER_ATTRIBUTE) String user,
                        @RequestAttribute(AuthInterceptor.ADMIN_ATTRIBUTE) Boolean admin, Model model) {
        model.addAttribute("user", user);
        model.addAttribute("admin", props.isRegistryEnabled() && Boolean.TRUE.equals(admin));
        model.addAttribute("enabled", props.isEnabled());
        model.addAttribute("initialLines", props.getInitialLines());
        return "index";
    }

    /** Log files the current user may open (grouped by WAS type / application in the UI). */
    @GetMapping(value = "/api/logs", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public List<LogEntry.LogEntryView> list(@RequestAttribute(AuthInterceptor.USER_ATTRIBUTE) String user) {
        List<LogEntry.LogEntryView> out = new ArrayList<>();
        if (!props.isEnabled()) {
            return out;
        }
        boolean showPath = props.isShowPath();
        for (LogEntry e : logService.listEntries(user)) {
            out.add(e.toView(showPath));
        }
        return out;
    }

    /** Server-Sent Events stream: {@code init}, {@code lines}, {@code status}, {@code dropped}. */
    @GetMapping(value = "/api/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter stream(@RequestAttribute(AuthInterceptor.USER_ATTRIBUTE) String user,
                             @RequestParam("id") String id,
                             @RequestParam(value = "lines", required = false) Integer lines) {
        return streamService.open(user, id, lines);
    }

    // ------------------------------------------------------------------ administration

    /** Registered log definitions + allowed base directories (administrators only). */
    @GetMapping(value = "/api/admin/entries", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public Map<String, Object> adminList(
            @RequestAttribute(AuthInterceptor.ADMIN_ATTRIBUTE) Boolean admin) {
        requireAdmin(admin);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("allowedBases", logService.getAllowedBases());
        out.put("entries", logService.listDefinitions());
        return out;
    }

    /** Registers a log file or directory typed by an administrator (validated server side). */
    @PostMapping(value = "/api/admin/entries", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public LogService.EntryDefinition adminAdd(
            @RequestAttribute(AuthInterceptor.USER_ATTRIBUTE) String user,
            @RequestAttribute(AuthInterceptor.ADMIN_ATTRIBUTE) Boolean admin,
            @RequestBody LogService.NewEntry body) {
        requireAdmin(admin);
        return logService.addEntry(user, body);
    }

    /** Removes a browser-registered entry (entries from properties are read-only). */
    @DeleteMapping(value = "/api/admin/entries/{id:[A-Za-z0-9_-]+}", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public Map<String, Object> adminRemove(
            @RequestAttribute(AuthInterceptor.USER_ATTRIBUTE) String user,
            @RequestAttribute(AuthInterceptor.ADMIN_ATTRIBUTE) Boolean admin,
            @PathVariable("id") String id) {
        requireAdmin(admin);
        logService.removeEntry(user, id);
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("ok", true);
        return ok;
    }

    private void requireAdmin(Boolean admin) {
        if (!props.isRegistryEnabled() || admin == null || !admin) {
            throw new LogViewerException(ErrorCode.ADMIN_REQUIRED, "Admin endpoint called without permission");
        }
    }

    /** Explains why a stream cannot be opened (EventSource cannot read error bodies). */
    @GetMapping(value = "/api/check", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public Map<String, Object> check(@RequestAttribute(AuthInterceptor.USER_ATTRIBUTE) String user,
                                     @RequestParam("id") String id) {
        streamService.check(user, id);
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("ok", true);
        return ok;
    }
}
