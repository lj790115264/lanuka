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
                                + "] (devhelper-es supports terms/sum/avg/min/max/value_count/stats/cardinality, no nesting)");
            }
            Map<String, Object> spec = QueryEngine.asMap(typeEntry.getValue());
            String field = spec == null ? null : spec.get("field") == null ? null : FieldAccessor.stringify(spec.get("field"));
            Object missing = spec == null ? null : spec.get("missing");
            String name = typedKeys ? type + "#" + entry.getKey() : entry.getKey();
            switch (type) {
                case "terms":
                    out.put(termsName(typedKeys, entry.getKey(), hits, field), terms(hits, field, spec, missing));
                    break;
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

    private static boolean isAggType(String key) {
        switch (key) {
            case "terms":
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

    private static Map<String, Object> terms(List<QueryEngine.ScoredHit> hits, String field,
                                             Map<String, Object> spec, Object missing) {
        int size = 10;
        if (spec != null && spec.get("size") instanceof Number) {
            size = ((Number) spec.get("size")).intValue();
        }
        Map<String, Long> stringCounts = new LinkedHashMap<>();
        Map<BigDecimal, Long> numberCounts = new LinkedHashMap<>();
        boolean allNumbers = true;
        long valuesSeen = 0;
        for (QueryEngine.ScoredHit hit : hits) {
            for (Object value : values(hit, field, missing)) {
                valuesSeen++;
                if (value instanceof Number) {
                    numberCounts.merge(new BigDecimal(value.toString()), 1L, Long::sum);
                } else {
                    allNumbers = false;
                    stringCounts.merge(FieldAccessor.stringify(value), 1L, Long::sum);
                }
            }
        }
        List<Map<String, Object>> buckets = new ArrayList<>();
        if (allNumbers) {
            numberCounts.entrySet().stream()
                    .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()) != 0
                            ? Long.compare(b.getValue(), a.getValue())
                            : a.getKey().compareTo(b.getKey()))
                    .limit(size)
                    .forEach(e -> buckets.add(bucket(e.getKey(), e.getValue())));
        } else {
            // Mixed/strings: merge numeric keys into string keys so buckets stay uniform.
            Map<String, Long> counts = new LinkedHashMap<>();
            numberCounts.forEach((k, v) -> counts.merge(k.toPlainString(), v, Long::sum));
            stringCounts.forEach((k, v) -> counts.merge(k, v, Long::sum));
            counts.entrySet().stream()
                    .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()) != 0
                            ? Long.compare(b.getValue(), a.getValue())
                            : a.getKey().compareTo(b.getKey()))
                    .limit(size)
                    .forEach(e -> buckets.add(bucket(e.getKey(), e.getValue())));
        }
        long inBuckets = buckets.stream().mapToLong(b -> (Long) b.get("doc_count")).sum();
        long other = valuesSeen - inBuckets;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("doc_count_error_upper_bound", 0);
        result.put("sum_other_doc_count", other);
        result.put("buckets", buckets);
        return result;
    }

    private static Map<String, Object> bucket(Object key, long count) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("key", key);
        b.put("doc_count", count);
        return b;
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
