package com.lanuka.devhelper.cli;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin API for the service-invocation CLI. Error conventions mirror
 * JobAdminController ({error} bodies with 400/404/502/503). Requests here
 * carry X-Admin-Token when configured (AdminTokenFilter guards /admin/api).
 *
 * curl -X POST http://localhost:8761/admin/api/cli/invoke \
 *   -H 'Content-Type: application/json' \
 *   -d '{"app":"USER-SERVICE","method":"GET","path":"/api/users/1"}'
 */
@RestController
@RequestMapping("/admin/api/cli")
public class CliController {

    private final CliService cliService;

    public CliController(CliService cliService) {
        this.cliService = cliService;
    }

    @GetMapping("/apps")
    public Object apps() {
        if (!cliService.isEnabled()) {
            return notStarted();
        }
        return cliService.appsSnapshot();
    }

    @PostMapping("/invoke")
    public Object invoke(@RequestBody Map<String, Object> body) {
        if (!cliService.isEnabled()) {
            return notStarted();
        }
        String app = str(body.get("app"));
        if (app == null || app.trim().isEmpty()) {
            return badRequest("app is required");
        }
        String path = str(body.get("path"));
        if (path == null || path.trim().isEmpty()) {
            return badRequest("path is required");
        }
        String method = str(body.get("method"));
        if (method == null || method.trim().isEmpty()) {
            method = "GET";
        }
        if (!isValidMethod(method)) {
            return badRequest("unsupported method: " + method + " (GET/POST/PUT/DELETE/PATCH)");
        }
        @SuppressWarnings("unchecked")
        Map<String, String> headers = (Map<String, String>) body.get("headers");
        boolean raw = boolOf(body.get("raw"));
        try {
            if (raw) {
                // Transparent proxy: target status/content-type/body pass through verbatim;
                // hit instance travels in X-Devhelper-Instance (used by the GLUE DevCli helper).
                CliService.TargetReply reply = cliService.forward(app, str(body.get("instanceId")),
                        method.trim(), path.trim(), headers, str(body.get("body")),
                        str(body.get("contentType")), intOf(body.get("timeoutMs")));
                org.springframework.http.HttpHeaders out = new org.springframework.http.HttpHeaders();
                out.set(org.springframework.http.HttpHeaders.CONTENT_TYPE,
                        reply.contentType == null ? "application/octet-stream" : reply.contentType);
                out.set("X-Devhelper-Instance", reply.target.getInstanceId());
                if (reply.truncated) {
                    out.set("X-Devhelper-Truncated", "true");
                }
                int status = reply.status >= 100 && reply.status <= 599 ? reply.status : 502;
                return new ResponseEntity<>(reply.body, out, HttpStatus.valueOf(status));
            }
            return cliService.invoke(app, str(body.get("instanceId")), method.trim(), path.trim(),
                    headers, str(body.get("body")), str(body.get("contentType")),
                    intOf(body.get("timeoutMs")));
        } catch (CliService.CliException e) {
            return ResponseEntity.status(e.status).body(errorBody(e.getMessage()));
        } catch (IOException e) {
            return badGateway("call " + app.trim().toUpperCase() + " failed: " + e.getMessage());
        }
    }

    private static boolean isValidMethod(String method) {
        switch (method.trim().toUpperCase()) {
            case "GET":
            case "POST":
            case "PUT":
            case "DELETE":
            case "PATCH":
                return true;
            default:
                return false;
        }
    }

    // ------------------------------------------------------------ helpers

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static boolean boolOf(Object o) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        return o != null && "true".equalsIgnoreCase(String.valueOf(o).trim());
    }

    private static Integer intOf(Object o) {
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        try {
            return o == null ? null : Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private ResponseEntity<Object> notStarted() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(errorBody("CLI module disabled (devhelper.cli.enabled=false)"));
    }

    private ResponseEntity<Object> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorBody(message));
    }

    private ResponseEntity<Object> badGateway(String message) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(errorBody(message));
    }

    private static Map<String, Object> errorBody(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message);
        return m;
    }
}
