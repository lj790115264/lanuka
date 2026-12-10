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

    private final Mq mq = new Mq();

    private final Job job = new Job();

    private final Es es = new Es();

    private final Cli cli = new Cli();

    private final Sftp sftp = new Sftp();

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public Admin getAdmin() {
        return admin;
    }

    public Mq getMq() {
        return mq;
    }

    public Job getJob() {
        return job;
    }

    public Es getEs() {
        return es;
    }

    public Cli getCli() {
        return cli;
    }

    public Sftp getSftp() {
        return sftp;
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

    public static class Mq {
        /** Master switch for the embedded RocketMQ-compatible broker. */
        private boolean enabled = true;
        /** NameServer port: point rocketmq-client at this address. */
        private int nameserverPort = 9876;
        /** Broker port: the route table advertises this address to clients. */
        private int brokerPort = 10911;
        private String brokerName = "devhelper";
        /** Per-queue retained-message capacity (drop-oldest). */
        private int maxMessagesPerQueue = 10000;
        /** Read/write queues created per topic (2 keeps small dev setups simple). */
        private int queueCount = 2;

        public int getQueueCount() {
            return queueCount;
        }

        public void setQueueCount(int queueCount) {
            this.queueCount = queueCount;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getNameserverPort() {
            return nameserverPort;
        }

        public void setNameserverPort(int nameserverPort) {
            this.nameserverPort = nameserverPort;
        }

        public int getBrokerPort() {
            return brokerPort;
        }

        public void setBrokerPort(int brokerPort) {
            this.brokerPort = brokerPort;
        }

        public String getBrokerName() {
            return brokerName;
        }

        public void setBrokerName(String brokerName) {
            this.brokerName = brokerName;
        }

        public int getMaxMessagesPerQueue() {
            return maxMessagesPerQueue;
        }

        public void setMaxMessagesPerQueue(int maxMessagesPerQueue) {
            this.maxMessagesPerQueue = maxMessagesPerQueue;
        }
    }

    public static class Job {
        /** Master switch for the embedded XXL-Job-compatible manual scheduler. */
        private boolean enabled = true;
        /**
         * Remoting token shared with executors; must equal the executor's xxl.job.accessToken.
         * Empty on either side disables that side's token check (official 2.3.0 semantics).
         */
        private String accessToken = "";
        /** Max retained manual-trigger records in memory (drop-oldest). */
        private int maxLogEntries = 500;
        /** Read timeout for admin -> executor HTTP calls (registry beats are separate). */
        private int httpTimeoutMs = 5000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getAccessToken() {
            return accessToken;
        }

        public void setAccessToken(String accessToken) {
            this.accessToken = accessToken;
        }

        public int getMaxLogEntries() {
            return maxLogEntries;
        }

        public void setMaxLogEntries(int maxLogEntries) {
            this.maxLogEntries = maxLogEntries;
        }

        public int getHttpTimeoutMs() {
            return httpTimeoutMs;
        }

        public void setHttpTimeoutMs(int httpTimeoutMs) {
            this.httpTimeoutMs = httpTimeoutMs;
        }
    }

    public static class Es {
        /** Master switch for the embedded Elasticsearch-5.6-compatible server. */
        private boolean enabled = true;
        /** HTTP port: point elasticsearch-rest-high-level-client 5.6.x at this address. */
        private int httpPort = 9200;
        /** Reported in GET / (MainResponse) and cluster health. */
        private String clusterName = "devhelper-es";
        /** Default TTL for scroll contexts; clients may override per request (?scroll=1m). */
        private int scrollTtlSeconds = 60;
        /** Max live scroll contexts (drop-oldest). */
        private int maxScrollContexts = 100;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getHttpPort() {
            return httpPort;
        }

        public void setHttpPort(int httpPort) {
            this.httpPort = httpPort;
        }

        public String getClusterName() {
            return clusterName;
        }

        public void setClusterName(String clusterName) {
            this.clusterName = clusterName;
        }

        public int getScrollTtlSeconds() {
            return scrollTtlSeconds;
        }

        public void setScrollTtlSeconds(int scrollTtlSeconds) {
            this.scrollTtlSeconds = scrollTtlSeconds;
        }

        public int getMaxScrollContexts() {
            return maxScrollContexts;
        }

        public void setMaxScrollContexts(int maxScrollContexts) {
            this.maxScrollContexts = maxScrollContexts;
        }
    }

    public static class Sftp {
        /** Master switch for the embedded SFTP server (listener port 2222 etc. are
         *  runtime-editable via /admin/api/sftp/config, not yml). */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class Cli {
        /** Master switch for the service-invocation CLI API (/admin/api/cli). */
        private boolean enabled = true;
        /** Default read timeout for one CLI forward, overridable per request. */
        private int httpTimeoutMs = 10000;
        /** Response bytes kept per invoke; larger replies are cut and flagged truncated. */
        private int maxResponseBytes = 262144;
        /**
         * Address executors use to reach this DevHelper (embedded into the DevCli
         * helper injected into remote GLUE_GROOVY sources). localhost works when
         * the executor runs on the same host; set the LAN address otherwise.
         */
        private String publicUrl = "http://localhost:8761";
        /** Auto-append the DevCli helper class to remote GLUE_GROOVY script sources. */
        private boolean glueHelperEnabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getHttpTimeoutMs() {
            return httpTimeoutMs;
        }

        public void setHttpTimeoutMs(int httpTimeoutMs) {
            this.httpTimeoutMs = httpTimeoutMs;
        }

        public int getMaxResponseBytes() {
            return maxResponseBytes;
        }

        public void setMaxResponseBytes(int maxResponseBytes) {
            this.maxResponseBytes = maxResponseBytes;
        }

        public String getPublicUrl() {
            return publicUrl;
        }

        public void setPublicUrl(String publicUrl) {
            this.publicUrl = publicUrl;
        }

        public boolean isGlueHelperEnabled() {
            return glueHelperEnabled;
        }

        public void setGlueHelperEnabled(boolean glueHelperEnabled) {
            this.glueHelperEnabled = glueHelperEnabled;
        }
    }
}
