package com.lanuka.devhelper.sftp;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.lanuka.devhelper.config.DevHelperProperties;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.sshd.common.config.keys.AuthorizedKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;

/**
 * Embedded SFTP server (Apache MINA sshd): exposes one local directory to any
 * SFTP client (FileZilla, scp, JSch, ...) with password or public-key auth.
 *
 * The whole config lives in {data-dir}/sftp/server.json and is hot-reloadable:
 * saving a new config restarts the listener. The SSH host key is persisted
 * ({data-dir}/sftp/hostkey.pem) so clients do not see a changed key on restart.
 */
@Component
public class SftpServerService {

    private static final Logger log = LoggerFactory.getLogger(SftpServerService.class);

    private final DevHelperProperties properties;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final Object monitor = new Object();
    private SftpServerConfig config;
    private SshServer sshd;
    private boolean started;
    private String lastError = "";
    /** Counted via SessionListener so the console can show live sessions. */
    private final AtomicInteger liveSessions = new AtomicInteger();

    public SftpServerService(DevHelperProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void load() {
        Path file = configFile();
        if (Files.exists(file)) {
            try {
                config = mapper.readValue(Files.readAllBytes(file), SftpServerConfig.class);
                log.info("[SFTP] loaded server config from {}", file);
            } catch (IOException e) {
                log.error("[SFTP] failed to read config {}: {} - using defaults", file, e.getMessage(), e);
            }
        }
        if (config == null) {
            config = new SftpServerConfig();
            persist();
        }
    }

    /**
     * Validates and applies a new config: persists it, then restarts the listener
     * when it is running. A blank password means "keep the stored one".
     *
     * @return error message, or null when applied
     */
    public String applyConfig(SftpServerConfig incoming) {
        synchronized (monitor) {
            SftpServerConfig next = new SftpServerConfig();
            next.setPort(incoming.getPort());
            next.setUsername(incoming.getUsername() == null ? "" : incoming.getUsername().trim());
            if (incoming.getPassword() != null && !incoming.getPassword().isEmpty()) {
                next.setPassword(incoming.getPassword());
            } else {
                next.setPassword(config.getPassword());
            }
            next.setRootDir(incoming.getRootDir() == null ? "" : incoming.getRootDir().trim());
            next.setAuthorizedKeysPath(incoming.getAuthorizedKeysPath() == null ? "" : incoming.getAuthorizedKeysPath().trim());

            String error = validate(next);
            if (error != null) {
                return error;
            }
            config = next;
            persist();
        }
        if (properties.getSftp().isEnabled()) {
            return restart();
        }
        return null;
    }

    private String validate(SftpServerConfig cfg) {
        if (cfg.getPort() <= 0 || cfg.getPort() > 65535) {
            return "port must be within 1-65535";
        }
        if (cfg.getUsername().isEmpty()) {
            return "username is required";
        }
        if (!cfg.hasPassword()) {
            return "password is required";
        }
        String rootError = ensureRootDir(cfg);
        return rootError;
    }

    // ------------------------------------------------------------ lifecycle

    /** Starts the listener. Returns an error message or null on success. */
    public String start() {
        synchronized (monitor) {
            if (started) {
                return null;
            }
            return startLocked();
        }
    }

    public void stop() {
        synchronized (monitor) {
            stopLocked();
        }
    }

    /** Applies the current config by restarting. Returns an error or null. */
    public String restart() {
        synchronized (monitor) {
            stopLocked();
            return startLocked();
        }
    }

    @PreDestroy
    public void shutdown() {
        synchronized (monitor) {
            stopLocked();
        }
    }

    // ------------------------------------------------------------ exposed-root file management

    /** Maximum entries a recursive delete may remove (anti-runaway guard). */
    private static final int MAX_DELETE_ENTRIES = 10000;

    /** A regular file inside the exposed root, ready for download. */
    public static class LocalFile {
        public final Path path;
        public final long size;

        LocalFile(Path path, long size) {
            this.path = path;
            this.size = size;
        }
    }

    /**
     * Resolves a client-supplied relative path inside the exposed root and rejects
     * escapes ("..", absolute paths) - the admin API must never read beyond the root.
     */
    private Path guarded(String relative) throws IOException {
        Path root = resolvedRootDir().toAbsolutePath().normalize();
        String rel = relative == null ? "" : relative.trim().replace('\\', '/');
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        Path target = rel.isEmpty() ? root : root.resolve(rel).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("path escapes the SFTP root: " + relative);
        }
        return target;
    }

    /** Slash-style path of a directory inside the root, "/" for the root itself. */
    private String relativePathOf(Path target) throws IOException {
        Path root = resolvedRootDir().toAbsolutePath().normalize();
        String rel = root.relativize(target.toAbsolutePath().normalize()).toString().replace('\\', '/');
        return rel.isEmpty() ? "/" : "/" + rel;
    }

    /** Lists one directory inside the exposed root; dirs first, then names asc. */
    public Map<String, Object> listFiles(String relative) throws IOException {
        Path target = guarded(relative);
        if (!Files.exists(target)) {
            throw new java.io.FileNotFoundException("no such path: " + relative);
        }
        if (!Files.isDirectory(target)) {
            throw new IllegalArgumentException("not a directory: " + relative);
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(target)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                boolean dir = Files.isDirectory(p);
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("name", name);
                e.put("dir", dir);
                e.put("size", dir ? 0L : Files.size(p));
                e.put("mtime", Files.getLastModifiedTime(p).toMillis());
                entries.add(e);
            }
        }
        entries.sort(java.util.Comparator
                .comparing((Map<String, Object> m) -> !Boolean.TRUE.equals(m.get("dir")))
                .thenComparing(m -> String.valueOf(m.get("name"))));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", relativePathOf(target));
        result.put("entries", entries);
        return result;
    }

    /** Resolves a regular file inside the exposed root for download. */
    public LocalFile downloadFile(String relative) throws IOException {
        Path target = guarded(relative);
        if (!Files.exists(target)) {
            throw new java.io.FileNotFoundException("no such file: " + relative);
        }
        if (!Files.isRegularFile(target)) {
            throw new IllegalArgumentException("not a regular file: " + relative);
        }
        return new LocalFile(target, Files.size(target));
    }

    /** Deletes a file or directory (recursive, capped) inside the exposed root. */
    public Map<String, Object> deleteFile(String relative) throws IOException {
        Path root = resolvedRootDir().toAbsolutePath().normalize();
        Path target = guarded(relative);
        if (!Files.exists(target)) {
            throw new java.io.FileNotFoundException("no such path: " + relative);
        }
        if (target.equals(root)) {
            throw new IllegalArgumentException("cannot delete the SFTP root itself");
        }
        int[] count = {0};
        Files.walkFileTree(target, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                if (++count[0] > MAX_DELETE_ENTRIES) {
                    throw new IOException("refusing to delete: exceeds " + MAX_DELETE_ENTRIES + " entries");
                }
                Files.delete(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                if (++count[0] > MAX_DELETE_ENTRIES) {
                    throw new IOException("refusing to delete: exceeds " + MAX_DELETE_ENTRIES + " entries");
                }
                Files.delete(dir);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", relativePathOf(target));
        result.put("entries", count[0]);
        return result;
    }

    private void stopLocked() {
        if (!started) {
            return;
        }
        SshServer s = sshd;
        sshd = null;
        started = false;
        liveSessions.set(0);
        try {
            if (s != null) {
                s.stop(true);
            }
        } catch (IOException e) {
            log.warn("[SFTP] error while stopping: {}", e.getMessage());
        }
        log.info("[SFTP] server stopped");
    }

    private String startLocked() {
        try {
            SshServer next = buildServer(config);
            next.start();
            sshd = next;
            started = true;
            lastError = "";
            log.info("[SFTP] server started - sftp://{}@127.0.0.1:{} -> root {}",
                    config.getUsername(), config.getPort(), resolvedRootDir());
            return null;
        } catch (Exception e) {
            started = false;
            lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.error("[SFTP] failed to start on port {}: {}", config.getPort(), lastError, e);
            return "start failed: " + lastError;
        }
    }

    // ------------------------------------------------------------ state

    public boolean isEnabled() {
        return properties.getSftp().isEnabled();
    }

    public boolean isStarted() {
        synchronized (monitor) {
            return started;
        }
    }

    public String getLastError() {
        synchronized (monitor) {
            return lastError;
        }
    }

    public int liveSessionCount() {
        return liveSessions.get();
    }

    /** Config as shown by the admin API - never exposes the stored password. */
    public SftpServerConfig configView() {
        synchronized (monitor) {
            SftpServerConfig view = new SftpServerConfig();
            view.setPort(config.getPort());
            view.setUsername(config.getUsername());
            view.setPassword("");
            view.setRootDir(resolvedRootDir().toString());
            view.setAuthorizedKeysPath(resolvedAuthorizedKeysPath().toString());
            return view;
        }
    }

    /** The actual stored password, for the authenticator only. */
    String currentPassword() {
        synchronized (monitor) {
            return config.getPassword();
        }
    }

    /** Whether a password is stored - lets the UI require it only on first save. */
    public boolean hasPassword() {
        synchronized (monitor) {
            return config.hasPassword();
        }
    }

    // ------------------------------------------------------------ internals

    private SshServer buildServer(SftpServerConfig cfg) throws IOException {
        Path root = resolvedRootDir();
        ensureRootDir(cfg);

        SshServer server = SshServer.setUpDefaultServer();
        server.setPort(cfg.getPort());
        // Persisted host key: clients must not see a changed fingerprint on restart.
        SimpleGeneratorHostKeyProvider hostKeys = new SimpleGeneratorHostKeyProvider();
        hostKeys.setPath(dataDir().resolve("sftp").resolve("hostkey.pem"));
        hostKeys.setAlgorithm("RSA");
        hostKeys.setKeySize(2048);
        server.setKeyPairProvider(hostKeys);

        String expectedUser = cfg.getUsername();
        String expectedPassword = cfg.getPassword();
        server.setPasswordAuthenticator((username, password, session) ->
                expectedUser.equals(username) && expectedPassword.equals(password));
        server.setPublickeyAuthenticator((username, key, session) ->
                expectedUser.equals(username) && isKeyAuthorized(key));

        server.setSubsystemFactories(Collections.singletonList(new SftpSubsystemFactory()));
        server.setFileSystemFactory(new VirtualFileSystemFactory(root));
        server.addSessionListener(new SessionListener() {
            @Override
            public void sessionCreated(Session session) {
                liveSessions.incrementAndGet();
            }

            @Override
            public void sessionEvent(Session session, Event event) {
                // not used
            }

            @Override
            public void sessionClosed(Session session) {
                liveSessions.decrementAndGet();
            }
        });
        return server;
    }

    /** Parses the authorized_keys file (OpenSSH format, one public key per line). */
    private boolean isKeyAuthorized(PublicKey key) {
        Path file = resolvedAuthorizedKeysPath();
        if (!Files.exists(file)) {
            return false;
        }
        try {
            List<AuthorizedKeyEntry> entries = AuthorizedKeyEntry.readAuthorizedKeys(file);
            for (AuthorizedKeyEntry entry : entries) {
                PublicKey parsed = entry.resolvePublicKey(null, PublicKeyEntryResolver.IGNORING);
                if (parsed != null && parsed.equals(key)) {
                    return true;
                }
            }
        } catch (Exception e) {
            log.warn("[SFTP] failed to parse authorized_keys {}: {}", file, e.getMessage());
        }
        return false;
    }

    /** Prepares the exposed root directory if it does not exist yet. */
    private String ensureRootDir(SftpServerConfig cfg) {
        try {
            Files.createDirectories(resolvedRootDir());
            return null;
        } catch (IOException e) {
            return "cannot create root directory: " + e.getMessage();
        }
    }

    private Path resolvedRootDir() {
        String configured = config.getRootDir();
        if (configured != null && !configured.trim().isEmpty()) {
            return Paths.get(configured.trim());
        }
        return dataDir().resolve("sftp").resolve("root");
    }

    private Path resolvedAuthorizedKeysPath() {
        String configured = config.getAuthorizedKeysPath();
        if (configured != null && !configured.trim().isEmpty()) {
            return Paths.get(configured.trim());
        }
        return dataDir().resolve("sftp").resolve("authorized_keys");
    }

    private Path dataDir() {
        return Paths.get(properties.getDataDir());
    }

    private Path configFile() {
        return dataDir().resolve("sftp").resolve("server.json");
    }

    private void persist() {
        Path file = configFile();
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            byte[] json = mapper.writeValueAsBytes(config);
            Files.write(tmp, json,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, file,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("[SFTP] failed to persist config {}: {}", file, e.getMessage(), e);
        }
    }
}
