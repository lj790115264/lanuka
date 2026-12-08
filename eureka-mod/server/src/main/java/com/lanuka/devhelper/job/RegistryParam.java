package com.lanuka.devhelper.job;

/**
 * Wire-compatible replica of xxl-job 2.3.0 com.xxl.job.core.biz.model.RegistryParam:
 * executor POSTs this to /api/registry every 30s (registryKey=appname,
 * registryValue="http://ip:port/").
 */
public class RegistryParam {

    private String registryGroup;
    private String registryKey;
    private String registryValue;

    public String getRegistryGroup() {
        return registryGroup;
    }

    public void setRegistryGroup(String registryGroup) {
        this.registryGroup = registryGroup;
    }

    public String getRegistryKey() {
        return registryKey;
    }

    public void setRegistryKey(String registryKey) {
        this.registryKey = registryKey;
    }

    public String getRegistryValue() {
        return registryValue;
    }

    public void setRegistryValue(String registryValue) {
        this.registryValue = registryValue;
    }
}
