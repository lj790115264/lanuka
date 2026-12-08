package com.lanuka.devhelper.es;

import com.lanuka.devhelper.es.query.FieldAccessor;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FieldAccessorTest {

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void resolvesSimpleAndDottedPaths() {
        Map<String, Object> source = map("name", "order", "user", map("id", 42, "addr", map("city", "hangzhou")));
        assertEquals(Arrays.asList("order"), FieldAccessor.resolve(source, "name"));
        assertEquals(Arrays.asList(42), FieldAccessor.resolve(source, "user.id"));
        assertEquals(Arrays.asList("hangzhou"), FieldAccessor.resolve(source, "user.addr.city"));
        assertTrue(FieldAccessor.resolve(source, "missing").isEmpty());
        assertTrue(FieldAccessor.resolve(source, "user.missing.deep").isEmpty());
    }

    @Test
    void fansOutAcrossArraysOfObjects() {
        Map<String, Object> source = map("tags", Arrays.asList(
                map("name", "a"), map("name", "b"), map("other", 1)));
        List<Object> values = FieldAccessor.resolve(source, "tags.name");
        assertEquals(Arrays.asList("a", "b"), values);
    }

    @Test
    void supportsNumericListIndexes() {
        Map<String, Object> source = map("items", Arrays.asList("x", "y", "z"));
        assertEquals(Arrays.asList("y"), FieldAccessor.resolve(source, "items.1"));
        assertTrue(FieldAccessor.resolve(source, "items.9").isEmpty());
    }

    @Test
    void flattensNestedLists() {
        Map<String, Object> source = map("grid", Arrays.asList(Arrays.asList(1, 2), Arrays.asList(3)));
        assertEquals(Arrays.asList(1, 2, 3), FieldAccessor.resolve(source, "grid"));
    }

    @Test
    void numericCompareIgnoresScaleAndStringifyStripsZeros() {
        assertTrue(FieldAccessor.equalValues(10, 10.0));
        assertTrue(FieldAccessor.equalValues(1, "1"));
        assertTrue(FieldAccessor.equalValues(Boolean.TRUE, "true"));
        assertEquals("10", FieldAccessor.stringify(new java.math.BigDecimal("10.00")));
    }
}
