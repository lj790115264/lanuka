package com.lanuka.devhelper.manual;

import com.netflix.appinfo.InstanceInfo;
import com.netflix.appinfo.LeaseInfo;
import com.netflix.appinfo.MyDataCenterInfo;
import com.netflix.discovery.shared.Application;
import com.netflix.eureka.registry.PeerAwareInstanceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;

/**
 * Translates manually-managed service definitions into real Eureka registrations
 * via the official {@link PeerAwareInstanceRegistry}, so delta feeds, apps__hashcode,
 * response caching and peer machinery all behave exactly as with genuine clients.
 *
 * Injection note: spring-cloud-netflix 3.1.x declares the registry bean as
 * {@code PeerAwareInstanceRegistry}; the actual instance is spring-cloud's
 * InstanceRegistry (a PeerAwareInstanceRegistryImpl subclass), so virtual
 * dispatch reaches spring's overrides (lease resolution, event publishing).
 *
 * Lease strategy: Lease's constructor computes {@code durationInSecs * 1000} in
 * INT arithmetic - {@code Integer.MAX_VALUE} overflows to a negative duration and
 * the instance is instantly "expired" (evicted within 60s). So the lease uses the
 * largest overflow-safe value (~24.8 days) and {@link #renewAll()} renews the
 * leases hourly; each renewal pushes the expiry another lease-duration ahead
 * (Lease.renew() adds duration onto lastUpdateTimestamp), so manual instances
 * never lapse in practice.
 */
@Component
public class ManualServiceRegistrar {

    private static final Logger log = LoggerFactory.getLogger(ManualServiceRegistrar.class);

    /**
     * ~24.8 days: 2147483 * 1000 still fits in int (2147483999 < Integer.MAX_VALUE).
     * Anything larger overflows Lease's int multiply and expires instantly.
     */
    static final int MANUAL_LEASE_SECS = 2_147_483;

    /** How often the server renews manual leases (each renewal pushes expiry ~24.8d ahead). */
    private static final long RENEW_EVERY_MS = 3600_000;

    private final PeerAwareInstanceRegistry registry;
    private final ManualServiceStore store;

    public ManualServiceRegistrar(PeerAwareInstanceRegistry registry, ManualServiceStore store) {
        this.registry = registry;
        this.store = store;
    }

    /** Runs after the registry is initialized (post context refresh, post openForTraffic). */
    @EventListener(ApplicationReadyEvent.class)
    public void restoreOnStartup() {
        List<ManualServiceDefinition> defs = store.list();
        if (defs.isEmpty()) {
            return;
        }
        log.info("Re-registering {} manual service definition(s)...", defs.size());
        for (ManualServiceDefinition def : defs) {
            try {
                registerInternal(def);
                log.info("Manual service restored: {} / {} -> {}:{} ({})",
                        def.getAppName(), def.getInstanceId(), def.getIpAddr(), def.getPort(), def.getStatus());
            } catch (RuntimeException e) {
                log.error("Failed to re-register manual service {} / {}: {}",
                        def.getAppName(), def.getInstanceId(), e.getMessage(), e);
            }
        }
    }

    /** Registers (or re-registers) one manual definition. Caller must have normalized it. */
    public void registerInternal(ManualServiceDefinition def) {
        String appName = ManualServiceStore.normalizeAppName(def.getAppName());
        String instanceId = def.getInstanceId();

        // register() bumps expectedNumberOfClientsSendingRenews, cancel() decrements it:
        // cancel an existing entry first so the self-preservation math stays consistent.
        cancelIfRegistered(appName, instanceId);

        long now = System.currentTimeMillis();
        InstanceInfo info = InstanceInfo.Builder.newBuilder()
                .setAppName(appName)
                .setInstanceId(instanceId)
                .setHostName(def.getHostName())
                .setIPAddr(def.getIpAddr())
                .setPort(def.getPort())
                .setSecurePort(def.getSecurePort() != null ? def.getSecurePort() : 443)
                .enablePort(InstanceInfo.PortType.UNSECURE, true)
                .enablePort(InstanceInfo.PortType.SECURE, def.getSecurePort() != null)
                .setDataCenterInfo(new MyDataCenterInfo(MyDataCenterInfo.Name.MyOwn))
                .setStatus(InstanceInfo.InstanceStatus.valueOf(def.getStatus()))
                .setOverriddenStatus(InstanceInfo.InstanceStatus.UNKNOWN)
                .setVIPAddress(def.getVipAddress())
                .setCountryId(1)
                .setMetadata(def.getMetadata() != null ? def.getMetadata() : new HashMap<String, String>())
                .setLeaseInfo(LeaseInfo.Builder.newBuilder()
                        .setRenewalIntervalInSecs(30)
                        .setDurationInSecs(MANUAL_LEASE_SECS)
                        .setRegistrationTimestamp(now)
                        .setServiceUpTimestamp(now)
                        .build())
                .setLastDirtyTimestamp(now)
                .setLastUpdatedTimestamp(now)
                .setActionType(InstanceInfo.ActionType.ADDED)
                .build();

        registry.register(info, false);
    }

    /** Cancels the registry entry; keeps the persisted definition untouched. */
    public boolean cancelRegistration(String appName, String instanceId) {
        return cancelIfRegistered(ManualServiceStore.normalizeAppName(appName), instanceId);
    }

    private boolean cancelIfRegistered(String appName, String instanceId) {
        Application app = registry.getApplication(appName);
        if (app != null && app.getByInstanceId(instanceId) != null) {
            return registry.cancel(appName, instanceId, false);
        }
        return false;
    }

    /** Cancel + register with the definition's current state (status, address, ports...). */
    public void reRegister(ManualServiceDefinition def) {
        registerInternal(def);
    }

    /**
     * Hourly lease renewal for manual instances. Lease.renew() sets
     * lastUpdateTimestamp = now + duration, so every call keeps the instance's
     * expiry ~2x lease-duration in the future; a missing registry entry logs a
     * warning inside the registry and is otherwise harmless.
     */
    @Scheduled(fixedDelay = RENEW_EVERY_MS, initialDelay = RENEW_EVERY_MS)
    public void renewAll() {
        List<ManualServiceDefinition> defs = store.list();
        if (defs.isEmpty()) {
            return;
        }
        for (ManualServiceDefinition def : defs) {
            try {
                registry.renew(ManualServiceStore.normalizeAppName(def.getAppName()),
                        def.getInstanceId(), false);
            } catch (RuntimeException e) {
                log.warn("Manual lease renewal failed for {} / {}: {}",
                        def.getAppName(), def.getInstanceId(), e.getMessage());
            }
        }
        log.debug("Renewed {} manual lease(s)", defs.size());
    }
}
