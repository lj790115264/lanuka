package com.lanuka.devhelper.sftp;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.KeyPair;
import com.jcraft.jsch.Session;
import com.lanuka.devhelper.config.DevHelperProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Vector;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the embedded SFTP server end-to-end with a real JSch client:
 * password and public-key auth, file upload/download round trip, hot config
 * changes (port/account), and stop/start lifecycle.
 */
class SftpServerServiceTest {

    @TempDir
    Path tempDir;

    private DevHelperProperties properties;
    private SftpServerService service;

    @BeforeEach
    void startServer() throws Exception {
        properties = new DevHelperProperties();
        properties.setDataDir(tempDir.resolve("data").toString());
        service = new SftpServerService(properties);
        service.load();

        SftpServerConfig cfg = new SftpServerConfig();
        cfg.setPort(freePort());
        cfg.setUsername("tester");
        cfg.setPassword("secret");
        cfg.setRootDir("");
        cfg.setAuthorizedKeysPath("");
        assertNull(service.applyConfig(cfg));
        assertTrue(service.isStarted());
    }

    @AfterEach
    void stopServer() {
        if (service != null) {
            service.shutdown();
        }
    }

    private static int freePort() throws Exception {
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    // ------------------------------------------------------------ JSch client helpers

    private Session openSession(String user, String password, Path keyFile) throws Exception {
        JSch jsch = new JSch();
        if (keyFile != null) {
            jsch.addIdentity(keyFile.toString());
        }
        Session s = jsch.getSession(user, "127.0.0.1", service.configView().getPort());
        if (keyFile == null) {
            s.setPassword(password);
        }
        s.setConfig("StrictHostKeyChecking", "no");
        s.connect(10000);
        return s;
    }

    private ChannelSftp openChannel(Session session) throws Exception {
        ChannelSftp ch = (ChannelSftp) session.openChannel("sftp");
        ch.connect(10000);
        return ch;
    }

    // ------------------------------------------------------------ tests

    @Test
    void passwordAuthRoundTrip() throws Exception {
        Path root = tempDir.resolve("data/sftp/root");
        byte[] payload = "hello sftp 你好".getBytes(StandardCharsets.UTF_8);

        Session session = openSession("tester", "secret", null);
        ChannelSftp ch = openChannel(session);
        try {
            assertEquals("/", ch.pwd());

            ch.put(new ByteArrayInputStream(payload), "/hello.txt", ChannelSftp.OVERWRITE);
            assertArrayEquals(payload, Files.readAllBytes(root.resolve("hello.txt")));

            @SuppressWarnings("unchecked")
            Vector<ChannelSftp.LsEntry> ls = ch.ls("/");
            assertTrue(ls.stream().anyMatch(e -> "hello.txt".equals(e.getFilename())));

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ch.get("/hello.txt", out);
            assertArrayEquals(payload, out.toByteArray());

            ch.mkdir("/dir");
            ch.rename("/hello.txt", "/dir/renamed.txt");
            assertTrue(Files.exists(root.resolve("dir/renamed.txt")));
            assertFalse(Files.exists(root.resolve("hello.txt")));
        } finally {
            ch.disconnect();
            session.disconnect();
        }
    }

    @Test
    void wrongPasswordIsRejected() throws Exception {
        boolean rejected = false;
        try {
            Session session = openSession("tester", "wrong", null);
            session.disconnect();
        } catch (com.jcraft.jsch.JSchException e) {
            rejected = e.getMessage().contains("Auth fail");
        }
        assertTrue(rejected, "wrong password must be rejected with an auth failure");
    }

    @Test
    void publicKeyAuthRoundTrip() throws Exception {
        // generate a keypair with JSch, append the public key to authorized_keys (OpenSSH format)
        JSch jsch = new JSch();
        KeyPair keyPair = KeyPair.genKeyPair(jsch, KeyPair.ECDSA, 256);
        Path keyFile = tempDir.resolve("id_ecdsa");
        try (OutputStream os = Files.newOutputStream(keyFile)) {
            keyPair.writePrivateKey(os);
        }
        ByteArrayOutputStream pub = new ByteArrayOutputStream();
        keyPair.writePublicKey(pub, "tester");
        Path authorizedKeys = tempDir.resolve("data/sftp/authorized_keys");
        Files.write(authorizedKeys, pub.toByteArray());

        byte[] payload = "via key".getBytes(StandardCharsets.UTF_8);
        Session session = openSession("tester", "ignored", keyFile);
        ChannelSftp ch = openChannel(session);
        try {
            ch.put(new ByteArrayInputStream(payload), "/key.txt", ChannelSftp.OVERWRITE);
        } finally {
            ch.disconnect();
            session.disconnect();
        }
        assertArrayEquals(payload, Files.readAllBytes(tempDir.resolve("data/sftp/root/key.txt")));
    }

    @Test
    void hotConfigChangeMovesPortAndAccount() throws Exception {
        // upload with the original account first
        byte[] payload = "before".getBytes(StandardCharsets.UTF_8);
        Session session = openSession("tester", "secret", null);
        ChannelSftp ch = openChannel(session);
        try {
            ch.put(new ByteArrayInputStream(payload), "/before.txt", ChannelSftp.OVERWRITE);
        } finally {
            ch.disconnect();
            session.disconnect();
        }

        // apply a new port + new account: server must hot-restart on the new port
        int newPort = freePort();
        SftpServerConfig cfg = new SftpServerConfig();
        cfg.setPort(newPort);
        cfg.setUsername("second");
        cfg.setPassword("second-pass");
        cfg.setRootDir("");
        cfg.setAuthorizedKeysPath("");
        assertNull(service.applyConfig(cfg));
        assertTrue(service.isStarted());
        assertEquals(newPort, service.configView().getPort());

        byte[] payload2 = "after".getBytes(StandardCharsets.UTF_8);
        Session session2 = openSession("second", "second-pass", null);
        ChannelSftp ch2 = openChannel(session2);
        try {
            ch2.put(new ByteArrayInputStream(payload2), "/after.txt", ChannelSftp.OVERWRITE);
        } finally {
            ch2.disconnect();
            session2.disconnect();
        }
        assertArrayEquals(payload2, Files.readAllBytes(tempDir.resolve("data/sftp/root/after.txt")));

        // config persisted across a service reload
        SftpServerService reloaded = new SftpServerService(properties);
        reloaded.load();
        assertEquals(newPort, reloaded.configView().getPort());
        assertEquals("second", reloaded.configView().getUsername());
    }

    @Test
    void stopAndStartLifecycle() throws Exception {
        service.stop();
        assertFalse(service.isStarted());

        byte[] payload = "x".getBytes(StandardCharsets.UTF_8);
        boolean refused = false;
        try {
            Session session = openSession("tester", "secret", null);
            session.disconnect();
        } catch (com.jcraft.jsch.JSchException expected) {
            refused = true;
        }
        assertTrue(refused, "connect must be refused while the server is stopped");

        assertNull(service.start());
        assertTrue(service.isStarted());
        Session session = openSession("tester", "secret", null);
        ChannelSftp ch = openChannel(session);
        try {
            ch.put(new ByteArrayInputStream(payload), "/x.txt", ChannelSftp.OVERWRITE);
        } finally {
            ch.disconnect();
            session.disconnect();
        }
        assertTrue(Files.exists(tempDir.resolve("data/sftp/root/x.txt")));
    }

    @Test
    void invalidConfigIsRejectedWithoutStoppingCurrentServer() {
        SftpServerConfig bad = new SftpServerConfig();
        bad.setPort(70000);
        bad.setUsername("x");
        bad.setPassword("y");
        String error = service.applyConfig(bad);
        assertNotNull(error);
        assertTrue(error.contains("port"));

        // blank username rejected
        SftpServerConfig noUser = new SftpServerConfig();
        noUser.setPort(service.configView().getPort());
        noUser.setUsername("");
        noUser.setPassword("y");
        assertTrue(service.applyConfig(noUser).contains("username"));

        // original server still running with the original config
        assertTrue(service.isStarted());
        assertEquals("tester", service.configView().getUsername());
    }

    @Test
    @SuppressWarnings("unchecked")
    void rootFileManagementListsDownloadsAndDeletes() throws Exception {
        Path root = tempDir.resolve("data/sftp/root");
        Files.createDirectories(root.resolve("logs"));
        Files.write(root.resolve("logs/app.log"), "line1\nline2".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("a.txt"), "hello".getBytes(StandardCharsets.UTF_8));

        // root listing: dirs first
        Map<String, Object> listing = service.listFiles("");
        assertEquals("/", listing.get("path"));
        List<Map<String, Object>> entries = (List<Map<String, Object>>) listing.get("entries");
        assertEquals(2, entries.size());
        assertEquals("logs", entries.get(0).get("name"));
        assertEquals(Boolean.TRUE, entries.get(0).get("dir"));

        // subdirectory listing with normalized absolute-style path echo
        Map<String, Object> sub = service.listFiles("logs");
        assertEquals("/logs", sub.get("path"));

        // download resolves size and bytes
        SftpServerService.LocalFile file = service.downloadFile("logs/app.log");
        assertEquals(11, file.size);
        assertEquals("line1\nline2", new String(Files.readAllBytes(file.path), StandardCharsets.UTF_8));

        // recursive delete of the directory
        Map<String, Object> deleted = service.deleteFile("logs");
        assertEquals("/logs", deleted.get("deleted"));
        assertEquals(2, deleted.get("entries")); // 1 file + 1 dir
        assertFalse(Files.exists(root.resolve("logs")));
        assertTrue(Files.exists(root.resolve("a.txt")));

        // single file delete
        service.deleteFile("/a.txt");
        assertFalse(Files.exists(root.resolve("a.txt")));

        // missing path -> FileNotFoundException
        assertThrows(java.io.FileNotFoundException.class, () -> service.listFiles("/nope"));
        assertThrows(java.io.FileNotFoundException.class, () -> service.downloadFile("/nope.txt"));

        // path escape attempts are rejected, never read outside the root
        assertThrows(IllegalArgumentException.class, () -> service.listFiles("../"));
        assertThrows(IllegalArgumentException.class, () -> service.downloadFile("../../server.json"));
        assertThrows(IllegalArgumentException.class, () -> service.deleteFile("../data"));
        // deleting the root itself is refused
        assertThrows(IllegalArgumentException.class, () -> service.deleteFile(""));
    }
}
