package com.lanuka.devhelper.es.sync;

import com.lanuka.devhelper.es.EsException;
import com.lanuka.devhelper.es.store.EsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manual full-sync executor: runs the task's SELECT over JDBC in batches of 500
 * rows and writes each row straight into the store (no HTTP hop). One task at a
 * time (queued single-thread executor); the last 50 runs are kept for the UI.
 */
@Component
public class EsSyncService {

    private static final Logger log = LoggerFactory.getLogger(EsSyncService.class);

    private static final int BATCH_SIZE = 500;
    private static final int MAX_RUNS = 50;

    private final EsSyncStore syncStore;
    private final EsStore store;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "es-sync-worker");
        t.setDaemon(true);
        return t;
    });
    private final ArrayDeque<SyncRun> runs = new ArrayDeque<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    public EsSyncService(EsSyncStore syncStore, EsStore store) {
        this.syncStore = syncStore;
        this.store = store;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    // ------------------------------------------------------------ runs

    public synchronized List<SyncRun> recentRuns() {
        List<SyncRun> list = new ArrayList<>(runs);
        java.util.Collections.reverse(list);
        return list;
    }

    /** True when any task is currently executing. */
    public boolean isRunning() {
        return running.get();
    }

    // ------------------------------------------------------------ execution

    /** Queues a run; throws when another one is still in flight. */
    public SyncRun trigger(String taskId) {
        EsSyncTask task = syncStore.getTask(taskId);
        if (task == null) {
            throw new EsException(404, "illegal_argument_exception", "unknown sync task: " + taskId);
        }
        if (running.get()) {
            throw new EsException(409, "illegal_argument_exception",
                    "another sync run is still executing (one at a time)");
        }
        SyncRun run = new SyncRun();
        run.id = UUID.randomUUID().toString();
        run.taskId = task.id;
        run.taskName = task.name;
        run.startTime = System.currentTimeMillis();
        run.status = "running";
        recordRun(run);
        executor.submit(() -> execute(task, run));
        return run;
    }

    private void execute(EsSyncTask task, SyncRun run) {
        if (!running.compareAndSet(false, true)) {
            run.status = "failed";
            run.error = "another sync run is still executing";
            run.endTime = System.currentTimeMillis();
            return;
        }
        try {
            doSync(task, run);
            run.status = "success";
        } catch (Exception e) {
            log.error("[ES] sync task {} failed: {}", task.name, e.getMessage(), e);
            run.status = "failed";
            run.error = String.valueOf(e.getMessage());
        } finally {
            run.endTime = System.currentTimeMillis();
            running.set(false);
        }
    }

    private void doSync(EsSyncTask task, SyncRun run) throws Exception {
        EsSyncDatasource ds = syncStore.getDatasource(task.datasourceId);
        if (ds == null) {
            throw new IllegalStateException("datasource not found: " + task.datasourceId);
        }
        String sql = task.effectiveSql() == null ? "" : task.effectiveSql().trim();
        if (!sql.toUpperCase().startsWith("SELECT")) {
            throw new IllegalStateException("only SELECT statements are allowed");
        }
        if ("table".equals(task.effectiveTaskType())) {
            if (!EsSyncTask.isValidTableName(task.tableName)) {
                throw new IllegalStateException("invalid table name: " + task.tableName);
            }
            if (!EsSyncTask.isValidWhereClause(task.whereClause)) {
                throw new IllegalStateException("invalid WHERE suffix (no ; or comments)");
            }
        }

        if (task.clearBeforeRun) {
            long removed = store.clearDocs(task.targetIndex);
            log.info("[ES] sync {} cleared {} existing doc(s) from {}", task.name, removed, task.targetIndex);
        }

        Set<String> touched = new HashSet<>();
        try (Connection connection = DriverManager.getConnection(ds.jdbcUrl, ds.username, ds.password);
             Statement statement = connection.createStatement()) {
            statement.setFetchSize(BATCH_SIZE);
            try (ResultSet rs = statement.executeQuery(sql)) {
                ResultSetMetaData meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();
                List<String> columns = new ArrayList<>(columnCount);
                for (int i = 1; i <= columnCount; i++) {
                    columns.add(meta.getColumnLabel(i));
                }

                Map<String, Object> row = new LinkedHashMap<>();
                long rowIndex = 0;
                long synced = 0;
                while (rs.next()) {
                    rowIndex++;
                    for (int i = 1; i <= columnCount; i++) {
                        String column = columns.get(i - 1);
                        String field;
                        Map<String, String> mapping = task.fieldMapping;
                        if (mapping != null && mapping.containsKey(column)) {
                            field = mapping.get(column);
                        } else if (task.lowercaseFields) {
                            // Oracle tenants label columns uppercase; store lowercase fields
                            field = column.toLowerCase(java.util.Locale.ROOT);
                        } else {
                            field = column;
                        }
                        row.put(field, convert(rs.getObject(i)));
                    }
                    String id = docId(task, row, rowIndex);
                    store.applyIndex(task.targetIndex, task.targetType == null ? "_doc" : task.targetType,
                            id, new LinkedHashMap<>(row), false, null);
                    touched.add(task.targetIndex);
                    synced++;
                    row.clear();
                    if (synced % BATCH_SIZE == 0) {
                        store.persistIndices(touched);
                        touched.clear();
                        log.info("[ES] sync {} progress: {} rows", task.name, synced);
                    }
                }
                store.persistIndices(touched);
                run.synced = synced;
                log.info("[ES] sync {} finished: {} rows -> index {}", task.name, synced, task.targetIndex);
            }
        }
    }

    /**
     * _id from the key column (resolved through field renames); when unset, use
     * the id/ID column; only then fall back to a stable row-number id.
     */
    private static String docId(EsSyncTask task, Map<String, Object> row, long rowIndex) {
        String idField = null;
        if (task.idColumn != null && !task.idColumn.isEmpty()) {
            idField = task.fieldMapping != null
                    ? task.fieldMapping.getOrDefault(task.idColumn, task.idColumn)
                    : task.idColumn;
            Object value = row.get(idField);
            if (value == null) {
                // explicit column may carry different case than the stored field
                for (String key : row.keySet()) {
                    if (key.equalsIgnoreCase(idField)) {
                        idField = key;
                        value = row.get(key);
                        break;
                    }
                }
            }
            if (value == null) {
                throw new IllegalStateException("id column [" + task.idColumn + "] is null in row " + rowIndex);
            }
            return String.valueOf(value);
        }
        for (String key : row.keySet()) {
            if (key.equalsIgnoreCase("id")) {
                Object value = row.get(key);
                if (value != null) {
                    return String.valueOf(value);
                }
            }
        }
        return "row-" + rowIndex;
    }

    /** Reads one table's column list (name + type) for the console mapping builder. */
    public List<Map<String, Object>> tableColumns(String datasourceId, String tableName) throws Exception {
        EsSyncDatasource ds = syncStore.getDatasource(datasourceId);
        if (ds == null) {
            throw new IllegalStateException("datasource not found: " + datasourceId);
        }
        if (!EsSyncTask.isValidTableName(tableName)) {
            throw new IllegalStateException("invalid table name: " + tableName);
        }
        // SELECT ... WHERE 1=0 is valid in both MySQL and Oracle tenants: metadata only, no rows
        List<Map<String, Object>> columns = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(ds.jdbcUrl, ds.username, ds.password);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT * FROM " + tableName + " WHERE 1=0")) {
            ResultSetMetaData meta = rs.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                Map<String, Object> col = new LinkedHashMap<>();
                col.put("name", meta.getColumnLabel(i));
                col.put("type", meta.getColumnTypeName(i));
                columns.add(col);
            }
        }
        return columns;
    }

    /** Test connectivity with SELECT 1 FROM DUAL (valid in both MySQL and Oracle tenants); never throws. */
    public String testDatasource(String datasourceId) {
        EsSyncDatasource ds = syncStore.getDatasource(datasourceId);
        if (ds == null) {
            return "datasource not found: " + datasourceId;
        }
        try (Connection connection = DriverManager.getConnection(ds.jdbcUrl, ds.username, ds.password);
             PreparedStatement ps = connection.prepareStatement("SELECT 1 FROM DUAL");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? "ok" : "no result";
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
    }

    // ------------------------------------------------------------ value conversion

    /** JDBC value -> JSON-friendly value (dates as formatted strings, blobs base64). */
    static Object convert(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.sql.Date) {
            return new SimpleDateFormat("yyyy-MM-dd").format(value);
        }
        if (value instanceof java.sql.Time) {
            return new SimpleDateFormat("HH:mm:ss").format(value);
        }
        if (value instanceof Timestamp) {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(value);
        }
        if (value instanceof Clob) {
            try {
                Clob clob = (Clob) value;
                return clob.getSubString(1, (int) clob.length());
            } catch (Exception e) {
                return null;
            }
        }
        if (value instanceof Blob) {
            try {
                Blob blob = (Blob) value;
                return Base64.getEncoder().encodeToString(blob.getBytes(1, (int) blob.length()));
            } catch (Exception e) {
                return null;
            }
        }
        if (value instanceof byte[]) {
            return Base64.getEncoder().encodeToString((byte[]) value);
        }
        if (value instanceof java.time.LocalDateTime) {
            return ((java.time.LocalDateTime) value)
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        if (value instanceof java.time.LocalDate) {
            return ((java.time.LocalDate) value)
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        }
        if (value instanceof java.time.LocalTime) {
            return ((java.time.LocalTime) value)
                    .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
        }
        return value;
    }

    private synchronized void recordRun(SyncRun run) {
        runs.addFirst(run);
        while (runs.size() > MAX_RUNS) {
            runs.removeLast();
        }
    }
}
