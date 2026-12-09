package com.lanuka.devhelper.es.query;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Dotted-path access into document sources: a.b.c, numeric list indexes (a.0),
 * and fan-out across arrays of objects (tags.name). Query matching always runs
 * against the flattened value list.
 */
public final class FieldAccessor {

    private FieldAccessor() {
    }

    /** Never null; returns every non-null value the path resolves to. */
    public static List<Object> resolve(Map<String, Object> source, String path) {
        List<Object> values = new ArrayList<>();
        if (source == null || path == null || path.isEmpty()) {
            return values;
        }
        List<Object> current = new ArrayList<>();
        current.add(source);
        for (String part : path.split("\\.")) {
            List<Object> next = new ArrayList<>();
            for (Object node : current) {
                collect(node, part, next);
            }
            current = next;
            if (current.isEmpty()) {
                return current;
            }
        }
        flatten(current, values);
        return values;
    }

    private static void collect(Object node, String part, List<Object> out) {
        if (node instanceof Map) {
            Object value = ((Map<?, ?>) node).get(part);
            if (value != null) {
                out.add(value);
            }
        } else if (node instanceof List) {
            List<?> list = (List<?>) node;
            Integer index = parseIntOrNull(part);
            if (index != null) {
                if (index >= 0 && index < list.size()) {
                    Object value = list.get(index);
                    if (value != null) {
                        out.add(value);
                    }
                }
            } else {
                for (Object element : list) {
                    collect(element, part, out);
                }
            }
        }
    }

    private static void flatten(List<?> in, List<Object> out) {
        for (Object value : in) {
            if (value instanceof List) {
                flatten((List<?>) value, out);
            } else {
                out.add(value);
            }
        }
    }

    private static Integer parseIntOrNull(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Canonical string form used by prefix/wildcard/match on scalar values. */
    public static String stringify(Object value) {
        if (value instanceof BigDecimal) {
            return ((BigDecimal) value).stripTrailingZeros().toPlainString();
        }
        return String.valueOf(value);
    }

    public static boolean isNumber(Object value) {
        return value instanceof Number;
    }

    /**
     * Comparison used by range queries and sorts: numbers as decimals, date-like
     * strings as epoch millis (so "2026-12-01 09:10:57" matches ISO UTC bounds),
     * anything else lexically.
     */
    public static int compare(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
        }
        if (DateTimes.bothTemporal(a, b)) {
            return Long.compare(DateTimes.parseToMillis(a), DateTimes.parseToMillis(b));
        }
        return stringify(a).compareTo(stringify(b));
    }

    public static boolean equalValues(Object docValue, Object termValue) {
        if (docValue == null || termValue == null) {
            return false;
        }
        if (docValue instanceof Number && termValue instanceof Number) {
            return compare(docValue, termValue) == 0;
        }
        if (docValue instanceof Boolean || termValue instanceof Boolean) {
            return Boolean.parseBoolean(stringify(docValue)) == Boolean.parseBoolean(stringify(termValue));
        }
        return stringify(docValue).equals(stringify(termValue));
    }
}
