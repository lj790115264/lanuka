package com.lanuka.devhelper.es.query;

import com.lanuka.devhelper.es.EsException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Top-level aggregations only (no nesting): terms / sum / avg / min / max /
 * value_count / stats / cardinality, with the exact JSON shapes the 5.6 client
 * parsers expect.
 */
public final class AggEngine {

    private AggEngine() {
    }

    /**
     * Map of agg name -> result object, computed over the full matched hit set.
     * With typedKeys=true (the HLRC sends ?typed_keys=true) each key is prefixed
     * like real ES: "sterms#myagg" / "lterms#myagg" / "sum#total" — the 5.6
     * client parsers dispatch on that prefix and reject plain names.
     */
    public static Map<String, Object> build(List<QueryEngine.ScoredHit> hits, Map<String, Object> aggsRoot,
                                            boolean typedKeys) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : aggsRoot.entrySet()) {
            Map<String, Object> def = QueryEngine.asMap(entry.getValue());
            if (def == null) {
                throw new EsException(400, "parsing_exception",
                        "invalid aggregation definition for [" + entry.getKey() + "]");
            }
            String type = null;
            Map.Entry<String, Object> typeEntry = null;
            for (Map.Entry<String, Object> e : def.entrySet()) {
                if (isAggType(e.getKey())) {
                    type = e.getKey();
                    typeEntry = e;
                    break;
                }
            }
            if (type == null) {
                throw new EsException(400, "parsing_exception",
                        "unsupported aggregation type in [" + entry.getKey()
                                + "] (devhelper-es supports terms/composite/sum/avg/min/max/value_count/stats/cardinality)");
            }
            Map<String, Object> spec = QueryEngine.asMap(typeEntry.getValue());
            String field = spec == null ? null : spec.get("field") == null ? null : FieldAccessor.stringify(spec.get("field"));
            Object missing = spec == null ? null : spec.get("missing");
            String name = typedKeys ? type + "#" + entry.getKey() : entry.getKey();
            switch (type) {
                case "terms": {
                    Map<String, Object> subAggs = subAggsOf(def);
                    out.put(termsName(typedKeys, entry.getKey(), hits, field), terms(hits, field, spec, missing, subAggs));
                    break;
                }
                case "composite": {
                    Map<String, Object> subAggs = subAggsOf(def);
                    out.put(name, composite(hits, spec, subAggs));
                    break;
                }
                case "sum":
                    out.put(name, singleValue("sum", sum(hits, field, missing)));
                    break;
                case "avg":
                    out.put(name, singleValue("avg", avg(hits, field, missing)));
                    break;
                case "min":
                    out.put(name, singleValue("min", minMax(hits, field, missing, true)));
                    break;
                case "max":
                    out.put(name, singleValue("max", minMax(hits, field, missing, false)));
                    break;
                case "value_count":
                    out.put(name, singleValue("value_count", valueCount(hits, field)));
                    break;
                case "stats":
                    out.put(name, stats(hits, field, missing));
                    break;
                case "cardinality":
                    out.put(name, singleValue("cardinality", cardinality(hits, field)));
                    break;
                default:
                    throw new EsException(400, "parsing_exception",
                            "unsupported aggregation type [" + type + "]");
            }
        }
        return out;
    }

    /** terms keys decide the typed prefix: lterms (integers) / dterms (decimals) / sterms (strings). */
    private static String termsName(boolean typedKeys, String name, List<QueryEngine.ScoredHit> hits,
                                    String field) {
        if (!typedKeys) {
            return name;
        }
        boolean sawNumber = false;
        boolean sawFraction = false;
        for (QueryEngine.ScoredHit hit : hits) {
            for (Object value : FieldAccessor.resolve(hit.doc.source, field)) {
                if (value instanceof Number) {
                    sawNumber = true;
                    if (Math.floor(((Number) value).doubleValue()) != ((Number) value).doubleValue()) {
                        sawFraction = true;
                    }
                }
            }
        }
        if (!sawNumber) {
            return "sterms#" + name;
        }
        return sawFraction ? "dterms#" + name : "lterms#" + name;
    }

    private static Map<String, Object> subAggsOf(Map<String, Object> def) {
        Map<String, Object> subAggs = QueryEngine.asMap(def.get("aggregations"));
        return subAggs != null ? subAggs : QueryEngine.asMap(def.get("aggs"));
    }

    private static boolean isAggType(String key) {
        switch (key) {
            case "terms":
            case "composite":
            case "sum":
            case "avg":
            case "min":
            case "max":
            case "value_count":
            case "stats":
            case "cardinality":
                return true;
            default:
                return false;
        }
    }

    // ------------------------------------------------------------ bucket agg

    /**
     * terms over the hits, grouping the documents per bucket so nested
     * sub-aggregations (def "aggregations"/"aggs") can recurse into each bucket.
     * Sub-agg keys are never typed-key prefixed, matching real ES.
     */
    private static Map<String, Object> terms(List<QueryEngine.ScoredHit> hits, String field,
                                             Map<String, Object> spec, Object missing,
                                             Map<String, Object> subAggs) {
        int size = 10;
        if (spec != null && spec.get("size") instanceof Number) {
            size = ((Number) spec.get("size")).intValue();
        }
        long valuesSeen = 0;
        LinkedHashMap<String, List<QueryEngine.ScoredHit>> groups = new LinkedHashMap<>();
        LinkedHashMap<String, Object> keyObjects = new LinkedHashMap<>();
        for (QueryEngine.ScoredHit hit : hits) {
            for (Object value : values(hit, field, missing)) {
                valuesSeen++;
                String canonical;
                Object display;
                if (value instanceof Number) {
                    BigDecimal bd = new BigDecimal(value.toString()).stripTrailingZeros();
                    canonical = bd.toPlainString();
                    display = bd.scale() <= 0 ? (Object) bd.longValueExact() : (Object) bd.doubleValue();
                } else {
                    canonical = FieldAccessor.stringify(value);
                    display = canonical;
                }
                groups.computeIfAbsent(canonical, k -> new ArrayList<>()).add(hit);
                keyObjects.putIfAbsent(canonical, display);
            }
        }
        List<Map.Entry<String, List<QueryEngine.ScoredHit>>> ordered = new ArrayList<>(groups.entrySet());
        ordered.sort((a, b) -> {
            int byCount = Long.compare(b.getValue().size(), a.getValue().size());
            if (byCount != 0) {
                return byCount;
            }
            return compareKeys(a.getKey(), b.getKey());
        });
        List<Map<String, Object>> buckets = new ArrayList<>();
        long inBuckets = 0;
        for (Map.Entry<String, List<QueryEngine.ScoredHit>> group : ordered) {
            if (buckets.size() >= size) {
                break;
            }
            List<QueryEngine.ScoredHit> members = group.getValue();
            inBuckets += members.size();
            Map<String, Object> bucket = new LinkedHashMap<>();
            bucket.put("key", keyObjects.get(group.getKey()));
            bucket.put("doc_count", (long) members.size());
            if (subAggs != null && !subAggs.isEmpty()) {
                bucket.putAll(build(members, subAggs, false));
            }
            buckets.add(bucket);
        }
        long other = valuesSeen - inBuckets;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("doc_count_error_upper_bound", 0);
        result.put("sum_other_doc_count", other);
        result.put("buckets", buckets);
        return result;
    }

    private static int compareKeys(String a, String b) {
        try {
            return new BigDecimal(a).compareTo(new BigDecimal(b));
        } catch (NumberFormatException e) {
            return a.compareTo(b);
        }
    }

    // ------------------------------------------------------------ composite agg

    /** One composite source: terms over a field, or a fixed-interval date histogram. */
    private static final class CompositeSource {
        final String keyName;
        final String field;
        final boolean dateHistogram;
        long interval = 86_400_000L;

        CompositeSource(String keyName, String field, boolean dateHistogram) {
            this.keyName = keyName;
            this.field = field;
            this.dateHistogram = dateHistogram;
        }

        /** Bucket key value for one document; null when missing (and missing_bucket=false). */
        Object valueOf(Map<String, Object> source, boolean missingBucket) {
            List<Object> values = FieldAccessor.resolve(source, field);
            if (values.isEmpty()) {
                return missingBucket ? null : null;
            }
            if (!dateHistogram) {
                return values.get(0);
            }
            Long millis = DateTimes.parseToMillis(values.get(0));
            return millis == null ? null : Math.floorDiv(millis, interval) * interval;
        }
    }

    /**
     * Multi-source composite buckets with after-key pagination, mirroring the
     * real response shape: {"after_key": {...}, "buckets": [{key: {...},
     * doc_count, <sub-aggs>}]}. Sources support terms and date_histogram
     * (fixed interval in ms; bucket keys are epoch millis, as in real ES).
     */
    private static Map<String, Object> composite(List<QueryEngine.ScoredHit> hits,
                                                 Map<String, Object> spec, Map<String, Object> subAggs) {
        int size = 10;
        if (spec != null && spec.get("size") instanceof Number) {
            size = ((Number) spec.get("size")).intValue();
        }
        List<CompositeSource> sources = new ArrayList<>();
        for (Object srcObj : QueryEngine.asList(spec == null ? null : spec.get("sources"))) {
            Map<String, Object> src = QueryEngine.asMap(srcObj);
            if (src == null || src.isEmpty()) {
                continue;
            }
            Map.Entry<String, Object> entry = src.entrySet().iterator().next();
            Map<String, Object> inner = QueryEngine.asMap(entry.getValue());
            Map<String, Object> terms = inner == null ? null : QueryEngine.asMap(inner.get("terms"));
            Map<String, Object> hist = inner == null ? null : QueryEngine.asMap(inner.get("date_histogram"));
            if (terms != null && terms.get("field") != null) {
                sources.add(new CompositeSource(entry.getKey(), FieldAccessor.stringify(terms.get("field")), false));
            } else if (hist != null && hist.get("field") != null) {
                CompositeSource source = new CompositeSource(entry.getKey(),
                        FieldAccessor.stringify(hist.get("field")), true);
                if (hist.get("interval") instanceof Number) {
                    source.interval = ((Number) hist.get("interval")).longValue();
                }
                sources.add(source);
            } else {
                throw new EsException(400, "parsing_exception",
                        "unsupported composite source [" + entry.getKey() + "] (only terms / date_histogram sources are supported)");
            }
        }
        if (sources.isEmpty()) {
            throw new EsException(400, "parsing_exception", "composite aggregation requires sources");
        }

        // group docs by the tuple of bucket values
        LinkedHashMap<String, List<QueryEngine.ScoredHit>> groups = new LinkedHashMap<>();
        LinkedHashMap<String, List<Object>> displayKeys = new LinkedHashMap<>();
        for (QueryEngine.ScoredHit hit : hits) {
            List<Object> keyValues = new ArrayList<>(sources.size());
            StringBuilder canonical = new StringBuilder();
            for (CompositeSource source : sources) {
                Object v = source.valueOf(hit.doc.source, false);
                if (v == null) {
                    keyValues = null;
                    break;
                }
                keyValues.add(v);
                if (v instanceof Number) {
                    canonical.append(new BigDecimal(v.toString()).stripTrailingZeros().toPlainString());
                } else {
                    canonical.append(FieldAccessor.stringify(v));
                }
                canonical.append('\u0001');
            }
            if (keyValues == null) {
                continue;
            }
            String key = canonical.toString();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(hit);
            displayKeys.putIfAbsent(key, keyValues);
        }

        // "after" in the request narrows to buckets strictly after that key
        List<Object> after = null;
        Map<String, Object> afterSpec = QueryEngine.asMap(spec == null ? null : spec.get("after"));
        if (afterSpec != null && !afterSpec.isEmpty()) {
            after = new ArrayList<>(sources.size());
            for (CompositeSource source : sources) {
                after.add(afterSpec.get(source.keyName));
            }
        }
        if (after != null) {
            List<String> keys = new ArrayList<>(groups.keySet());
            for (String key : keys) {
                if (compareTuples(displayKeys.get(key), after) <= 0) {
                    groups.remove(key);
                }
            }
        }

        List<Map.Entry<String, List<QueryEngine.ScoredHit>>> ordered = new ArrayList<>(groups.entrySet());
        ordered.sort((a, b) -> compareTuples(displayKeys.get(a.getKey()), displayKeys.get(b.getKey())));

        List<Map<String, Object>> buckets = new ArrayList<>();
        Map<String, Object> lastKey = afterSpec != null ? new LinkedHashMap<>(afterSpec) : null;
        for (Map.Entry<String, List<QueryEngine.ScoredHit>> group : ordered) {
            if (buckets.size() >= size) {
                break;
            }
            List<Object> keyValues = displayKeys.get(group.getKey());
            Map<String, Object> keyMap = new LinkedHashMap<>();
            for (int i = 0; i < sources.size(); i++) {
                keyMap.put(sources.get(i).keyName, keyValues.get(i));
            }
            lastKey = keyMap;
            List<QueryEngine.ScoredHit> members = group.getValue();
            Map<String, Object> bucket = new LinkedHashMap<>();
            bucket.put("key", keyMap);
            bucket.put("doc_count", (long) members.size());
            if (subAggs != null && !subAggs.isEmpty()) {
                bucket.putAll(build(members, subAggs, false));
            }
            buckets.add(bucket);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        if (lastKey != null) {
            result.put("after_key", lastKey);
        }
        result.put("buckets", buckets);
        return result;
    }

    /** Ascending tuple comparison; nulls (absent after-values) sort before anything. */
    private static int compareTuples(List<Object> a, List<Object> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            Object va = a.get(i);
            Object vb = b.get(i);
            int cmp;
            if (va == null && vb == null) {
                cmp = 0;
            } else if (va == null) {
                cmp = -1;
            } else if (vb == null) {
                cmp = 1;
            } else {
                cmp = FieldAccessor.compare(va, vb);
            }
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.size(), b.size());
    }

    // ------------------------------------------------------------ metric aggs

    private static List<BigDecimal> numbers(List<QueryEngine.ScoredHit> hits, String field, Object missing) {
        List<BigDecimal> values = new ArrayList<>();
        for (QueryEngine.ScoredHit hit : hits) {
            for (Object value : values(hit, field, missing)) {
                if (value instanceof Number) {
                    values.add(new BigDecimal(value.toString()));
                }
            }
        }
        return values;
    }

    private static List<Object> values(QueryEngine.ScoredHit hit, String field, Object missing) {
        List<Object> resolved = new ArrayList<>();
        for (Object value : FieldAccessor.resolve(hit.doc.source, field)) {
            resolved.add(value);
        }
        if (resolved.isEmpty() && missing != null) {
            resolved.add(missing);
        }
        return resolved;
    }

    private static BigDecimal sum(List<QueryEngine.ScoredHit> hits, String field, Object missing) {
        BigDecimal total = BigDecimal.ZERO;
        for (BigDecimal value : numbers(hits, field, missing)) {
            total = total.add(value);
        }
        return total;
    }

    private static BigDecimal avg(List<QueryEngine.ScoredHit> hits, String field, Object missing) {
        List<BigDecimal> values = numbers(hits, field, missing);
        if (values.isEmpty()) {
            return null;
        }
        BigDecimal total = BigDecimal.ZERO;
        for (BigDecimal value : values) {
            total = total.add(value);
        }
        return total.divide(new BigDecimal(values.size()), 10, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros();
    }

    private static BigDecimal minMax(List<QueryEngine.ScoredHit> hits, String field, Object missing, boolean min) {
        List<BigDecimal> values = numbers(hits, field, missing);
        if (values.isEmpty()) {
            return null;
        }
        BigDecimal best = values.get(0);
        for (BigDecimal value : values) {
            int cmp = value.compareTo(best);
            if (min ? cmp < 0 : cmp > 0) {
                best = value;
            }
        }
        return best;
    }

    private static long valueCount(List<QueryEngine.ScoredHit> hits, String field) {
        long count = 0;
        for (QueryEngine.ScoredHit hit : hits) {
            count += FieldAccessor.resolve(hit.doc.source, field).size();
        }
        return count;
    }

    private static long cardinality(List<QueryEngine.ScoredHit> hits, String field) {
        Set<String> distinct = new LinkedHashSet<>();
        for (QueryEngine.ScoredHit hit : hits) {
            for (Object value : FieldAccessor.resolve(hit.doc.source, field)) {
                distinct.add(value instanceof Number ? new BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
                        : FieldAccessor.stringify(value));
            }
        }
        return distinct.size();
    }

    private static Map<String, Object> stats(List<QueryEngine.ScoredHit> hits, String field, Object missing) {
        List<BigDecimal> values = numbers(hits, field, missing);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", (long) values.size());
        result.put("min", values.isEmpty() ? null : minMax(hits, field, missing, true));
        result.put("max", values.isEmpty() ? null : minMax(hits, field, missing, false));
        result.put("avg", avg(hits, field, missing));
        result.put("sum", sum(hits, field, missing));
        return result;
    }

    private static Map<String, Object> singleValue(String name, Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        // sums render as fractional doubles like real ES (e.g. 10.0)
        if ("sum".equals(name) && value instanceof BigDecimal) {
            result.put("value", ((BigDecimal) value).doubleValue());
        } else if (value instanceof BigDecimal) {
            BigDecimal stripped = ((BigDecimal) value).stripTrailingZeros();
            result.put("value", stripped.scale() <= 0 ? stripped.longValue() : stripped.doubleValue());
        } else {
            result.put("value", value);
        }
        return result;
    }
}
