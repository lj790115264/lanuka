package com.lanuka.devhelper.cli;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The "cli" binding handed to local Groovy job scripts: a thin convenience
 * wrapper over {@link CliService}. One instance per execution so the kill /
 * timeout stop-flag can be checked on every call (cooperative cancellation:
 * scripts that ignore interrupts still stop at their next cli call).
 */
public class GroovyCliHelper {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CliService cli;
    private final Supplier<Boolean> stopped;

    public GroovyCliHelper(CliService cli, Supplier<Boolean> stopped) {
        this.cli = cli;
        this.stopped = stopped;
    }

    /** Result of one invocation: property access (r.status / r.body) plus json() helpers. */
    public static class CliResult {
        private final Map<String, Object> data;

        CliResult(Map<String, Object> data) {
            this.data = data;
        }

        public Map<String, Object> getData() {
            return data;
        }

        public int getStatus() {
            return (int) data.get("status");
        }

        public String getBody() {
            return String.valueOf(data.get("body"));
        }

        public String getInstanceId() {
            return String.valueOf(data.get("instanceId"));
        }

        public boolean isOk() {
            return getStatus() >= 200 && getStatus() < 300;
        }

        /** Parse the response body as JSON (object or array). */
        public Object json() throws IOException {
            return MAPPER.readValue(getBody(), Object.class);
        }

        /** Parse the response body as a JSON object. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> jsonMap() throws IOException {
            return MAPPER.readValue(getBody(), Map.class);
        }

        @Override
        public String toString() {
            return "[CLI " + getStatus() + " " + data.get("instanceId") + " " + data.get("durationMs") + "ms] "
                    + getBody();
        }
    }

    private void checkStop() {
        if (stopped != null && Boolean.TRUE.equals(stopped.get())) {
            throw new IllegalStateException("groovy job stopped (killed or timed out)");
        }
    }

    private CliResult run(Map<String, Object> spec) throws IOException {
        checkStop();
        return new CliResult(cli.invoke(
                (String) spec.get("app"),
                (String) spec.get("instanceId"),
                (String) spec.getOrDefault("method", "GET"),
                (String) spec.get("path"),
                (Map<String, String>) spec.get("headers"),
                (String) spec.get("body"),
                (String) spec.get("contentType"),
                (Integer) spec.get("timeoutMs")));
    }

    // --------------------------------------------------------- shortcut API

    public CliResult get(String app, String path) throws IOException {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("app", app);
        spec.put("path", path);
        return run(spec);
    }

    public CliResult post(String app, String path, String body) throws IOException {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("app", app);
        spec.put("method", "POST");
        spec.put("path", path);
        spec.put("body", body);
        return run(spec);
    }

    public CliResult put(String app, String path, String body) throws IOException {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("app", app);
        spec.put("method", "PUT");
        spec.put("path", path);
        spec.put("body", body);
        return run(spec);
    }

    public CliResult delete(String app, String path) throws IOException {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("app", app);
        spec.put("method", "DELETE");
        spec.put("path", path);
        return run(spec);
    }

    /** Full control: request(app, method, path, body) or request(app, method, path, body, headers). */
    public CliResult request(String app, String method, String path, String body) throws IOException {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("app", app);
        spec.put("method", method);
        spec.put("path", path);
        spec.put("body", body);
        return run(spec);
    }

    public CliResult request(String app, String method, String path, String body, Map<String, String> headers)
            throws IOException {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("app", app);
        spec.put("method", method);
        spec.put("path", path);
        spec.put("body", body);
        spec.put("headers", headers);
        return run(spec);
    }

    /** All registered apps and instances (appname, instanceId, ipAddr, port, status, address). */
    public List<Map<String, Object>> apps() {
        checkStop();
        return cli.appsSnapshot();
    }
}
