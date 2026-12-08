package com.lanuka.devhelper.es.sync;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One manual full-sync job: run a SELECT against a datasource and write every
 * row into a local index (id from a key column, optional field renames).
 */
public class EsSyncTask {

    public String id;
    public String name;
    public String datasourceId;
    /**
     * table | sql. "table" syncs one table (tableName + whereClause) with the
     * mapping derived from the table structure; "sql" is the free-form SELECT
     * kept for tasks saved before task types existed.
     */
    public String taskType = "";
    /** table-sync source table; may carry a schema prefix (schema.table). */
    public String tableName = "";
    /** table-sync: everything after WHERE; empty means the whole table. */
    public String whereClause = "";
    /** Free-form SELECT; only used when taskType is sql. */
    public String sql;
    public String targetIndex;
    /** 5.6 mapping type for synced docs. */
    public String targetType = "_doc";
    /**
     * Column whose value becomes _id. Empty -> look for an id/ID column and fall
     * back to generated row-N ids.
     */
    public String idColumn = "";
    /** source column -> target field renames; absent columns keep their names. */
    public Map<String, String> fieldMapping = new LinkedHashMap<>();
    /**
     * Auto-map unmapped columns to lowercase fields. Default off: Oracle tenants
     * label columns uppercase and fields should keep that casing. Explicit
     * fieldMapping entries always win.
     */
    public boolean lowercaseFields = false;
    /** Delete the target index docs before each run (keeps mappings). */
    public boolean clearBeforeRun = false;
    public long createdAt = System.currentTimeMillis();

    public EsSyncTask() {
    }

    /** Old records have no taskType; they are free-form SQL tasks. */
    public String effectiveTaskType() {
        return taskType == null || taskType.isEmpty() ? "sql" : taskType;
    }

    /** SQL actually executed: explicit sql, or built from table + where suffix. */
    public String effectiveSql() {
        if ("table".equals(effectiveTaskType())) {
            StringBuilder sb = new StringBuilder("SELECT * FROM ").append(tableName.trim());
            if (whereClause != null && !whereClause.trim().isEmpty()) {
                sb.append(" WHERE ").append(whereClause.trim());
            }
            return sb.toString();
        }
        return sql;
    }

    /** table names may carry a schema prefix; reject anything usable for injection. */
    public static boolean isValidTableName(String name) {
        return name != null && name.matches("[A-Za-z][A-Za-z0-9_.$#]*(\\.[A-Za-z][A-Za-z0-9_$#]*)?");
    }

    /** WHERE suffixes must stay single-statement: no semicolons or comment markers. */
    public static boolean isValidWhereClause(String clause) {
        if (clause == null) {
            return true;
        }
        String c = clause.toLowerCase();
        return !c.contains(";") && !c.contains("--") && !c.contains("/*");
    }
}
