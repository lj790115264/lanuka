package com.lanuka.devhelper.es;

import com.lanuka.devhelper.config.DevHelperProperties;
import com.lanuka.devhelper.es.query.QueryEngine;
import com.lanuka.devhelper.es.query.SearchService;
import com.lanuka.devhelper.es.store.EsDoc;
import com.lanuka.devhelper.es.store.EsIndex;
import com.lanuka.devhelper.es.store.EsStore;
import com.lanuka.devhelper.es.sync.EsSyncDatasource;
import com.lanuka.devhelper.es.sync.EsSyncService;
import com.lanuka.devhelper.es.sync.EsSyncStore;
import com.lanuka.devhelper.es.sync.EsSyncTask;
import com.lanuka.devhelper.es.sync.SyncRun;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Admin API for the ES module: index/doc browsing and editing, a DSL search
 * box, plus the sync datasources/tasks. Same response conventions as the MQ
 * controller: plain JSON bodies, {"error": ...} on failure.
 */
@RestController
@RequestMapping("/admin/api/es")
public class EsAdminController {

    private final DevHelperProperties properties;
    private final EsServerBootstrap bootstrap;
    private final EsStore store;
    private final SearchService searchService;
    private final EsSyncStore syncStore;
    private final EsSyncService syncService;

    public EsAdminController(DevHelperProperties properties, EsServerBootstrap bootstrap,
                             EsStore store, SearchService searchService,
                             EsSyncStore syncStore, EsSyncService syncService) {
        this.properties = properties;
        this.bootstrap = bootstrap;
        this.store = store;
        this.searchService = searchService;
        this.syncStore = syncStore;
        this.syncService = syncService;
    }

    // ------------------------------------------------------------ status

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        DevHelperProperties.Es cfg = properties.getEs();
        EsServerBootstrap.EsRuntime rt = bootstrap.current();
        result.put("enabled", cfg.isEnabled());
        result.put("started", rt != null);
        result.put("httpPort", cfg.getHttpPort());
        result.put("clusterName", cfg.getClusterName());
        result.put("indexCount", store.indices().size());
        result.put("docCount", store.totalDocs());
        result.put("syncRunning", syncService.isRunning());
        return result;
    }

    // ------------------------------------------------------------ indices

    @GetMapping("/indices")
    public Object indices() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (EsIndex index : store.indices()) {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("name", index.name);
            json.put("docCount", index.docs.size());
            json.put("createdAt", index.createdAt);
            json.put("types", new ArrayList<>(index.mappings.keySet()));
            list.add(json);
        }
        return list;
    }

    @GetMapping("/indices/{name}")
    public Object indexDetail(@PathVariable String name) {
        EsIndex index = store.findIndex(name);
        if (index == null) {
            return notFound("unknown index: " + name);
        }
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("name", index.name);
        json.put("docCount", index.docs.size());
        json.put("createdAt", index.createdAt);
        json.put("settings", index.settings);
        json.put("mappings", index.mappings);
        return json;
    }

    @PutMapping("/indices/{name}")
    public Object createIndex(@PathVariable String name, @RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            body = new LinkedHashMap<>();
        }
        try {
            store.createIndex(name,
                    castMap(body.get("settings")),
                    castMap(body.get("mappings")), false);
        } catch (EsException e) {
            return badRequest(e.getReason());
        }
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("created", name);
        return ack;
    }

    @DeleteMapping("/indices/{name}")
    public Object deleteIndex(@PathVariable String name) {
        if (!store.deleteIndex(name)) {
            return notFound("unknown index: " + name);
        }
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("deleted", name);
        return ack;
    }

    // ------------------------------------------------------------ documents

    @GetMapping("/indices/{name}/docs")
    public Object docs(@PathVariable String name,
                       @RequestParam(defaultValue = "0") int from,
                       @RequestParam(defaultValue = "20") int size) {
        EsIndex index = store.findIndex(name);
        if (index == null) {
            return notFound("unknown index: " + name);
        }
        int safeFrom = Math.max(0, from);
        int safeSize = Math.min(Math.max(1, size), 200);
        List<Map<String, Object>> docs = new ArrayList<>();
        int i = 0;
        for (EsDoc doc : index.docs.values()) {
            if (i >= safeFrom && docs.size() < safeSize) {
                Map<String, Object> json = new LinkedHashMap<>();
                json.put("_id", doc.id);
                json.put("_type", doc.type);
                json.put("_version", doc.version);
                json.put("_source", doc.source);
                docs.add(json);
            }
            i++;
            if (docs.size() >= safeSize) {
                break;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", index.docs.size());
        result.put("from", safeFrom);
        result.put("docs", docs);
        return result;
    }

    @PutMapping("/indices/{name}/docs/{id}")
    public Object putDoc(@PathVariable String name, @PathVariable String id,
                         @RequestParam(required = false) String type,
                         @RequestBody Map<String, Object> source) {
        if (!store.hasIndex(name)) {
            return notFound("unknown index: " + name);
        }
        EsStore.DocResult result = store.indexDoc(name, type == null ? "_doc" : type, id, source, false, null);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("_id", result.id);
        json.put("_version", result.version);
        json.put("created", result.created);
        return json;
    }

    @DeleteMapping("/indices/{name}/docs/{id}")
    public Object deleteDoc(@PathVariable String name, @PathVariable String id) {
        if (!store.hasIndex(name)) {
            return notFound("unknown index: " + name);
        }
        EsStore.DeleteResult result = store.deleteDoc(name, null, id);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("_id", id);
        json.put("found", result.found);
        return json;
    }

    /** Console DSL debug box: same engine as the wire protocol. */
    @PostMapping("/indices/{name}/search")
    public Object search(@PathVariable String name, @RequestBody(required = false) Map<String, Object> body) {
        EsIndex index = store.findIndex(name);
        if (index == null) {
            return notFound("unknown index: " + name);
        }
        try {
            SearchService.Outcome outcome = searchService.compute(
                    java.util.Collections.singletonList(index), null,
                    body == null ? new LinkedHashMap<>() : body, false);
            return searchService.render(outcome);
        } catch (EsException e) {
            return badRequest(e.getType() + ": " + e.getReason());
        }
    }

    // ------------------------------------------------------------ sync datasources

    @GetMapping("/sync/datasources")
    public Object datasources() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (EsSyncDatasource ds : syncStore.listDatasources()) {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("id", ds.id);
            json.put("type", ds.effectiveType());
            json.put("name", ds.name);
            json.put("jdbcUrl", ds.jdbcUrl);
            json.put("username", ds.username);
            json.put("createdAt", ds.createdAt);
            list.add(json); // password never echoed back
        }
        return list;
    }

    @PostMapping("/sync/datasources")
    public Object saveDatasource(@RequestBody Map<String, Object> body) {
        String name = str(body.get("name"));
        String jdbcUrl = str(body.get("jdbcUrl"));
        if (name == null || name.isEmpty() || jdbcUrl == null || jdbcUrl.isEmpty()) {
            return badRequest("name and jdbcUrl are required");
        }
        EsSyncDatasource ds = new EsSyncDatasource(
                UUID.randomUUID().toString(), strOrEmpty(body.get("type")), name, jdbcUrl,
                strOrEmpty(body.get("username")), strOrEmpty(body.get("password")));
        syncStore.putDatasource(ds);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("id", ds.id);
        return json;
    }

    @PutMapping("/sync/datasources/{id}")
    public Object updateDatasource(@PathVariable String id, @RequestBody Map<String, Object> body) {
        EsSyncDatasource ds = syncStore.getDatasource(id);
        if (ds == null) {
            return notFound("unknown datasource: " + id);
        }
        if (body.containsKey("type")) {
            ds.type = strOrEmpty(body.get("type"));
        }
        if (body.containsKey("name")) {
            ds.name = str(body.get("name"));
        }
        if (body.containsKey("jdbcUrl")) {
            ds.jdbcUrl = str(body.get("jdbcUrl"));
        }
        if (body.containsKey("username")) {
            ds.username = str(body.get("username"));
        }
        String password = str(body.get("password"));
        if (password != null && !password.isEmpty()) {
            ds.password = password;
        }
        syncStore.putDatasource(ds);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("updated", id);
        return json;
    }

    @DeleteMapping("/sync/datasources/{id}")
    public Object deleteDatasource(@PathVariable String id) {
        EsSyncDatasource removed = syncStore.removeDatasource(id);
        if (removed == null) {
            return notFound("unknown datasource: " + id);
        }
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("deleted", id);
        return json;
    }

    @PostMapping("/sync/datasources/{id}/test")
    public Object testDatasource(@PathVariable String id) {
        if (syncStore.getDatasource(id) == null) {
            return notFound("unknown datasource: " + id);
        }
        String message = syncService.testDatasource(id);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("ok", "ok".equals(message));
        json.put("message", message);
        return json;
    }

    /** Table structure for the console mapping builder (name + type per column). */
    @PostMapping("/sync/datasources/{id}/table-columns")
    public Object tableColumns(@PathVariable String id, @RequestBody Map<String, Object> body) {
        String tableName = str(body.get("tableName"));
        if (syncStore.getDatasource(id) == null) {
            return notFound("unknown datasource: " + id);
        }
        if (tableName == null || tableName.isEmpty()) {
            return badRequest("tableName is required");
        }
        try {
            return syncService.tableColumns(id, tableName);
        } catch (Exception e) {
            return badRequest(String.valueOf(e.getMessage()));
        }
    }

    // ------------------------------------------------------------ sync tasks

    @GetMapping("/sync/tasks")
    public Object tasks() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (EsSyncTask task : syncStore.listTasks()) {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("id", task.id);
            json.put("name", task.name);
            json.put("taskType", task.effectiveTaskType());
            json.put("tableName", task.tableName);
            json.put("whereClause", task.whereClause);
            json.put("datasourceId", task.datasourceId);
            EsSyncDatasource ds = syncStore.getDatasource(task.datasourceId);
            json.put("datasourceName", ds == null ? "(missing)" : ds.name);
            json.put("sql", task.sql);
            json.put("targetIndex", task.targetIndex);
            json.put("targetType", task.targetType);
            json.put("idColumn", task.idColumn);
            json.put("fieldMapping", task.fieldMapping);
            json.put("lowercaseFields", task.lowercaseFields);
            json.put("clearBeforeRun", task.clearBeforeRun);
            json.put("createdAt", task.createdAt);
            list.add(json);
        }
        return list;
    }

    @PostMapping("/sync/tasks")
    public Object saveTask(@RequestBody Map<String, Object> body) {
        String name = str(body.get("name"));
        String datasourceId = str(body.get("datasourceId"));
        String targetIndex = str(body.get("targetIndex"));
        if (name == null || datasourceId == null || targetIndex == null) {
            return badRequest("name, datasourceId, targetIndex are required");
        }
        if (syncStore.getDatasource(datasourceId) == null) {
            return badRequest("unknown datasource: " + datasourceId);
        }
        EsSyncTask task = new EsSyncTask();
        task.id = UUID.randomUUID().toString();
        applyTaskBody(task, body);
        if ("table".equals(task.effectiveTaskType())) {
            if (!EsSyncTask.isValidTableName(task.tableName)) {
                return badRequest("a valid tableName is required for table-sync tasks");
            }
            if (!EsSyncTask.isValidWhereClause(task.whereClause)) {
                return badRequest("invalid WHERE suffix (no ; or comments)");
            }
        } else if (task.sql == null || !task.sql.trim().toUpperCase().startsWith("SELECT")) {
            return badRequest("a SELECT statement is required for sql tasks");
        }
        syncStore.putTask(task);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("id", task.id);
        return json;
    }

    @PutMapping("/sync/tasks/{id}")
    public Object updateTask(@PathVariable String id, @RequestBody Map<String, Object> body) {
        EsSyncTask task = syncStore.getTask(id);
        if (task == null) {
            return notFound("unknown sync task: " + id);
        }
        applyTaskBody(task, body);
        syncStore.putTask(task);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("updated", id);
        return json;
    }

    @DeleteMapping("/sync/tasks/{id}")
    public Object deleteTask(@PathVariable String id) {
        EsSyncTask removed = syncStore.removeTask(id);
        if (removed == null) {
            return notFound("unknown sync task: " + id);
        }
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("deleted", id);
        return json;
    }

    @PostMapping("/sync/tasks/{id}/run")
    public Object runTask(@PathVariable String id) {
        try {
            SyncRun run = syncService.trigger(id);
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("runId", run.id);
            json.put("status", run.status);
            return json;
        } catch (EsException e) {
            return e.getStatus() == 404 ? notFound(e.getReason())
                    : ResponseEntity.status(HttpStatus.CONFLICT).body(errorBody(e.getReason()));
        }
    }

    @GetMapping("/sync/runs")
    public Object runs(@RequestParam(defaultValue = "20") int limit) {
        int safeLimit = Math.min(Math.max(1, limit), 50);
        return syncService.recentRuns().subList(0, Math.min(safeLimit, syncService.recentRuns().size()));
    }

    // ------------------------------------------------------------ helpers

    private void applyTaskBody(EsSyncTask task, Map<String, Object> body) {
        if (body.containsKey("name")) {
            task.name = str(body.get("name"));
        }
        if (body.containsKey("taskType")) {
            task.taskType = strOrEmpty(body.get("taskType"));
        }
        if (body.containsKey("tableName")) {
            task.tableName = strOrEmpty(body.get("tableName"));
        }
        if (body.containsKey("whereClause")) {
            task.whereClause = strOrEmpty(body.get("whereClause"));
        }
        if (body.containsKey("datasourceId")) {
            task.datasourceId = str(body.get("datasourceId"));
        }
        if (body.containsKey("sql")) {
            task.sql = str(body.get("sql"));
        }
        if (body.containsKey("targetIndex")) {
            task.targetIndex = str(body.get("targetIndex"));
        }
        if (body.containsKey("targetType") && str(body.get("targetType")) != null) {
            task.targetType = str(body.get("targetType"));
        }
        if (body.containsKey("idColumn")) {
            task.idColumn = strOrEmpty(body.get("idColumn"));
        }
        Map<String, Object> mapping = castMap(body.get("fieldMapping"));
        if (mapping != null) {
            task.fieldMapping = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : mapping.entrySet()) {
                task.fieldMapping.put(e.getKey(), strOrEmpty(e.getValue()));
            }
        }
        if (body.containsKey("lowercaseFields")) {
            task.lowercaseFields = Boolean.parseBoolean(String.valueOf(body.get("lowercaseFields")));
        }
        if (body.containsKey("clearBeforeRun")) {
            task.clearBeforeRun = Boolean.parseBoolean(String.valueOf(body.get("clearBeforeRun")));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String strOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private ResponseEntity<Object> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorBody(message));
    }

    private ResponseEntity<Object> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody(message));
    }

    private static Map<String, Object> errorBody(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message);
        return m;
    }
}
