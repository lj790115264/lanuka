package com.lanuka.devhelper.es.http;

import com.lanuka.devhelper.es.EsException;
import com.lanuka.devhelper.es.EsJson;
import com.lanuka.devhelper.es.query.QueryEngine;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Parses NDJSON bulk bodies: alternating action/meta lines and (except delete)
 * source lines. Structural problems abort the whole request with 400, exactly
 * like real ES; per-item conflicts surface later as item failures.
 */
public final class BulkParser {

    private BulkParser() {
    }

    public enum Op { INDEX, CREATE, UPDATE, DELETE }

    public static class BulkAction {
        public final Op op;
        public final String opName;
        public final String index;
        public final String type;
        public final String id;
        public final Map<String, Object> source;
        public final Map<String, Object> doc;
        public final Map<String, Object> upsert;
        public final boolean docAsUpsert;
        public final Long externalVersion;

        BulkAction(Op op, String opName, String index, String type, String id,
                   Map<String, Object> source, Map<String, Object> doc, Map<String, Object> upsert,
                   boolean docAsUpsert, Long externalVersion) {
            this.op = op;
            this.opName = opName;
            this.index = index;
            this.type = type;
            this.id = id;
            this.source = source;
            this.doc = doc;
            this.upsert = upsert;
            this.docAsUpsert = docAsUpsert;
            this.externalVersion = externalVersion;
        }
    }

    public static List<BulkAction> parse(byte[] content, String defaultIndex, String defaultType) {
        List<BulkAction> actions = new ArrayList<>();
        String text = new String(content, StandardCharsets.UTF_8);
        String[] lines = text.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String actionLine = stripCr(lines[i]).trim();
            if (actionLine.isEmpty()) {
                continue;
            }
            Map<String, Object> action;
            try {
                action = EsJson.MAPPER.readValue(actionLine, Map.class);
            } catch (Exception e) {
                throw new EsException(400, "parsing_exception",
                        "malformed action/metadata line [" + (i + 1) + "], expected {index,create,update,delete}");
            }
            if (action == null || action.isEmpty()) {
                throw new EsException(400, "parsing_exception",
                        "malformed action/metadata line [" + (i + 1) + "]");
            }
            Map.Entry<String, Object> entry = action.entrySet().iterator().next();
            String opName = entry.getKey();
            Map<String, Object> meta = QueryEngine.asMap(entry.getValue());
            if (meta == null) {
                meta = new java.util.LinkedHashMap<>();
            }

            String index = str(meta.get("_index"), defaultIndex);
            String type = str(meta.get("_type"), defaultType == null ? "_doc" : defaultType);
            String id = str(meta.get("_id"), null);
            Long externalVersion = null;
            if (meta.get("version") instanceof Number) {
                externalVersion = ((Number) meta.get("version")).longValue();
                String versionType = str(meta.get("version_type"), "internal");
                if (!versionType.startsWith("external")) {
                    externalVersion = null;
                }
            }

            Op op;
            switch (opName) {
                case "index":
                    op = Op.INDEX;
                    break;
                case "create":
                    op = Op.CREATE;
                    if (id == null) {
                        throw new EsException(400, "illegal_argument_exception",
                                "create operations require an id (line " + (i + 1) + ")");
                    }
                    break;
                case "delete":
                    op = Op.DELETE;
                    if (id == null || index == null) {
                        throw new EsException(400, "illegal_argument_exception",
                                "delete operations require an index and an id (line " + (i + 1) + ")");
                    }
                    actions.add(new BulkAction(op, opName, index, type, id, null, null, null, false, externalVersion));
                    continue;
                case "update":
                    op = Op.UPDATE;
                    if (id == null || index == null) {
                        throw new EsException(400, "illegal_argument_exception",
                                "update operations require an index and an id (line " + (i + 1) + ")");
                    }
                    break;
                default:
                    throw new EsException(400, "parsing_exception",
                            "unknown bulk operation [" + opName + "] (line " + (i + 1) + ")");
            }

            String sourceLine = null;
            for (int j = i + 1; j < lines.length; j++) {
                String candidate = stripCr(lines[j]).trim();
                if (!candidate.isEmpty()) {
                    sourceLine = candidate;
                    i = j;
                    break;
                }
            }
            if (sourceLine == null) {
                throw new EsException(400, "parsing_exception",
                        "[" + opName + "] operation missing its source line (line " + (i + 1) + ")");
            }
            Map<String, Object> source;
            try {
                source = EsJson.MAPPER.readValue(sourceLine, Map.class);
            } catch (Exception e) {
                throw new EsException(400, "parsing_exception",
                        "malformed source line for [" + opName + "] operation (line " + (i + 1) + ")");
            }
            if (source == null) {
                source = new java.util.LinkedHashMap<>();
            }

            if (op == Op.UPDATE) {
                if (source.containsKey("script")) {
                    throw new EsException(400, "illegal_argument_exception",
                            "scripted updates are not supported by devhelper-es (use doc / upsert)");
                }
                Map<String, Object> doc = QueryEngine.asMap(source.get("doc"));
                Map<String, Object> upsert = QueryEngine.asMap(source.get("upsert"));
                boolean docAsUpsert = Boolean.TRUE.equals(source.get("doc_as_upsert"));
                if (doc == null && upsert == null && !docAsUpsert) {
                    throw new EsException(400, "parsing_exception",
                            "update source must contain doc / upsert / doc_as_upsert");
                }
                actions.add(new BulkAction(op, opName, index, type, id, null, doc, upsert, docAsUpsert, externalVersion));
            } else {
                actions.add(new BulkAction(op, opName, index, type, id, source, null, null, false, externalVersion));
            }
        }
        return actions;
    }

    private static String str(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static String stripCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }
}
