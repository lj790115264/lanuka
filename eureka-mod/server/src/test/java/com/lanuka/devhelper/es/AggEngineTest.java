package com.lanuka.devhelper.es;

import com.lanuka.devhelper.es.query.AggEngine;
import com.lanuka.devhelper.es.query.QueryEngine;
import com.lanuka.devhelper.es.store.EsDoc;
import com.lanuka.devhelper.es.store.EsIndex;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AggEngineTest {

    private QueryEngine.ScoredHit hit(String fc, String bank, double fee) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("FC", fc);
        source.put("BANK", bank);
        source.put("FEE", fee);
        EsIndex index = new EsIndex("t");
        return new QueryEngine.ScoredHit(index, new EsDoc(fc + bank, "_doc", 1, source), 1.0);
    }

    @Test
    void nestedTermsWithMetricSubAgg() {
        List<QueryEngine.ScoredHit> hits = Arrays.asList(
                hit("A", "B1", 10), hit("A", "B1", 2.5), hit("A", "B2", 5),
                hit("C", "B1", 7));

        Map<String, Object> subSub = new LinkedHashMap<>();
        subSub.put("sum_fee", new LinkedHashMap<>(Collections.singletonMap("sum", colMap("FEE"))));
        Map<String, Object> byBank = new LinkedHashMap<>();
        byBank.put("terms", colMap("BANK"));
        byBank.put("aggregations", subSub);
        Map<String, Object> byFcSub = new LinkedHashMap<>();
        byFcSub.put("by_bank", byBank);
        Map<String, Object> byFc = new LinkedHashMap<>();
        byFc.put("terms", colMap("FC"));
        byFc.put("aggregations", byFcSub);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("by_fc", byFc);

        Map<String, Object> result = AggEngine.build(hits, root, false);
        Map<?, ?> fc = (Map<?, ?>) result.get("by_fc");
        List<?> buckets = (List<?>) fc.get("buckets");
        assertEquals(2, buckets.size());

        Map<?, ?> first = (Map<?, ?>) buckets.get(0); // doc_count desc -> A(3) before C(1)
        assertEquals("A", first.get("key"));
        assertEquals(3L, first.get("doc_count"));

        Map<?, ?> bankAgg = (Map<?, ?>) first.get("by_bank");
        List<?> bankBuckets = (List<?>) bankAgg.get("buckets");
        assertEquals(2, bankBuckets.size());
        Map<?, ?> b1 = (Map<?, ?>) bankBuckets.get(0);
        assertEquals("B1", b1.get("key"));
        assertEquals(2L, b1.get("doc_count"));
        Map<?, ?> sumFee = (Map<?, ?>) b1.get("sum_fee");
        assertNotNull(sumFee);
        assertEquals(12.5, ((Number) sumFee.get("value")).doubleValue(), 1e-9);
    }

    @Test
    void typedKeysPrefixesTopLevelOnly() {
        List<QueryEngine.ScoredHit> hits = Collections.singletonList(hit("A", "B1", 1));
        Map<String, Object> sub = new LinkedHashMap<>();
        sub.put("by_bank", new LinkedHashMap<>(Collections.singletonMap("terms", colMap("BANK"))));
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("terms", colMap("FC"));
        def.put("aggregations", sub);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("by_fc", def);

        Map<String, Object> result = AggEngine.build(hits, root, true);
        assertNotNull(result.get("sterms#by_fc"), "top level agg key must be typed");
        Map<?, ?> fc = (Map<?, ?>) result.get("sterms#by_fc");
        Map<?, ?> bucket = (Map<?, ?>) ((List<?>) fc.get("buckets")).get(0);
        assertNotNull(bucket.get("by_bank"), "nested agg key must stay untyped");
    }

    private static Map<String, Object> colMap(String field) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("field", field);
        return m;
    }

    @Test
    void compositeAggGroupsSubAggsAndPagesAfterKey() {
        List<QueryEngine.ScoredHit> hits = Arrays.asList(
                hit("A", "B1", 10), hit("A", "B1", 2.5), hit("A", "B2", 5),
                hit("C", "B1", 7));

        Map<String, Object> sumFee = new LinkedHashMap<>();
        sumFee.put("sum", colMap("FEE"));
        Map<String, Object> subAggs = new LinkedHashMap<>();
        subAggs.put("TOTAL", sumFee);

        Map<String, Object> compositeSpec = new LinkedHashMap<>();
        compositeSpec.put("size", 2);
        Map<String, Object> s1 = new LinkedHashMap<>();
        s1.put("FC", new LinkedHashMap<>(Collections.singletonMap("terms", colMap("FC"))));
        Map<String, Object> s2 = new LinkedHashMap<>();
        s2.put("BANK", new LinkedHashMap<>(Collections.singletonMap("terms", colMap("BANK"))));
        compositeSpec.put("sources", Arrays.asList(s1, s2));
        // sub-aggs sit NEXT TO "composite", not inside it (same shape as real client DSLs)
        Map<String, Object> aggDef = new LinkedHashMap<>();
        aggDef.put("composite", compositeSpec);
        aggDef.put("aggregations", subAggs);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("my_agg", aggDef);

        Map<String, Object> result = AggEngine.build(hits, root, false);
        Map<?, ?> agg = (Map<?, ?>) result.get("my_agg");
        List<?> buckets = (List<?>) agg.get("buckets");
        assertEquals(2, buckets.size());
        Map<?, ?> first = (Map<?, ?>) buckets.get(0);
        Map<?, ?> key = (Map<?, ?>) first.get("key");
        assertEquals("A", key.get("FC"));
        assertEquals("B1", key.get("BANK"));
        assertEquals(2L, first.get("doc_count"));
        assertEquals(12.5, ((Number) ((Map<?, ?>) first.get("TOTAL")).get("value")).doubleValue(), 1e-9);

        // after-key pagination: first page (key asc) held A/B1 + A/B2, so after_key is A/B2
        @SuppressWarnings("unchecked")
        Map<String, Object> afterKey = (Map<String, Object>) agg.get("after_key");
        assertEquals("A", afterKey.get("FC"));
        assertEquals("B2", afterKey.get("BANK"));
        compositeSpec.put("after", afterKey);
        Map<String, Object> page2 = AggEngine.build(hits, root, false);
        Map<?, ?> agg2 = (Map<?, ?>) page2.get("my_agg");
        List<?> buckets2 = (List<?>) agg2.get("buckets");
        assertEquals(1, buckets2.size()); // only C/B1 remains
        Map<?, ?> first2 = (Map<?, ?>) buckets2.get(0);
        assertEquals("C", ((Map<?, ?>) first2.get("key")).get("FC"));
        assertEquals(7.0, ((Number) ((Map<?, ?>) first2.get("TOTAL")).get("value")).doubleValue(), 1e-9);
    }

    @Test
    void compositeDateHistogramSourceBucketsByDay() {
        List<QueryEngine.ScoredHit> hits = Arrays.asList(
                hit("A", "B1", 10), hit("A", "B1", 2.5), hit("A", "B2", 5),
                hit("C", "B1", 7));

        List<QueryEngine.ScoredHit> timed = new java.util.ArrayList<>();
        for (QueryEngine.ScoredHit h : hits) {
            h.doc.source.put("SIGN_TIME", "C".equals(h.doc.source.get("FC"))
                    ? "2026-12-02 09:00:00" : "2026-12-01 09:10:57");
            timed.add(h);
        }

        Map<String, Object> sumFee = new LinkedHashMap<>();
        sumFee.put("sum", colMap("FEE"));
        Map<String, Object> subAggs = new LinkedHashMap<>();
        subAggs.put("TOTAL", sumFee);

        Map<String, Object> hist = new LinkedHashMap<>();
        hist.put("field", "SIGN_TIME");
        hist.put("interval", 86_400_000);
        hist.put("format", "yyyy-MM-dd");
        Map<String, Object> dateSrc = new LinkedHashMap<>();
        dateSrc.put("SIGN_DATE", new LinkedHashMap<>(Collections.singletonMap("date_histogram", hist)));
        Map<String, Object> termsSrc = new LinkedHashMap<>();
        termsSrc.put("FC", new LinkedHashMap<>(Collections.singletonMap("terms", colMap("FC"))));

        Map<String, Object> compositeSpec = new LinkedHashMap<>();
        compositeSpec.put("size", 10);
        compositeSpec.put("sources", Arrays.asList(termsSrc, dateSrc));
        Map<String, Object> aggDef = new LinkedHashMap<>();
        aggDef.put("composite", compositeSpec);
        aggDef.put("aggregations", subAggs);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("my_agg", aggDef);

        Map<String, Object> result = AggEngine.build(timed, root, false);
        Map<?, ?> agg = (Map<?, ?>) result.get("my_agg");
        List<?> buckets = (List<?>) agg.get("buckets");
        assertEquals(2, buckets.size());

        // day keys are epoch millis aligned to UTC day starts; groups sort by (FC asc, day asc)
        Map<?, ?> first = (Map<?, ?>) buckets.get(0);
        Map<?, ?> key = (Map<?, ?>) first.get("key");
        assertEquals("A", key.get("FC"));
        Object day1 = key.get("SIGN_DATE");
        assertTrue(day1 instanceof Number, "date_histogram composite key must be epoch millis");
        long day1Millis = ((Number) day1).longValue();
        assertEquals(0, day1Millis % 86_400_000L, "bucket must be interval-aligned");

        Map<?, ?> second = (Map<?, ?>) buckets.get(1);
        Map<?, ?> key2 = (Map<?, ?>) second.get("key");
        assertEquals("C", key2.get("FC"));
        assertTrue(((Number) key2.get("SIGN_DATE")).longValue() > day1Millis, "next day bucket is larger");

        // same-day docs fall in one bucket with summed fee
        assertEquals(3L, first.get("doc_count"));
        assertEquals(17.5, ((Number) ((Map<?, ?>) first.get("TOTAL")).get("value")).doubleValue(), 1e-9);
    }
}
