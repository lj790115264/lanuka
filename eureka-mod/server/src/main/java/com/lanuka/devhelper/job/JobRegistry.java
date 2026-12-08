package com.lanuka.devhelper.job;

import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory executor registry: appname -> (address -> last beat millis).
 * Timings mirror official xxl-job 2.3.0 RegistryConfig: 30s beat, dead after 90s.
 */
@Component
public class JobRegistry {

    private static final Logger log = LoggerFactory.getLogger(JobRegistry.class);

    /** Official RegistryConfig.BEAT_TIMEOUT: executors re-register every 30s. */
    public static final int BEAT_TIMEOUT_SECONDS = 30;
    /** Official RegistryConfig.DEAD_TIMEOUT: beats older than 3x beat are dead. */
    public static final int DEAD_TIMEOUT_SECONDS = BEAT_TIMEOUT_SECONDS * 3;

    private final DevHelperProperties props;

    private final ConcurrentHashMap<String, ConcurrentHashMap<String, Long>> registry = new ConcurrentHashMap<>();

    public JobRegistry(DevHelperProperties props) {
        this.props = props;
    }

    /** Executor beat: create or refresh one appname/address entry. */
    public void register(String appname, String address) {
        registry.computeIfAbsent(appname, k -> new ConcurrentHashMap<>()).put(address, System.currentTimeMillis());
        log.info("[JOB] registry beat: app={} address={}", appname, address);
    }

    /** Executor graceful shutdown: drop the address, and the app entry when it becomes empty. */
    public void remove(String appname, String address) {
        ConcurrentHashMap<String, Long> addrs = registry.get(appname);
        if (addrs == null) {
            return;
        }
        addrs.remove(address);
        if (addrs.isEmpty()) {
            registry.remove(appname, addrs);
        }
        log.info("[JOB] registry remove: app={} address={}", appname, address);
    }

    /** Alive (recently beaten) addresses of one app, sorted. Empty when unknown. */
    public List<String> aliveAddresses(String appname) {
        ConcurrentHashMap<String, Long> addrs = registry.get(appname);
        if (addrs == null) {
            return new ArrayList<>();
        }
        long deadline = System.currentTimeMillis() - DEAD_TIMEOUT_SECONDS * 1000L;
        List<String> alive = new ArrayList<>();
        for (Map.Entry<String, Long> e : addrs.entrySet()) {
            if (e.getValue() >= deadline) {
                alive.add(e.getKey());
            }
        }
        alive.sort(Comparator.naturalOrder());
        return alive;
    }

    public int appCount() {
        return registry.size();
    }

    public int addressCount() {
        int n = 0;
        for (ConcurrentHashMap<String, Long> addrs : registry.values()) {
            n += addrs.size();
        }
        return n;
    }

    /** Snapshot for the admin console: apps with address freshness flags. */
    public List<Map<String, Object>> appsSnapshot() {
        long now = System.currentTimeMillis();
        long deadline = now - DEAD_TIMEOUT_SECONDS * 1000L;
        List<String> names = new ArrayList<>(registry.keySet());
        names.sort(Comparator.naturalOrder());
        List<Map<String, Object>> apps = new ArrayList<>();
        for (String appname : names) {
            Map<String, Object> app = new LinkedHashMap<>();
            app.put("appname", appname);
            List<Long> beats = new ArrayList<>(registry.get(appname).values());
            beats.sort(Comparator.naturalOrder());
            List<Map<String, Object>> addresses = new ArrayList<>();
            for (Map.Entry<String, Long> e : registry.get(appname).entrySet()) {
                Map<String, Object> aj = new LinkedHashMap<>();
                aj.put("address", e.getKey());
                aj.put("lastHeartbeat", e.getValue());
                aj.put("alive", e.getValue() >= deadline);
                addresses.add(aj);
            }
            app.put("addresses", addresses);
            apps.add(app);
        }
        return apps;
    }

    /** Official JobRegistryHelper monitor cadence: sweep dead addresses every beat interval. */
    @Scheduled(fixedDelay = BEAT_TIMEOUT_SECONDS * 1000L)
    public void pruneDead() {
        if (!props.getJob().isEnabled() || registry.isEmpty()) {
            return;
        }
        long deadline = System.currentTimeMillis() - DEAD_TIMEOUT_SECONDS * 1000L;
        int removed = 0;
        for (ConcurrentHashMap<String, Long> addrs : registry.values()) {
            for (Map.Entry<String, Long> e : addrs.entrySet()) {
                if (e.getValue() < deadline) {
                    addrs.remove(e.getKey());
                    removed++;
                }
            }
        }
        registry.values().removeIf(ConcurrentHashMap::isEmpty);
        if (removed > 0) {
            log.info("[JOB] pruned {} dead executor address(es)", removed);
        }
    }
}
