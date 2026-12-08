package com.lanuka.devhelper.job;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Admin -> executor HTTP remoting, semantically aligned with official
 * xxl-job 2.3.0 XxlJobRemotingUtil: POST JSON, 3s connect timeout,
 * XXL-JOB-ACCESS-TOKEN header when a token is configured, HTTP 200 +
 * ReturnT JSON on success. JDK HttpURLConnection keeps the server module
 * dependency-free.
 */
public final class JobRemotingUtil {

    public static final String ACCESS_TOKEN_HEADER = "XXL-JOB-ACCESS-TOKEN";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JobRemotingUtil() {
    }

    /**
     * POST a JSON body to {@code address + path} and parse the ReturnT reply.
     * Raises IOException on connect/read failures; HTTP != 200 also raises
     * (official executors always answer 200 with a ReturnT body).
     */
    public static XxlReturn<Object> postJson(String address, String path, String accessToken,
                                             Object body, int timeoutMs) throws IOException {
        String url = normalizeAddress(address) + path;
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(Math.max(timeoutMs, 3000));
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setDoInput(true);
        conn.setUseCaches(false);
        conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
        conn.setRequestProperty("Accept-Charset", "application/json;charset=UTF-8");
        conn.setRequestProperty("connection", "Keep-Alive");
        if (accessToken != null && accessToken.trim().length() > 0) {
            conn.setRequestProperty(ACCESS_TOKEN_HEADER, accessToken);
        }
        byte[] payload = body == null ? new byte[0] : MAPPER.writeValueAsBytes(body);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
            os.flush();
        }
        int status = conn.getResponseCode();
        byte[] resp = readAll(status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (status != 200) {
            throw new IOException("HTTP " + status + " from " + url
                    + (resp == null ? "" : ": " + new String(resp, StandardCharsets.UTF_8)));
        }
        if (resp == null) {
            throw new IOException("empty response from " + url);
        }
        return MAPPER.readValue(resp, XxlReturn.class);
    }

    /** Executors register as "http://ip:port/"; tolerate inputs without the trailing slash. */
    public static String normalizeAddress(String address) {
        String a = address.trim();
        return a.endsWith("/") ? a : a + "/";
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        try (InputStream is = in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
}
