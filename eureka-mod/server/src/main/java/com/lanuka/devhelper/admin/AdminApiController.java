package com.lanuka.devhelper.admin;

import com.lanuka.devhelper.manual.ManualServiceDefinition;
import com.lanuka.devhelper.manual.ManualServiceRegistrar;
import com.lanuka.devhelper.manual.ManualServiceStore;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.appinfo.LeaseInfo;
import com.netflix.discovery.shared.Application;
import com.netflix.discovery.shared.Applications;
import com.netflix.eureka.registry.PeerAwareInstanceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin REST API backing the management UI. All endpoints live under /admin/api;
 * the Eureka REST surface itself (/eureka/apps...) is untouched official behavior.
 */
@RestController
@RequestMapping("/admin/api")
public class AdminApiController {

    private static final Logger log = LoggerFactory.getLogger(AdminApiController.class);

    private final PeerAwareInstanceRegistry registry;
    private final ManualServiceStore store;
    private final ManualServiceRegistrar registrar;

    public AdminApiController(PeerAwareInstanceRegistry registry, ManualServiceStore store,
                              ManualServiceRegistrar registrar) {
        this.registry = registry;
        this.store = store;
        this.registrar = registrar;
    }

    // ---------------------------------------------------------------- overview

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();

        Map<String, Object> server = new LinkedHashMap<>();
        long startTime = ManagementFactory.getRuntimeMXBean().getStartTime();
        server.put("startTime", startTime);
        server.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
        server.put("renewsLastMin", registry.getNumOfRenewsInLastMin());
        server.put("renewalThreshold", registry.getNumOfRenewsPerMinThreshold());
        server.put("selfPreservationEnabled", registry.isSelfPreservationModeEnabled());
        // Official method name (sic, with typo) returns int: 1 = below threshold
        server.put("belowRenewThreshold", registry.isBelowRenewThresold() == 1);
        result.put("server", server);

        List<Map<String, Object>> appList = new ArrayList<>();
        int totalInstances = 0;
        Applications applications = registry.getApplications();
        if (applications != null) {
            for (Application app : applications.getRegisteredApplications()) {
                Map<String, Object> appJson = new LinkedHashMap<>();
                String appName = app.getName();
                boolean hasManual = false;
                List<Map<String, Object>> instances = new ArrayList<>();
                for (InstanceInfo info : app.getInstances()) {
                    instances.add(instanceJson(info));
                    if (store.isManual(appName, info.getInstanceId())) {
                        hasManual = true;
                    }
                }
                totalInstances += instances.size();
                appJson.put("name", appName);
                appJson.put("manual", hasManual);
                appJson.put("instances", instances);
                appList.add(appJson);
            }
        }
        result.put("apps", appList);
        result.put("totalInstances", totalInstances);
        return result;
    }

    private Map<String, Object> instanceJson(InstanceInfo info) {
        Map<String, Object> json = new LinkedHashMap<>();
        String appName = info.getAppName();
        String instanceId = info.getInstanceId();
        json.put("appName", appName);
        json.put("instanceId", instanceId);
        json.put("hostName", info.getHostName());
        json.put("ipAddr", info.getIPAddr());
        json.put("port", info.getPort());
        json.put("status", info.getStatus().name());
        json.put("overriddenStatus", info.getOverriddenStatus().name());
        json.put("vipAddress", info.getVIPAddress());
        json.put("manual", store.isManual(appName, instanceId));
        json.put("metadata", info.getMetadata());
        json.put("lastDirtyTimestamp", info.getLastDirtyTimestamp());
        json.put("lastUpdatedTimestamp", info.getLastUpdatedTimestamp());
        LeaseInfo lease = info.getLeaseInfo();
        if (lease != null) {
            Map<String, Object> leaseJson = new LinkedHashMap<>();
            leaseJson.put("renewalIntervalInSecs", lease.getRenewalIntervalInSecs());
            leaseJson.put("durationInSecs", lease.getDurationInSecs());
            leaseJson.put("registrationTimestamp", lease.getRegistrationTimestamp());
            leaseJson.put("lastRenewalTimestamp", lease.getRenewalTimestamp());
            leaseJson.put("evictionTimestamp", lease.getEvictionTimestamp());
            leaseJson.put("serviceUpTimestamp", lease.getServiceUpTimestamp());
            json.put("leaseInfo", leaseJson);
        }
        return json;
    }

    // ---------------------------------------------------------- manual services

    @GetMapping("/manual")
    public Map<String, Object> listManual() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> defs = new ArrayList<>();
        for (ManualServiceDefinition def : store.list()) {
            defs.add(defJson(def));
        }
        result.put("services", defs);
        return result;
    }

    @PostMapping("/manual")
    public ResponseEntity<Map<String, Object>> createManual(@RequestBody ManualServiceDefinition body) {
        String error = normalizeAndValidate(body, true);
        if (error != null) {
            return badRequest(error);
        }
        if (store.get(body.getAppName(), body.getInstanceId()) != null) {
            return status(HttpStatus.CONFLICT, "instanceId already exists: "
                    + body.getAppName() + "/" + body.getInstanceId());
        }
        store.put(body);
        registrar.registerInternal(body);
        log.info("Manual service added: {} / {} -> {}:{}", body.getAppName(), body.getInstanceId(),
                body.getIpAddr(), body.getPort());
        return ResponseEntity.ok(defJson(body));
    }

    @PutMapping("/manual/{appName}/{instanceId}")
    public ResponseEntity<Map<String, Object>> updateManual(@PathVariable String appName,
                                                            @PathVariable String instanceId,
                                                            @RequestBody ManualServiceDefinition body) {
        ManualServiceDefinition existing = store.get(appName, instanceId);
        if (existing == null) {
            return notFound("manual service not found: " + appName + "/" + instanceId);
        }
        // Apply incoming changes onto the existing definition, keeping identity fields
        existing.setIpAddr(firstNonBlank(body.getIpAddr(), existing.getIpAddr()));
        existing.setPort(body.getPort() != null ? body.getPort() : existing.getPort());
        existing.setSecurePort(body.getSecurePort() != null ? body.getSecurePort() : existing.getSecurePort());
        if (body.getHostName() != null && !body.getHostName().trim().isEmpty()) {
            existing.setHostName(body.getHostName().trim());
        }
        if (body.getVipAddress() != null && !body.getVipAddress().trim().isEmpty()) {
            existing.setVipAddress(body.getVipAddress().trim());
        }
        if (body.getStatus() != null && !body.getStatus().trim().isEmpty()) {
            existing.setStatus(body.getStatus().trim());
        }
        if (body.getMetadata() != null) {
            existing.setMetadata(body.getMetadata());
        }
        String error = validate(existing);
        if (error != null) {
            return badRequest(error);
        }
        store.put(existing);
        registrar.reRegister(existing);
        log.info("Manual service updated: {} / {}", existing.getAppName(), existing.getInstanceId());
        return ResponseEntity.ok(defJson(existing));
    }

    @PutMapping("/manual/{appName}/{instanceId}/status")
    public ResponseEntity<Map<String, Object>> updateManualStatus(@PathVariable String appName,
                                                                  @PathVariable String instanceId,
                                                                  @RequestParam("value") String value) {
        ManualServiceDefinition existing = store.get(appName, instanceId);
        if (existing == null) {
            return notFound("manual service not found: " + appName + "/" + instanceId);
        }
        InstanceInfo.InstanceStatus status = parseStatus(value);
        if (status == null) {
            return badRequest("invalid status: " + value);
        }
        existing.setStatus(status.name());
        store.put(existing);
        registrar.reRegister(existing);
        return ResponseEntity.ok(defJson(existing));
    }

    @DeleteMapping("/manual/{appName}/{instanceId}")
    public ResponseEntity<Map<String, Object>> deleteManual(@PathVariable String appName,
                                                            @PathVariable String instanceId) {
        ManualServiceDefinition removed = store.remove(appName, instanceId);
        if (removed == null) {
            return notFound("manual service not found: " + appName + "/" + instanceId);
        }
        registrar.cancelRegistration(appName, instanceId);
        log.info("Manual service deleted: {} / {}", ManualServiceStore.normalizeAppName(appName), instanceId);
        return ResponseEntity.ok(defJson(removed));
    }

    // ------------------------------------------------- status override (any instance)

    @PostMapping("/instance/{appName}/{instanceId}/status")
    public ResponseEntity<Map<String, Object>> overrideInstanceStatus(@PathVariable String appName,
                                                                      @PathVariable String instanceId,
                                                                      @RequestParam("value") String value) {
        InstanceInfo.InstanceStatus status = parseStatus(value);
        if (status == null) {
            return badRequest("invalid status: " + value);
        }
        boolean ok = registry.statusUpdate(
                ManualServiceStore.normalizeAppName(appName), instanceId, status, null, false);
        if (!ok) {
            return notFound("instance not found: " + appName + "/" + instanceId);
        }
        log.info("Status override applied to {} / {} -> {}", appName, instanceId, status);
        return ResponseEntity.ok(okResult("status", status.name()));
    }

    @DeleteMapping("/instance/{appName}/{instanceId}/status")
    public ResponseEntity<Map<String, Object>> deleteInstanceStatusOverride(@PathVariable String appName,
                                                                            @PathVariable String instanceId,
                                                                            @RequestParam(value = "value",
                                                                                    defaultValue = "UP")
                                                                            String restoreTo) {
        InstanceInfo.InstanceStatus status = parseStatus(restoreTo);
        if (status == null) {
            return badRequest("invalid status: " + restoreTo);
        }
        boolean ok = registry.deleteStatusOverride(
                ManualServiceStore.normalizeAppName(appName), instanceId, status, null, false);
        if (!ok) {
            return notFound("instance not found: " + appName + "/" + instanceId);
        }
        log.info("Status override removed from {} / {} (restore {})", appName, instanceId, status);
        return ResponseEntity.ok(okResult("status", status.name()));
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> defJson(ManualServiceDefinition def) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("appName", def.getAppName());
        json.put("instanceId", def.getInstanceId());
        json.put("hostName", def.getHostName());
        json.put("ipAddr", def.getIpAddr());
        json.put("port", def.getPort());
        json.put("securePort", def.getSecurePort());
        json.put("vipAddress", def.getVipAddress());
        json.put("status", def.getStatus());
        json.put("metadata", def.getMetadata());
        return json;
    }

    /**
     * Normalizes identity/defaults in place. Returns an error message, or null when valid.
     */
    private String normalizeAndValidate(ManualServiceDefinition def, boolean generateIdentity) {
        if (def.getAppName() == null || def.getAppName().trim().isEmpty()) {
            return "appName is required";
        }
        String appName = ManualServiceStore.normalizeAppName(def.getAppName());
        if (!appName.matches("[A-Z0-9][A-Z0-9_.-]*")) {
            return "appName must contain only letters, digits, '_', '.', '-' (got: " + appName + ")";
        }
        def.setAppName(appName);

        if (def.getIpAddr() == null || def.getIpAddr().trim().isEmpty()) {
            return "ipAddr is required";
        }
        def.setIpAddr(def.getIpAddr().trim());

        if (def.getPort() == null || def.getPort() < 1 || def.getPort() > 65535) {
            return "port must be within 1..65535";
        }
        if (def.getSecurePort() != null && (def.getSecurePort() < 1 || def.getSecurePort() > 65535)) {
            return "securePort must be within 1..65535";
        }

        if (def.getHostName() == null || def.getHostName().trim().isEmpty()) {
            def.setHostName(def.getIpAddr());
        } else {
            def.setHostName(def.getHostName().trim());
        }

        if (def.getVipAddress() == null || def.getVipAddress().trim().isEmpty()) {
            def.setVipAddress(appName.toLowerCase());
        } else {
            def.setVipAddress(def.getVipAddress().trim());
        }

        if (generateIdentity) {
            if (def.getInstanceId() == null || def.getInstanceId().trim().isEmpty()) {
                def.setInstanceId(appName + ":" + def.getIpAddr() + ":" + def.getPort());
            } else {
                def.setInstanceId(def.getInstanceId().trim());
            }
        } else if (def.getInstanceId() == null || def.getInstanceId().trim().isEmpty()) {
            return "instanceId is required";
        }

        if (def.getStatus() == null || def.getStatus().trim().isEmpty()) {
            def.setStatus("UP");
        } else {
            def.setStatus(def.getStatus().trim());
        }

        return validate(def);
    }

    private String validate(ManualServiceDefinition def) {
        if (parseStatus(def.getStatus()) == null) {
            return "invalid status: " + def.getStatus();
        }
        if (def.getPort() == null || def.getPort() < 1 || def.getPort() > 65535) {
            return "port must be within 1..65535";
        }
        return null;
    }

    private InstanceInfo.InstanceStatus parseStatus(String value) {
        if (value == null) {
            return null;
        }
        try {
            return InstanceInfo.InstanceStatus.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String firstNonBlank(String a, String fallback) {
        return (a != null && !a.trim().isEmpty()) ? a.trim() : fallback;
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        return status(HttpStatus.BAD_REQUEST, message);
    }

    private ResponseEntity<Map<String, Object>> notFound(String message) {
        return status(HttpStatus.NOT_FOUND, message);
    }

    private ResponseEntity<Map<String, Object>> status(HttpStatus httpStatus, String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("error", message);
        return ResponseEntity.status(httpStatus).body(body);
    }

    private Map<String, Object> okResult(String key, Object value) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(key, value);
        return body;
    }
}
