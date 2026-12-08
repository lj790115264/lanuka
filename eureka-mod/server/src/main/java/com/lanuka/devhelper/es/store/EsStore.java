package com.lanuka.devhelper.es.store;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.lanuka.devhelper.config.DevHelperProperties;
import com.lanuka.devhelper.es.EsException;
import com.lanuka.devhelper.es.EsJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * In-memory index store snapshotted to one JSON file per index
 * ({data-dir}/es/indices/<index>.json, temp file + atomic move, same pattern as
 * ManualServiceStore). Every mutation persists its index immediately; bulk
 * callers use the apply* variants plus persistIndices to write once per batch.
 *
 * All operations are synchronized on the store: the embedded server is a
 * single-node debugging fixture and throughput is not a goal, ordering is.
 */
@Component
public class EsStore {

    private static final Logger log = LoggerFactory.getLogger(EsStore.class);

    private final DevHelperProperties properties;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final Map<String, EsIndex> indices = new LinkedHashMap<>();

    public EsStore(DevHelperProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void load() {
        Path dir = indicesDir();
        if (!Files.isDirectory(dir)) {
            log.info("[ES] no index snapshots at {} - starting empty", dir);
            return;
        }
        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : stream) {
                try {
                    Snapshot snapshot = mapper.readValue(Files.readAllBytes(file), Snapshot.class);
                    if (snapshot.name == null || snapshot.name.isEmpty()) {
                        snapshot.name = file.getFileName().toString().replaceFirst("\\.json$", "");
                    }
                    EsIndex index = new EsIndex(snapshot.name);
                    index.createdAt = snapshot.createdAt;
                    if (snapshot.settings != null) {
                        index.settings.putAll(snapshot.settings);
                    }
                    if (snapshot.mappings != null) {
                        index.mappings.putAll(snapshot.mappings);
                    }
                    if (snapshot.docs != null) {
                        for (EsDoc doc : snapshot.docs) {
                            if (doc != null && doc.id != null) {
                                index.docs.put(doc.id, doc);
                            }
                        }
                    }
                    indices.put(index.name, index);
                    count++;
                } catch (IOException | IllegalArgumentException e) {
                    log.warn("[ES] skipping unreadable index snapshot {}: {}", file, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.error("[ES] failed to list index snapshots in {}: {}", dir, e.getMessage(), e);
        }
        if (count > 0) {
            log.info("[ES] loaded {} index(es) from {}", count, dir);
        }
    }

    // ------------------------------------------------------------ index management

    public synchronized boolean hasIndex(String name) {
        return indices.containsKey(name);
    }

    public synchronized EsIndex findIndex(String name) {
        return indices.get(name);
    }

    public synchronized EsIndex requireIndex(String name) {
        EsIndex index = indices.get(name);
        if (index == null) {
            throw EsException.indexNotFound(name);
        }
        return index;
    }

    public synchronized List<EsIndex> indices() {
        return new ArrayList<>(indices.values());
    }

    public synchronized long totalDocs() {
        long total = 0;
        for (EsIndex index : indices.values()) {
            total += index.docs.size();
        }
        return total;
    }

    /** Creates an index; throws resource_already_exists_exception unless ignoreExisting. */
    public synchronized EsIndex createIndex(String name, Map<String, Object> settings,
                                            Map<String, Object> mappings, boolean ignoreExisting) {
        validateIndexName(name);
        EsIndex index = indices.get(name);
        if (index != null) {
            if (ignoreExisting) {
                return index;
            }
            throw new EsException(400, "resource_already_exists_exception",
                    "index [" + name + "] already exists", name);
        }
        index = new EsIndex(name);
        if (settings != null) {
            index.settings.putAll(settings);
        }
        if (mappings != null) {
            index.mappings.putAll(mappings);
        }
        indices.put(name, index);
        persist(index);
        return index;
    }

    /** Creates the index silently when absent (auto-create on document writes). */
    public synchronized EsIndex requireIndexOrCreate(String name) {
        validateIndexName(name);
        EsIndex index = indices.get(name);
        if (index == null) {
            index = new EsIndex(name);
            indices.put(name, index);
            persist(index);
        }
        return index;
    }

    public synchronized boolean deleteIndex(String name) {
        EsIndex removed = indices.remove(name);
        if (removed == null) {
            return false;
        }
        try {
            Files.deleteIfExists(fileFor(name));
        } catch (IOException e) {
            log.error("[ES] failed to delete snapshot file for index {}: {}", name, e.getMessage(), e);
        }
        return true;
    }

    // ------------------------------------------------------------ doc operations (persisting)

    public DocResult indexDoc(String indexName, String type, String id, Map<String, Object> source,
                              boolean createOnly, Long externalVersion) {
        DocResult result = applyIndex(indexName, type, id, source, createOnly, externalVersion);
        persistIndices(java.util.Collections.singletonList(indexName));
        return result;
    }

    public DeleteResult deleteDoc(String indexName, String type, String id) {
        DeleteResult result = applyDelete(indexName, type, id);
        if (result.found) {
            persistIndices(java.util.Collections.singletonList(indexName));
        }
        return result;
    }

    public UpdateResult updateDoc(String indexName, String type, String id,
                                  Map<String, Object> doc, Map<String, Object> upsert, boolean docAsUpsert) {
        UpdateResult result = applyUpdate(indexName, type, id, doc, upsert, docAsUpsert);
        persistIndices(java.util.Collections.singletonList(indexName));
        return result;
    }

    /** Real-time get; throws index_not_found for a missing index, null when the doc is absent. */
    public synchronized EsDoc getDoc(String indexName, String type, String id) {
        EsIndex index = requireIndex(indexName);
        EsDoc doc = index.docs.get(id);
        if (doc == null) {
            return null;
        }
        if (matchesType(doc.type, type)) {
            return doc;
        }
        return null;
    }

    /** Drops all documents of an index but keeps index/settings/mappings (sync clearBeforeRun). */
    public synchronized long clearDocs(String indexName) {
        EsIndex index = indices.get(indexName);
        if (index == null) {
            return 0;
        }
        long removed = index.docs.size();
        index.docs.clear();
        persist(index);
        return removed;
    }

    // ------------------------------------------------------------ doc operations (bulk apply, no persist)

    public synchronized DocResult applyIndex(String indexName, String type, String id, Map<String, Object> source,
                                             boolean createOnly, Long externalVersion) {
        EsIndex index = requireIndexOrCreate(indexName);
        return applyIndex(index, type, id, source, createOnly, externalVersion);
    }

    public synchronized DeleteResult applyDelete(String indexName, String type, String id) {
        EsIndex index = indices.get(indexName);
        if (index == null) {
            throw EsException.indexNotFound(indexName);
        }
        return applyDelete(index, type, id);
    }

    public synchronized UpdateResult applyUpdate(String indexName, String type, String id,
                                                 Map<String, Object> doc, Map<String, Object> upsert, boolean docAsUpsert) {
        EsIndex index = indices.get(indexName);
        if (index == null) {
            throw EsException.indexNotFound(indexName);
        }
        return applyUpdate(index, type, id, doc, upsert, docAsUpsert);
    }

    private DocResult applyIndex(EsIndex index, String type, String id, Map<String, Object> source,
                                 boolean createOnly, Long externalVersion) {
        EsDoc existing = index.docs.get(id);
        long version;
        boolean created;
        if (externalVersion != null) {
            if (existing != null && !externalGreaterThan(externalVersion, existing.version)) {
                throw versionConflict(index.name, id, existing.version,
                        "version conflict, external version [" + externalVersion + "] is not higher than current [" + existing.version + "]");
            }
            version = externalVersion;
            created = existing == null;
        } else {
            if (createOnly && existing != null) {
                throw versionConflict(index.name, id, existing.version,
                        "document already exists");
            }
            version = existing == null ? 1 : existing.version + 1;
            created = existing == null;
        }
        EsDoc doc = new EsDoc(id, type == null ? "_doc" : type, version, source);
        index.docs.put(id, doc);
        return new DocResult(index.name, doc.type, id, version, created);
    }

    private DeleteResult applyDelete(EsIndex index, String type, String id) {
        EsDoc removed = index.docs.get(id);
        if (removed == null || !matchesType(removed.type, type)) {
            return new DeleteResult(index.name, type == null ? "_doc" : type, id, false, 0);
        }
        index.docs.remove(id);
        // Real ES bumps the version on delete; mirror that number for realism.
        return new DeleteResult(index.name, removed.type, id, true, removed.version + 1);
    }

    private UpdateResult applyUpdate(EsIndex index, String type, String id,
                                     Map<String, Object> doc, Map<String, Object> upsert, boolean docAsUpsert) {
        EsDoc existing = index.docs.get(id);
        boolean typeOk = existing == null || matchesType(existing.type, type);
        if (existing != null && !typeOk) {
            existing = null;
        }
        if (existing == null) {
            if (upsert != null || docAsUpsert) {
                Map<String, Object> source = upsert != null ? upsert : doc;
                DocResult created = applyIndex(index, type, id, source, false, null);
                return new UpdateResult(created.index, created.type, created.id, created.version, "created");
            }
            throw new EsException(404, "document_missing_exception", "[" + id + "]: document missing", index.name);
        }
        Map<String, Object> merged = existing.source == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(existing.source);
        if (doc != null) {
            // ES "doc" partial update: top-level fields are replaced or added, objects not deep-merged.
            merged.putAll(doc);
        }
        long version = existing.version + 1;
        EsDoc updated = new EsDoc(id, existing.type, version, merged);
        index.docs.put(id, updated);
        return new UpdateResult(index.name, existing.type, id, version, "updated");
    }

    // ------------------------------------------------------------ persistence

    /** Persists the given indices once per batch (bulk end, sync end). */
    public synchronized void persistIndices(Collection<String> names) {
        for (String name : names) {
            EsIndex index = indices.get(name);
            if (index != null) {
                persist(index);
            }
        }
    }

    private void persist(EsIndex index) {
        Path file = fileFor(index.name);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Snapshot snapshot = new Snapshot();
            snapshot.name = index.name;
            snapshot.createdAt = index.createdAt;
            snapshot.settings = index.settings;
            snapshot.mappings = index.mappings;
            snapshot.docs = new ArrayList<>(index.docs.values());
            byte[] json = mapper.writeValueAsBytes(snapshot);
            Files.write(tmp, json,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("[ES] failed to persist index snapshot {}: {}", file, e.getMessage(), e);
        }
    }

    private Path indicesDir() {
        return Paths.get(properties.getDataDir(), "es", "indices");
    }

    private Path fileFor(String indexName) {
        return indicesDir().resolve(indexName + ".json");
    }

    // ------------------------------------------------------------ helpers

    /** 5.6 index name rules, simplified but rejecting everything unsafe as a filename. */
    static void validateIndexName(String name) {
        if (name == null || name.isEmpty()) {
            throw new EsException(400, "invalid_index_name_exception", "index name is required");
        }
        if (name.equals("_all") || name.equals(".") || name.equals("..")) {
            throw new EsException(400, "invalid_index_name_exception", "[" + name + "] is not a valid index name");
        }
        if (!name.equals(name.toLowerCase(Locale.ROOT))) {
            throw new EsException(400, "invalid_index_name_exception",
                    "[" + name + "] must be lowercase");
        }
        if (name.startsWith("_") || name.startsWith("-") || name.startsWith("+")) {
            throw new EsException(400, "invalid_index_name_exception",
                    "[" + name + "] must not start with '_', '-', or '+'");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if ("\\/*?\"<>| ,#:".indexOf(c) >= 0 || Character.isISOControl(c)) {
                throw new EsException(400, "invalid_index_name_exception",
                        "[" + name + "] contains invalid character '" + c + "'");
            }
        }
        if (name.length() > 255) {
            throw new EsException(400, "invalid_index_name_exception", "index name is too long (max 255)");
        }
    }

    /** Null, "_all" or "*" match any type; otherwise exact match. */
    public static boolean matchesType(String docType, String queryType) {
        if (queryType == null || queryType.equals("_all") || queryType.equals("*")) {
            return true;
        }
        return queryType.equals(docType);
    }

    private static boolean externalGreaterThan(long external, long current) {
        return external > current;
    }

    private static EsException versionConflict(String index, String id, long version, String message) {
        return new EsException(409, "version_conflict_engine_exception",
                "[" + id + "]: " + message, index);
    }

    // ------------------------------------------------------------ result records (protocol-neutral)

    public static class DocResult {
        public final String index;
        public final String type;
        public final String id;
        public final long version;
        public final boolean created;

        public DocResult(String index, String type, String id, long version, boolean created) {
            this.index = index;
            this.type = type;
            this.id = id;
            this.version = version;
            this.created = created;
        }
    }

    public static class DeleteResult {
        public final String index;
        public final String type;
        public final String id;
        public final boolean found;
        public final long version;

        public DeleteResult(String index, String type, String id, boolean found, long version) {
            this.index = index;
            this.type = type;
            this.id = id;
            this.found = found;
            this.version = version;
        }
    }

    public static class UpdateResult {
        public final String index;
        public final String type;
        public final String id;
        public final long version;
        public final String result;

        public UpdateResult(String index, String type, String id, long version, String result) {
            this.index = index;
            this.type = type;
            this.id = id;
            this.version = version;
            this.result = result;
        }
    }

    /** JSON snapshot shape (one file per index). */
    static class Snapshot {
        public int version = 1;
        public String name;
        public long createdAt;
        public Map<String, Object> settings;
        public Map<String, Object> mappings;
        public List<EsDoc> docs = new ArrayList<>();
    }

    /** Auto document ids look like ES: opaque, url-safe, no dashes. */
    public static String newDocId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }
}
