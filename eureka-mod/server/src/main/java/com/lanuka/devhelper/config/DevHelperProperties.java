package com.lanuka.devhelper.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * DevHelper extension settings (distinct from eureka.* official server settings).
 */
@Component
@ConfigurationProperties(prefix = "devhelper")
public class DevHelperProperties {

    /**
     * Directory holding the manual-services JSON snapshot.
     * Default anchors to the user home so the data location is independent of the
     * process working directory (jar, IDE and desktop-shell launches all share it).
     * Override with devhelper.data-dir.
     */
    private String dataDir = System.getProperty("user.home") + "/.devhelper/data";

    private final Admin admin = new Admin();

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public Admin getAdmin() {
        return admin;
    }

    public static class Admin {
        /** When non-empty, /admin/api requests must carry header X-Admin-Token with this value. */
        private String token = "";

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }
    }
}
