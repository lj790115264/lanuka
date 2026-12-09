package com.lanuka.devhelper.es.query;

import com.lanuka.devhelper.es.EsException;
import com.lanuka.devhelper.es.store.EsDoc;
import com.lanuka.devhelper.es.store.EsIndex;
import com.lanuka.devhelper.es.store.EsStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes a search body against one or more indices and renders the standard
 * 5.6 response envelope (took/timed_out/_shards/hits[+aggregations]). Shared by
 * the REST protocol layer and the admin console search box.
 *
 * compute() produces the full sorted hit list; render() pages it into the
 * response. The scroll path in the protocol layer uses compute() + renderHit()
 * to snapshot every hit before paging.
 */
@org.springframework.stereotype.Component
public class SearchService {

    /** Reported shard header; the embedded server is a healthy single shard. */
    private static final Map<String, Object> SHARDS = shardsHeader(true);

    private final EsStore store;

    public SearchService(EsStore store) {
        this.store = store;
    }

    /** "a,b", "_all", "*": explicit names must exist (404), wildcards may match nothing. */
    public List<EsIndex> resolveIndices(String indexExpr) {
        List<EsIndex> out = new ArrayList<>();
        if (indexExpr == null || indexExpr.isEmpty() || indexExpr.equals("_all") || indexExpr.equals("*")) {
            return store.indices();
        }
        for (String name : indexExpr.split(",")) {
            String trimmed = name.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.equals("_all") || trimmed.contains("*") || trimmed.contains("?")) {
                java.util.regex.Pattern regex = wildcardRegex(trimmed);
                for (EsIndex index : store.indices()) {
                    if (regex.matcher(index.name).matches() && !out.contains(index)) {
                        out.add(index);
                    }
                }
            } else {
                EsIndex index = store.findIndex(trimmed);
                if (index == null) {
                    throw EsException.indexNotFound(trimmed);
                }
                if (!out.contains(index)) {
                    out.add(index);
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------ compute / render

    public static class Outcome {
        public List<QueryEngine.ScoredHit> hits = new ArrayList<>();
        public boolean sorted;
        public Map<String, Object> aggregations;
        public int from;
        public int size;
        public long took;
        public Map<String, Object> body;
    }

    /** Runs query + sort + aggs over the given indices (no pagination applied). */
    public Outcome compute(List<EsIndex> indices, String type, Map<String, Object> body, boolean typedKeysAggs) {
        long start = System.currentTimeMillis();
        Map<String, Object> source = body == null ? new LinkedHashMap<>() : body;
        Map<String, Object> query = QueryEngine.asMap(source.get("query"));

        List<QueryEngine.Candidate> candidates = new ArrayList<>();
        for (EsIndex index : indices) {
            for (EsDoc doc : index.docs.values()) {
                if (EsStore.matchesType(doc.type, type)) {
                    candidates.add(new QueryEngine.Candidate(index, doc));
                }
            }
        }
        Outcome outcome = new Outcome();
        outcome.body = source;
        outcome.hits = QueryEngine.execute(candidates, query);

        Object sortSpec = source.get("sort");
        outcome.sorted = sortSpec != null;
        if (outcome.sorted) {
            QueryEngine.applySort(outcome.hits, sortSpec);
        }

        Object aggsSpec = source.containsKey("aggregations") ? source.get("aggregations") : source.get("aggs");
        if (aggsSpec instanceof Map && !((Map<?, ?>) aggsSpec).isEmpty()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> aggsRoot = (Map<String, Object>) aggsSpec;
            outcome.aggregations = AggEngine.build(outcome.hits, aggsRoot, typedKeysAggs);
        }

        outcome.from = intOf(source.get("from"), 0);
        outcome.size = intOf(source.get("size"), 10);
        if (outcome.from < 0 || outcome.size < 0) {
            throw new EsException(400, "search_phase_execution_exception", "[from] and [size] must be >= 0");
        }
        outcome.took = System.currentTimeMillis() - start;
        return outcome;
    }

    /** Standard paged search response (aggs were already built with their final keys in compute). */
    public Map<String, Object> render(Outcome outcome) {
        List<Map<String, Object>> page = new ArrayList<>();
        int from = Math.min(outcome.from, outcome.hits.size());
        int end = Math.min(outcome.hits.size(), outcome.from + outcome.size);
        for (int i = from; i < end; i++) {
            page.add(renderHit(outcome.hits.get(i), outcome.body));
        }
        double maxScore = 0;
        for (QueryEngine.ScoredHit hit : outcome.hits) {
            maxScore = Math.max(maxScore, hit.score);
        }
        return envelope(outcome, page, (long) outcome.hits.size(),
                outcome.hits.isEmpty() || outcome.sorted ? null : maxScore, null);
    }

    /** Envelope shared by paged search and scroll pages. */
    public Map<String, Object> envelope(Outcome outcome, List<Map<String, Object>> hitsJson,
                                        long total, Double maxScore, String scrollId) {
        Map<String, Object> hits = new LinkedHashMap<>();
        hits.put("total", total);
        hits.put("max_score", maxScore);
        hits.put("hits", hitsJson);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("took", outcome.took);
        response.put("timed_out", false);
        response.put("_shards", SHARDS);
        response.put("hits", hits);
        if (outcome.aggregations != null) {
            response.put("aggregations", outcome.aggregations);
        }
        if (scrollId != null) {
            response.put("_scroll_id", scrollId);
        }
        return response;
    }

    /** One rendered hit (source filtering applied per the request body). */
    public Map<String, Object> renderHit(QueryEngine.ScoredHit hit, Map<String, Object> body) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("_index", hit.index.name);
        json.put("_type", hit.doc.type);
        json.put("_id", hit.doc.id);
        json.put("_score", hit.score);
        Object filtered = filterSource(hit.doc.source, body);
        if (filtered != null) {
            json.put("_source", filtered);
        }
        if (hit.sortValues != null) {
            json.put("sort", hit.sortValues);
        }
        return json;
    }

    public long count(List<EsIndex> indices, String type, Map<String, Object> body) {
        Map<String, Object> query = body == null ? null : QueryEngine.asMap(body.get("query"));
        long total = 0;
        for (EsIndex index : indices) {
            for (EsDoc doc : index.docs.values()) {
                if (!EsStore.matchesType(doc.type, type)) {
                    continue;
                }
                if (query == null || query.isEmpty()
                        || QueryEngine.score(new QueryEngine.Candidate(index, doc), query) > 0) {
                    total++;
                }
            }
        }
        return total;
    }

    // ------------------------------------------------------------ _source filtering

    /**
     * _source filtering: false omits, a string/array selects top-level fields,
     * {includes/excludes} matches top-level keys (a dotted pattern keeps the
     * whole subtree). Debug-tool granularity, not full tree pruning.
     */
    private Object filterSource(Map<String, Object> docSource, Map<String, Object> sourceSpec) {
        if (docSource == null) {
            return null;
        }
        if (sourceSpec == null || !sourceSpec.containsKey("_source")) {
            return docSource;
        }
        Object spec = sourceSpec.get("_source");
        if (Boolean.FALSE.equals(spec)) {
            return null;
        }
        if (Boolean.TRUE.equals(spec)) {
            // "_source": true means "return everything" - it is not a field filter
            return docSource;
        }
        List<String> includes = new ArrayList<>();
        List<String> excludes = new ArrayList<>();
        if (spec instanceof Map) {
            Map<String, Object> map = QueryEngine.asMap(spec);
            includes.addAll(stringList(map.get("includes")));
            includes.addAll(stringList(map.get("include")));
            excludes.addAll(stringList(map.get("excludes")));
            excludes.addAll(stringList(map.get("exclude")));
        } else {
            includes.addAll(stringList(spec));
        }
        if (includes.isEmpty() && excludes.isEmpty()) {
            return docSource;
        }
        Map<String, Object> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : docSource.entrySet()) {
            String key = entry.getKey();
            if (!includes.isEmpty() && !matchesAnyPattern(key, includes)) {
                continue;
            }
            if (matchesAnyPattern(key, excludes)) {
                continue;
            }
            filtered.put(key, entry.getValue());
        }
        return filtered;
    }

    private static boolean matchesAnyPattern(String key, List<String> patterns) {
        for (String pattern : patterns) {
            if (pattern.equals("*") || pattern.equals(key) || key.startsWith(pattern + ".")
                    || (pattern.contains("*") && key.matches(pattern.replace("*", ".*")))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> stringList(Object value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        for (Object item : QueryEngine.asList(value)) {
            out.add(FieldAccessor.stringify(item));
        }
        return out;
    }

    // ------------------------------------------------------------ small helpers

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof String) {
            try {
                return Integer.parseInt(((String) value).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static Map<String, Object> shardsHeader(boolean withSkipped) {
        Map<String, Object> shards = new LinkedHashMap<>();
        shards.put("total", 1);
        shards.put("successful", 1);
        if (withSkipped) {
            shards.put("skipped", 0);
        }
        shards.put("failed", 0);
        return shards;
    }

    private static java.util.regex.Pattern wildcardRegex(String pattern) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char ch = pattern.charAt(i);
            if (ch == '*') {
                regex.append(".*");
            } else if (ch == '?') {
                regex.append('.');
            } else {
                regex.append(java.util.regex.Pattern.quote(String.valueOf(ch)));
            }
        }
        return java.util.regex.Pattern.compile(regex.toString(), java.util.regex.Pattern.CASE_INSENSITIVE);
    }
}
