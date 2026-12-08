package com.lanuka.devhelper.es.sync;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persisted configuration for the ES sync module: datasources + tasks in one
 * JSON file ({data-dir}/es/sync/config.json), temp file + atomic move.
 */
@Component
public class EsSyncStore {

    private static final Logger log = LoggerFactory.getLogger(EsSyncStore.class);

    private final DevHelperProperties properties;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final Map<String, EsSyncDatasource> datasources = new LinkedHashMap<>();
    private final Map<String, EsSyncTask> tasks = new LinkedHashMap<>();

    public EsSyncStore(DevHelperProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void load() {
        Path file = configFile();
        if (!Files.exists(file)) {
            return;
        }
        try {
            Snapshot snapshot = mapper.readValue(Files.readAllBytes(file), Snapshot.class);
            if (snapshot.datasources != null) {
                for (EsSyncDatasource ds : snapshot.datasources) {
                    if (ds.id != null) {
                        datasources.put(ds.id, ds);
                    }
                }
            }
            if (snapshot.tasks != null) {
                for (EsSyncTask task : snapshot.tasks) {
                    if (task.id != null) {
                        tasks.put(task.id, task);
                    }
                }
            }
            log.info("[ES] loaded {} sync datasource(s) and {} task(s) from {}",
                    datasources.size(), tasks.size(), file);
        } catch (IOException e) {
            log.error("[ES] failed to load sync config {}: {}", file, e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------ datasources

    public synchronized List<EsSyncDatasource> listDatasources() {
        return new ArrayList<>(datasources.values());
    }

    public synchronized EsSyncDatasource getDatasource(String id) {
        return datasources.get(id);
    }

    public synchronized void putDatasource(EsSyncDatasource ds) {
        datasources.put(ds.id, ds);
        persist();
    }

    public synchronized EsSyncDatasource removeDatasource(String id) {
        EsSyncDatasource removed = datasources.remove(id);
        if (removed != null) {
            persist();
        }
        return removed;
    }

    // ------------------------------------------------------------ tasks

    public synchronized List<EsSyncTask> listTasks() {
        return new ArrayList<>(tasks.values());
    }

    public synchronized EsSyncTask getTask(String id) {
        return tasks.get(id);
    }

    public synchronized void putTask(EsSyncTask task) {
        tasks.put(task.id, task);
        persist();
    }

    public synchronized EsSyncTask removeTask(String id) {
        EsSyncTask removed = tasks.remove(id);
        if (removed != null) {
            persist();
        }
        return removed;
    }

    // ------------------------------------------------------------ persistence

    private Path configFile() {
        return Paths.get(properties.getDataDir(), "es", "sync", "config.json");
    }

    private void persist() {
        Path file = configFile();
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Snapshot snapshot = new Snapshot();
            snapshot.datasources = new ArrayList<>(datasources.values());
            snapshot.tasks = new ArrayList<>(tasks.values());
            byte[] json = mapper.writeValueAsBytes(snapshot);
            Files.write(tmp, json,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("[ES] failed to persist sync config {}: {}", file, e.getMessage(), e);
        }
    }

    static class Snapshot {
        public int version = 1;
        public List<EsSyncDatasource> datasources = new ArrayList<>();
        public List<EsSyncTask> tasks = new ArrayList<>();
    }
}
