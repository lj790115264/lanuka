package com.lanuka.devhelper.manual;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A service instance entered by hand through the admin API / UI.
 * Persisted as-is in the JSON snapshot; translated to an {@code InstanceInfo}
 * by {@link ManualServiceRegistrar} when (re)registering with the Eureka registry.
 */
public class ManualServiceDefinition {

    /** Eureka app name, always UPPERCASE after normalization (Eureka convention). */
    private String appName;

    /** Defaults to APP:IP:PORT when not supplied. */
    private String instanceId;

    /** Defaults to ipAddr when not supplied. */
    private String hostName;

    private String ipAddr;

    private Integer port;

    /** Optional HTTPS port; when present the secure port is advertised as enabled. */
    private Integer securePort;

    /** Defaults to appName lowercase, so Feign/LoadBalancer can discover by service name. */
    private String vipAddress;

    /** One of UP / DOWN / STARTING / OUT_OF_SERVICE / UNKNOWN. Default UP. */
    private String status;

    /** Free-form metadata shown to clients (e.g. management.port, zone). */
    private Map<String, String> metadata = new LinkedHashMap<>();

    public String getAppName() {
        return appName;
    }

    public void setAppName(String appName) {
        this.appName = appName;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }

    public String getHostName() {
        return hostName;
    }

    public void setHostName(String hostName) {
        this.hostName = hostName;
    }

    public String getIpAddr() {
        return ipAddr;
    }

    public void setIpAddr(String ipAddr) {
        this.ipAddr = ipAddr;
    }

    public Integer getPort() {
        return port;
    }

    public void setPort(Integer port) {
        this.port = port;
    }

    public Integer getSecurePort() {
        return securePort;
    }

    public void setSecurePort(Integer securePort) {
        this.securePort = securePort;
    }

    public String getVipAddress() {
        return vipAddress;
    }

    public void setVipAddress(String vipAddress) {
        this.vipAddress = vipAddress;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Map<String, String> getMetadata() {
        return metadata;
    }

    public void setMetadata(Map<String, String> metadata) {
        this.metadata = metadata;
    }
}
