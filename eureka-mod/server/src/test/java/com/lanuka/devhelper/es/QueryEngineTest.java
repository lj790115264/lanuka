package com.lanuka.devhelper.es;

import com.lanuka.devhelper.es.query.QueryEngine;
import com.lanuka.devhelper.es.store.EsDoc;
import com.lanuka.devhelper.es.store.EsIndex;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryEngineTest {

    private final EsIndex index = new EsIndex("t");
    private int idSeq = 0;

    private QueryEngine.Candidate doc(Map<String, Object> source) {
        EsDoc d = new EsDoc(String.valueOf(++idSeq), "_doc", 1, source);
        return new QueryEngine.Candidate(index, d);
    }

    private static Map<String, Object> map(String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    @Test
    void termMatchesExactValuesIncludingNumbers() {
        QueryEngine.Candidate c = doc(map("status", "PAID"));
        assertTrue(QueryEngine.score(c, map("term", map("status", "PAID"))) > 0);
        assertEquals(0, QueryEngine.score(c, map("term", map("status", "paid"))));
        QueryEngine.Candidate numeric = doc(map("amount", 10));
        assertTrue(QueryEngine.score(numeric, map("term", map("amount", 10.0))) > 0);
    }

    @Test
    void matchTokenizesAndMatchesCaseInsensitive() {
        QueryEngine.Candidate c = doc(map("title", "Hello World 订单"));
        assertTrue(QueryEngine.score(c, map("match", map("title", "hello world"))) > 0);
        assertTrue(QueryEngine.score(c, map("match", map("title", "订单"))) > 0);
        assertEquals(0, QueryEngine.score(c, map("match", map("title", "goodbye"))));
    }

    @Test
    void matchPhraseRequiresAdjacency() {
        QueryEngine.Candidate c = doc(map("title", "订单发货消息"));
        assertTrue(QueryEngine.score(c, map("match_phrase", map("title", "订单发货"))) > 0);
        assertTrue(QueryEngine.score(c, map("match_phrase", map("title", "单发"))) > 0);
        assertEquals(0, QueryEngine.score(c, map("match_phrase", map("title", "订单消息"))));
        QueryEngine.Candidate en = doc(map("title", "quick brown fox"));
        assertTrue(QueryEngine.score(en, map("match_phrase", map("title", "brown fox"))) > 0);
        assertEquals(0, QueryEngine.score(en, map("match_phrase", map("title", "fox brown"))));
    }

    @Test
    void boolCombinesClauses() {
        QueryEngine.Candidate c = doc(mapOf("status", "PAID", "amount", 100, "deleted", false));
        Map<String, Object> query = map("bool", mapOf(
                "must", Arrays.asList(map("term", map("status", "PAID"))),
                "filter", Arrays.asList(map("range", map("amount", mapOf("gte", 50, "lte", 200)))),
                "must_not", Arrays.asList(map("term", map("deleted", true)))));
        assertTrue(QueryEngine.score(c, query) > 0);

        Map<String, Object> failRange = map("bool", mapOf(
                "filter", Arrays.asList(map("range", map("amount", mapOf("gt", 500))))));
        assertEquals(0, QueryEngine.score(c, failRange));

        // should-only: at least one must match by default
        Map<String, Object> shouldOnly = map("bool", mapOf(
                "should", Arrays.asList(map("term", map("status", "NEW")))));
        assertEquals(0, QueryEngine.score(c, shouldOnly));
        Map<String, Object> shouldHit = map("bool", mapOf(
                "should", Arrays.asList(map("term", map("status", "PAID")))));
        assertTrue(QueryEngine.score(c, shouldHit) > 0);
    }

    @Test
    void existsAndMissing() {
        QueryEngine.Candidate c = doc(map("a", 1));
        assertTrue(QueryEngine.score(c, map("exists", map("field", "a"))) > 0);
        assertEquals(0, QueryEngine.score(c, map("exists", map("field", "zzz"))));
        assertTrue(QueryEngine.score(c, map("missing", map("field", "zzz"))) > 0);
    }

    @Test
    void rangePrefixWildcardIds() {
        QueryEngine.Candidate c = doc(map("path", "/usr/local/bin"));
        assertTrue(QueryEngine.score(c, map("prefix", map("path", "/usr"))) > 0);
        assertTrue(QueryEngine.score(c, map("wildcard", map("path", "/usr/*/bin"))) > 0);
        assertEquals(0, QueryEngine.score(c, map("wildcard", map("path", "/usr/*/log"))));
        QueryEngine.Candidate byId = new QueryEngine.Candidate(index, new EsDoc("99", "_doc", 1, new HashMap<>()));
        assertTrue(QueryEngine.score(byId, map("ids", map("values", Arrays.asList("99", "100")))) > 0);
    }

    @Test
    void unsupportedQueryTypeThrows400() {
        try {
            QueryEngine.score(doc(new HashMap<>()), map("function_score", new HashMap<>()));
            throw new AssertionError("expected EsException");
        } catch (com.lanuka.devhelper.es.EsException e) {
            assertEquals(400, e.getStatus());
        }
    }

    @Test
    void executeSortsByScoreAndApplySortRearranges() {
        List<QueryEngine.Candidate> candidates = Arrays.asList(
                doc(map("f", "a")), doc(map("f", "b")), doc(map("f", "c")));
        List<QueryEngine.ScoredHit> hits = QueryEngine.execute(candidates, null);
        assertEquals(3, hits.size());

        QueryEngine.applySort(hits, Collections.singletonList(map("f", mapOf("order", "desc"))));
        assertEquals("c", hits.get(0).doc.source.get("f"));
        assertEquals("a", hits.get(2).doc.source.get("f"));
        assertEquals("c", hits.get(0).sortValues.get(0));
    }

    @SafeVarargs
    private static Map<String, Object> mapOf(Map.Entry<String, Object>... entries) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : entries) {
            m.put(e.getKey(), e.getValue());
        }
        return m;
    }

    private static Map.Entry<String, Object> entry(String key, Object value) {
        return new java.util.AbstractMap.SimpleEntry<>(key, value);
    }

    // helper overload so mapOf reads naturally
    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
