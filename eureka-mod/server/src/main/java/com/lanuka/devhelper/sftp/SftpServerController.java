package com.lanuka.devhelper.sftp;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Admin API for the embedded SFTP server. Error conventions mirror the other
 * modules ({error} bodies with 400/503). Requests carry X-Admin-Token when
 * configured (AdminTokenFilter guards /admin/api).
 *
 * GET  /admin/api/sftp/status  - {enabled, started, port, username, rootDir, ...}
 * GET  /admin/api/sftp/config  - current config (password never echoed)
 * PUT  /admin/api/sftp/config   - validate, persist, hot-restart; blank password keeps stored
 * POST /admin/api/sftp/start|stop|restart
 */
@RestController
@RequestMapping("/admin/api/sftp")
public class SftpServerController {

    private final SftpServerService service;

    public SftpServerController(SftpServerService service) {
        this.service = service;
    }

    @GetMapping("/status")
    public Object status() {
        if (!service.isEnabled()) {
            return notStarted();
        }
        SftpServerConfig cfg = service.configView();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", true);
        m.put("started", service.isStarted());
        m.put("port", cfg.getPort());
        m.put("username", cfg.getUsername());
        m.put("rootDir", cfg.getRootDir());
        m.put("authorizedKeysPath", cfg.getAuthorizedKeysPath());
        m.put("hasPassword", service.hasPassword());
        m.put("liveSessions", service.liveSessionCount());
        if (!service.isStarted()) {
            m.put("error", service.getLastError());
        }
        return m;
    }

    @GetMapping("/config")
    public Object config() {
        if (!service.isEnabled()) {
            return notStarted();
        }
        return service.configView();
    }

    @PutMapping("/config")
    public Object saveConfig(@RequestBody Map<String, Object> body) {
        if (!service.isEnabled()) {
            return notStarted();
        }
        SftpServerConfig incoming = new SftpServerConfig();
        incoming.setPort(intOf(body.get("port"), 2222));
        incoming.setUsername(str(body.get("username")));
        incoming.setPassword(str(body.get("password")));
        incoming.setRootDir(str(body.get("rootDir")));
        incoming.setAuthorizedKeysPath(str(body.get("authorizedKeysPath")));

        String error = service.applyConfig(incoming);
        if (error != null) {
            return badRequest(error);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("saved", true);
        m.put("started", service.isStarted());
        return m;
    }

    @PostMapping("/start")
    public Object start() {
        if (!service.isEnabled()) {
            return notStarted();
        }
        String error = service.start();
        if (error != null) {
            return badRequest(error);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("started", true);
        return m;
    }

    @PostMapping("/stop")
    public Object stop() {
        if (!service.isEnabled()) {
            return notStarted();
        }
        service.stop();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("started", false);
        return m;
    }

    @PostMapping("/restart")
    public Object restart() {
        if (!service.isEnabled()) {
            return notStarted();
        }
        String error = service.restart();
        if (error != null) {
            return badRequest(error);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("started", true);
        return m;
    }

    // ------------------------------------------------------------ exposed-root files

    /** Lists one directory inside the SFTP root (path relative to root, blank = root). */
    @GetMapping("/files")
    public Object listFiles(@RequestParam(value = "path", required = false, defaultValue = "") String path) {
        if (!service.isEnabled()) {
            return notStarted();
        }
        try {
            return service.listFiles(path);
        } catch (java.io.FileNotFoundException e) {
            return notFound(e.getMessage());
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        } catch (Exception e) {
            return internalError("list failed: " + e.getMessage());
        }
    }

    /** Streams a file from the SFTP root (browser download, UTF-8 filename). */
    @GetMapping("/files/download")
    public void downloadFile(@RequestParam("path") String path, javax.servlet.http.HttpServletResponse response)
            throws java.io.IOException {
        if (!service.isEnabled()) {
            response.setStatus(503);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"error\":\"SFTP module disabled\"}");
            return;
        }
        SftpServerService.LocalFile file;
        try {
            file = service.downloadFile(path);
        } catch (java.io.FileNotFoundException e) {
            response.setStatus(404);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"error\":\"" + e.getMessage() + "\"}");
            return;
        } catch (IllegalArgumentException e) {
            response.setStatus(400);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"error\":\"" + e.getMessage() + "\"}");
            return;
        }
        String name = file.path.getFileName().toString();
        response.setContentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setHeader("Content-Disposition", org.springframework.http.ContentDisposition.attachment()
                .filename(name, java.nio.charset.StandardCharsets.UTF_8).build().toString());
        response.setContentLengthLong(file.size);
        java.nio.file.Files.copy(file.path, response.getOutputStream());
        response.flushBuffer();
    }

    /** Deletes a file or directory (recursive) inside the SFTP root. */
    @DeleteMapping("/files")
    public Object deleteFile(@RequestParam("path") String path) {
        if (!service.isEnabled()) {
            return notStarted();
        }
        try {
            return service.deleteFile(path);
        } catch (java.io.FileNotFoundException e) {
            return notFound(e.getMessage());
        } catch (IllegalArgumentException e) {
            return badRequest(e.getMessage());
        } catch (Exception e) {
            return internalError("delete failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ helpers

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static int intOf(Object o, int dflt) {
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        try {
            return o == null ? dflt : Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    private ResponseEntity<Object> notStarted() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(errorBody("SFTP module disabled (devhelper.sftp.enabled=false)"));
    }

    private ResponseEntity<Object> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorBody(message));
    }

    private ResponseEntity<Object> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody(message));
    }

    private ResponseEntity<Object> internalError(String message) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(errorBody(message));
    }

    private static Map<String, Object> errorBody(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message);
        return m;
    }
}
