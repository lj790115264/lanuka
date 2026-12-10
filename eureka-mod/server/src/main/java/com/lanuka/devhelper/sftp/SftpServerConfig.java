package com.lanuka.devhelper.sftp;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Runtime-editable SFTP server configuration, snapshotted to
 * {data-dir}/sftp/server.json. The password never travels back through the
 * admin API (see {@link #hasPassword}); saving a blank password keeps the
 * stored one.
 */
public class SftpServerConfig {

    private int port = 2222;
    private String username = "devhelper";
    private String password = "devhelper";
    /** Local directory exposed over SFTP. Blank = {data-dir}/sftp/root. */
    private String rootDir = "";
    /** Blank = {data-dir}/sftp/authorized_keys. */
    private String authorizedKeysPath = "";

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getRootDir() {
        return rootDir;
    }

    public void setRootDir(String rootDir) {
        this.rootDir = rootDir;
    }

    public String getAuthorizedKeysPath() {
        return authorizedKeysPath;
    }

    public void setAuthorizedKeysPath(String authorizedKeysPath) {
        this.authorizedKeysPath = authorizedKeysPath;
    }

    @JsonIgnore
    public boolean hasPassword() {
        return password != null && !password.isEmpty();
    }
}
