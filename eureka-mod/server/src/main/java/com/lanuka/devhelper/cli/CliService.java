package com.lanuka.devhelper.cli;

import com.lanuka.devhelper.config.DevHelperProperties;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.discovery.shared.Application;
import com.netflix.eureka.registry.PeerAwareInstanceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Service-invocation CLI core: picks a live instance from the Eureka registry
 * (explicit instanceId wins, otherwise round-robin over UP instances) and
 * forwards one HTTP request to it. Registry enumeration mirrors
 * AdminApiController; transport is plain JDK HttpURLConnection to keep the
 * module dependency-free (same choice as JobRemotingUtil).
 */
@Component
public class CliService {

    private static final Logger log = LoggerFactory.getLogger(CliService.class);

    /** Hard cap on forwarded request bodies (guards accidental huge payloads). */
    public static final int MAX_REQUEST_BYTES = 1024 * 1024;

    private static final String DEFAULT_CONTENT_TYPE = "application/json;charset=UTF-8";

    private final DevHelperProperties props;
    private final PeerAwareInstanceRegistry registry;
    /** Round-robin cursor over UP instances of one app. */
    private final AtomicLong rrCursor = new AtomicLong();

    public CliService(DevHelperProperties props, PeerAwareInstanceRegistry registry) {
        this.props = props;
        this.registry = registry;
    }

    public boolean isEnabled() {
        return props.getCli().isEnabled();
    }

    /** All registered apps with their instances, appname-sorted. */
    public List<Map<String, Object>> appsSnapshot() {
        List<Application> apps = new ArrayList<>();
        for (Application app : registry.getApplications().getRegisteredApplications()) {
            apps.add(app);
        }
        apps.sort(Comparator.comparing(Application::getName));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Application app : apps) {
            Map<String, Object> aj = new LinkedHashMap<>();
            aj.put("appname", app.getName());
            List<Map<String, Object>> instances = new ArrayList<>();
            for (InstanceInfo info : sortInstances(app.getInstances())) {
                instances.add(instanceJson(info));
            }
            aj.put("instances", instances);
            result.add(aj);
        }
        return result;
    }

    /**
     * Forward one request to a registered service, JSON-envelope reply. Never
     * returns an error result: resolution problems throw CliException (mapped
     * to HTTP status by the controller).
     */
    public Map<String, Object> invoke(String app, String instanceId, String method, String path,
                                      Map<String, String> headers, String body, String contentType,
                                      Integer timeoutMs) throws IOException {
        TargetReply reply = forward(app, instanceId, method, path, headers, body, contentType, timeoutMs);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("app", reply.target.getAppName());
        result.put("instanceId", reply.target.getInstanceId());
        result.put("address", reply.target.getIPAddr() + ":" + reply.target.getPort());
        result.put("method", method.toUpperCase());
        result.put("path", path);
        result.put("status", reply.status);
        result.put("contentType", reply.contentType);
        result.put("body", new String(reply.body, StandardCharsets.UTF_8));
        result.put("truncated", reply.truncated);
        result.put("durationMs", reply.durationMs);
        return result;
    }

    /**
     * Transparent-proxy mode (raw=true in the invoke request): the target's
     * status, content-type and body pass through verbatim. The injected DevCli
     * helper in remote GLUE scripts uses this so executor-side scripts need no
     * JSON parsing.
     */
    public TargetReply forward(String app, String instanceId, String method, String path,
                               Map<String, String> headers, String body, String contentType,
                               Integer timeoutMs) throws IOException {
        InstanceInfo target = resolveInstance(app, instanceId);
        String address = target.getIPAddr() + ":" + target.getPort();
        String url = "http://" + address + (path.startsWith("/") ? path : "/" + path);
        int timeout = timeoutMs != null && timeoutMs > 0 ? Math.min(timeoutMs, 120_000)
                : props.getCli().getHttpTimeoutMs();

        byte[] payload = body == null || body.isEmpty()
                ? null
                : body.getBytes(StandardCharsets.UTF_8);
        if (payload != null && payload.length > MAX_REQUEST_BYTES) {
            throw new CliException(400, "request body exceeds " + MAX_REQUEST_BYTES + " bytes");
        }

        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(timeout);
        // PATCH is not a legal HttpURLConnection method: tunnel it via POST + override header.
        boolean patch = "PATCH".equalsIgnoreCase(method);
        conn.setRequestMethod(patch ? "POST" : method.toUpperCase());
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        if (patch) {
            conn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
        }
        if (headers != null) {
            for (Map.Entry<String, String> h : headers.entrySet()) {
                if (h.getKey() == null || h.getKey().isEmpty() || "content-length".equalsIgnoreCase(h.getKey())) {
                    continue;
                }
                conn.setRequestProperty(h.getKey(), h.getValue());
            }
        }
        if (payload != null) {
            conn.setDoOutput(true);
            if (conn.getRequestProperty("Content-Type") == null) {
                conn.setRequestProperty("Content-Type",
                        contentType == null || contentType.isEmpty() ? DEFAULT_CONTENT_TYPE : contentType);
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
        }

        long start = System.currentTimeMillis();
        int status;
        try {
            status = conn.getResponseCode();
        } catch (SocketTimeoutException e) {
            throw new CliException(504, "target did not answer within " + timeout + "ms: " + url);
        }
        InputStream in = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream();
        byte[] resp = readCapped(in, props.getCli().getMaxResponseBytes());
        boolean truncated = resp == null || resp.length >= props.getCli().getMaxResponseBytes();
        long duration = System.currentTimeMillis() - start;

        TargetReply reply = new TargetReply();
        reply.target = target;
        reply.status = status;
        reply.contentType = conn.getContentType();
        reply.body = resp == null ? new byte[0] : resp;
        reply.truncated = truncated;
        reply.durationMs = duration;
        log.info("[CLI] {} {} -> {} {} ({}ms, truncated={})", method.toUpperCase(), url, status, target.getInstanceId(), duration, truncated);
        return reply;
    }

    /** Transport result shared by the JSON envelope and the raw-proxy mode. */
    public static class TargetReply {
        public InstanceInfo target;
        public int status;
        public String contentType;
        public byte[] body;
        public boolean truncated;
        public long durationMs;
    }

    /**
     * Resolve the target instance: explicit instanceId wins (any status, so DOWN
     * instances stay directly addressable), otherwise round-robin over UP ones.
     */
    InstanceInfo resolveInstance(String app, String instanceId) {
        String name = normalizeAppName(app);
        if (name.isEmpty()) {
            throw new CliException(400, "app is required");
        }
        Application application = registry.getApplication(name);
        if (application == null || application.getInstances().isEmpty()) {
            throw new CliException(400, "no registered instances for app: " + name);
        }
        if (instanceId != null && !instanceId.trim().isEmpty()) {
            for (InstanceInfo info : application.getInstances()) {
                if (info.getInstanceId().equals(instanceId.trim())) {
                    return info;
                }
            }
            throw new CliException(404, "instance not found: " + instanceId.trim() + " (app " + name + ")");
        }
        List<InstanceInfo> up = new ArrayList<>();
        for (InstanceInfo info : application.getInstances()) {
            if (info.getStatus() == InstanceInfo.InstanceStatus.UP) {
                up.add(info);
            }
        }
        if (up.isEmpty()) {
            throw new CliException(400, "no UP instance for app: " + name);
        }
        up.sort(Comparator.comparing(InstanceInfo::getInstanceId));
        int idx = (int) (Math.floorMod(rrCursor.getAndIncrement(), up.size()));
        return up.get(idx);
    }

    /** Eureka convention: appnames are upper-case. */
    public static String normalizeAppName(String app) {
        return app == null ? "" : app.trim().toUpperCase();
    }

    private static List<InstanceInfo> sortInstances(List<InstanceInfo> instances) {
        List<InstanceInfo> copy = new ArrayList<>(instances);
        copy.sort(Comparator.comparing(InstanceInfo::getInstanceId));
        return copy;
    }

    private static Map<String, Object> instanceJson(InstanceInfo info) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("instanceId", info.getInstanceId());
        m.put("ipAddr", info.getIPAddr());
        m.put("port", info.getPort());
        m.put("status", info.getStatus().name());
        m.put("address", info.getIPAddr() + ":" + info.getPort());
        return m;
    }

    /** Reads at most cap bytes; the stream is closed whether or not it was exhausted. */
    private static byte[] readCapped(InputStream in, int cap) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream is = in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1 && bos.size() < cap) {
                int keep = Math.min(n, cap - bos.size());
                bos.write(buf, 0, keep);
            }
            return bos.toByteArray();
        }
    }

    /** Carries the HTTP status a resolution failure should map to. */
    public static class CliException extends RuntimeException {
        public final int status;

        public CliException(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
