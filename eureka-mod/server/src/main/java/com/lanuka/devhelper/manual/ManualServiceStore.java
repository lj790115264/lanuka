package com.lanuka.devhelper.manual;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * In-memory store of manually-managed service definitions, snapshotted to a JSON file.
 * Every mutation is persisted immediately (temp file + atomic move) so manual entries
 * survive server restarts and are re-registered on startup.
 */
@Component
public class ManualServiceStore {

    private static final Logger log = LoggerFactory.getLogger(ManualServiceStore.class);

    private final DevHelperProperties properties;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** Key: uppercaseAppName + "/" + instanceId. */
    private final Map<String, ManualServiceDefinition> definitions = new LinkedHashMap<>();

    public ManualServiceStore(DevHelperProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void load() {
        Path file = snapshotFile();
        if (!Files.exists(file)) {
            log.info("No manual-services snapshot at {} - starting empty", file);
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            Snapshot snapshot = mapper.readValue(bytes, Snapshot.class);
            definitions.clear();
            if (snapshot.services != null) {
                for (ManualServiceDefinition def : snapshot.services) {
                    definitions.put(key(def), def);
                }
            }
            log.info("Loaded {} manual service definition(s) from {}", definitions.size(), file);
        } catch (IOException e) {
            log.error("Failed to load manual-services snapshot {}: {}", file, e.getMessage(), e);
        }
    }

    public List<ManualServiceDefinition> list() {
        return definitions.values().stream()
                .sorted(Comparator.comparing(ManualServiceDefinition::getAppName)
                        .thenComparing(ManualServiceDefinition::getInstanceId))
                .collect(Collectors.toList());
    }

    public ManualServiceDefinition get(String appName, String instanceId) {
        return definitions.get(key(normalizeAppName(appName), instanceId));
    }

    public void put(ManualServiceDefinition def) {
        definitions.put(key(def), def);
        persist();
    }

    public ManualServiceDefinition remove(String appName, String instanceId) {
        ManualServiceDefinition removed = definitions.remove(key(normalizeAppName(appName), instanceId));
        if (removed != null) {
            persist();
        }
        return removed;
    }

    public boolean isManual(String appName, String instanceId) {
        return definitions.containsKey(key(normalizeAppName(appName), instanceId));
    }

    public static String normalizeAppName(String appName) {
        return appName == null ? null : appName.trim().toUpperCase();
    }

    private String key(ManualServiceDefinition def) {
        return key(def.getAppName(), def.getInstanceId());
    }

    private String key(String appName, String instanceId) {
        return normalizeAppName(appName) + "/" + instanceId;
    }

    private Path snapshotFile() {
        return Paths.get(properties.getDataDir(), "manual-services.json");
    }

    private void persist() {
        Path file = snapshotFile();
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Snapshot snapshot = new Snapshot();
            snapshot.services = new ArrayList<>(definitions.values());
            byte[] json = mapper.writeValueAsBytes(snapshot);
            Files.write(tmp, json,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, file,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("Failed to persist manual-services snapshot {}: {}", file, e.getMessage(), e);
        }
    }

    /** JSON snapshot shape. */
    static class Snapshot {
        public int version = 1;
        public List<ManualServiceDefinition> services = new ArrayList<>();
    }
}
