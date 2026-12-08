package com.lanuka.devhelper.es.http;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * In-memory scroll contexts: each holds a snapshot of the full hit list from
 * the initial search plus a paging offset. Contexts expire after their TTL
 * (purged lazily on every access) and the registry is bounded (drop-oldest).
 */
public class ScrollRegistry {

    public static class Page {
        public final List<Map<String, Object>> hits;
        public final long total;
        public final Double maxScore;

        Page(List<Map<String, Object>> hits, long total, Double maxScore) {
            this.hits = hits;
            this.total = total;
            this.maxScore = maxScore;
        }
    }

    private static class Ctx {
        final List<Map<String, Object>> hits;
        final long total;
        final Double maxScore;
        final int pageSize;
        int offset;
        long expiresAt;

        Ctx(List<Map<String, Object>> hits, long total, Double maxScore, int pageSize, long expiresAt) {
            this.hits = hits;
            this.total = total;
            this.maxScore = maxScore;
            this.pageSize = pageSize;
            this.expiresAt = expiresAt;
        }
    }

    private final int maxContexts;
    private final LinkedHashMap<String, Ctx> contexts = new LinkedHashMap<>();

    public ScrollRegistry(int maxContexts) {
        this.maxContexts = Math.max(1, maxContexts);
    }

    /** Registers a full snapshot and returns the scroll id. */
    public synchronized String register(List<Map<String, Object>> hits, long total, Double maxScore,
                                        int pageSize, long ttlMillis) {
        purgeExpired();
        String id = java.util.UUID.randomUUID().toString();
        contexts.put(id, new Ctx(new ArrayList<>(hits), total, maxScore, Math.max(1, pageSize),
                System.currentTimeMillis() + ttlMillis));
        while (contexts.size() > maxContexts) {
            String oldest = contexts.keySet().iterator().next();
            contexts.remove(oldest);
        }
        return id;
    }

    /** Returns the next page and refreshes the TTL; null when the id is unknown/expired. */
    public synchronized Page next(String id, long ttlMillis) {
        purgeExpired();
        Ctx ctx = contexts.get(id);
        if (ctx == null) {
            return null;
        }
        ctx.expiresAt = System.currentTimeMillis() + ttlMillis;
        int from = ctx.offset;
        int to = Math.min(ctx.hits.size(), from + ctx.pageSize);
        ctx.offset = to;
        return new Page(new ArrayList<>(ctx.hits.subList(from, to)), ctx.total, ctx.maxScore);
    }

    public synchronized boolean clear(String id) {
        return contexts.remove(id) != null;
    }

    public synchronized int clearAll() {
        int count = contexts.size();
        contexts.clear();
        return count;
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        Iterator<Ctx> it = contexts.values().iterator();
        while (it.hasNext()) {
            if (it.next().expiresAt <= now) {
                it.remove();
            }
        }
    }

    /** Parses "1m" / "30s" / "500ms" / bare-ms; falls back to the default. */
    public static long parseTtl(String value, long fallbackMillis) {
        if (value == null || value.isEmpty()) {
            return fallbackMillis;
        }
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        try {
            if (v.endsWith("ms")) {
                return Long.parseLong(v.substring(0, v.length() - 2));
            }
            if (v.endsWith("s")) {
                return Long.parseLong(v.substring(0, v.length() - 1)) * 1000L;
            }
            if (v.endsWith("m")) {
                return Long.parseLong(v.substring(0, v.length() - 1)) * 60_000L;
            }
            if (v.endsWith("h")) {
                return Long.parseLong(v.substring(0, v.length() - 1)) * 3_600_000L;
            }
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return fallbackMillis;
        }
    }
}
