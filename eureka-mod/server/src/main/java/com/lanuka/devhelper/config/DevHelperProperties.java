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
}
