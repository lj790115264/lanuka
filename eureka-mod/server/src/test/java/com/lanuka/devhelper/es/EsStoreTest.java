package com.lanuka.devhelper.es;

import com.lanuka.devhelper.config.DevHelperProperties;
import com.lanuka.devhelper.es.store.EsDoc;
import com.lanuka.devhelper.es.store.EsIndex;
import com.lanuka.devhelper.es.store.EsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EsStoreTest {

    @TempDir
    Path tempDir;

    private EsStore newStore() {
        DevHelperProperties props = new DevHelperProperties();
        props.setDataDir(tempDir.toString());
        EsStore store = new EsStore(props);
        store.load();
        return store;
    }

    @Test
    void indexCrudAndAutoCreate() {
        EsStore store = newStore();
        assertFalse(store.hasIndex("users"));

        store.indexDoc("users", "_doc", "1", mapOf("name", "ann"), false, null);
        assertTrue(store.hasIndex("users"));

        // document ops auto-create missing indexes
        store.indexDoc("orders", "_doc", "o1", mapOf("amount", 5), false, null);
        assertTrue(store.hasIndex("orders"));

        com.lanuka.devhelper.es.store.EsIndex created = store.createIndex("plain", null, null, false);
        assertNotNull(created);
        try {
            store.createIndex("plain", null, null, false);
            throw new AssertionError("expected EsException");
        } catch (EsException e) {
            assertEquals(400, e.getStatus());
        }

        assertTrue(store.deleteIndex("orders"));
        assertFalse(store.hasIndex("orders"));
        try {
            store.indexDoc("gone", "_doc", "x", new HashMap<>(), true, null); // create-only still auto-creates
            assertTrue(store.hasIndex("gone"));
        } finally {
            store.deleteIndex("gone");
        }
    }

    @Test
    void docCrudWithGetAndDeleteNotFoundSemantics() {
        EsStore store = newStore();
        EsStore.DocResult r1 = store.indexDoc("users", "customer", "1", mapOf("name", "ann"), false, null);
        assertTrue(r1.created);
        assertEquals(1, r1.version);

        EsStore.DocResult r2 = store.indexDoc("users", "customer", "1", mapOf("name", "bob"), false, null);
        assertFalse(r2.created);
        assertEquals(2, r2.version);

        EsDoc got = store.getDoc("users", "customer", "1");
        assertNotNull(got);
        assertEquals("bob", got.source.get("name"));

        assertNull(store.getDoc("users", "customer", "404"));
        try {
            store.getDoc("missing-index", "customer", "1");
            throw new AssertionError("expected index_not_found");
        } catch (EsException e) {
            assertEquals(404, e.getStatus());
        }

        // type mismatch -> not found
        assertNull(store.getDoc("users", "other-type", "1"));

        EsStore.DeleteResult del = store.deleteDoc("users", "customer", "1");
        assertTrue(del.found);
        EsStore.DeleteResult delAgain = store.deleteDoc("users", "customer", "1");
        assertFalse(delAgain.found);
    }

    @Test
    void createOpTypeConflictsAndExternalVersions() {
        EsStore store = newStore();
        store.indexDoc("i", "_doc", "1", mapOf("a", 1), false, null);

        try {
            store.indexDoc("i", "_doc", "1", mapOf("a", 2), true, null);
            throw new AssertionError("expected conflict");
        } catch (EsException e) {
            assertEquals(409, e.getStatus());
        }

        // external version must be strictly higher
        try {
            store.indexDoc("i", "_doc", "1", mapOf("a", 3), false, 1L);
            throw new AssertionError("expected conflict");
        } catch (EsException e) {
            assertEquals(409, e.getStatus());
        }
        EsStore.DocResult ext = store.indexDoc("i", "_doc", "1", mapOf("a", 4), false, 100L);
        assertEquals(100, ext.version);
    }

    @Test
    void updateMergesTopLevelAndUpserts() {
        EsStore store = newStore();
        store.indexDoc("i", "_doc", "1", mapOf("a", 1, "nested", mapOf("x", 1)), false, null);

        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("b", 2);
        doc.put("nested", mapOf("y", 2)); // objects are replaced wholesale, like ES "doc"
        EsStore.UpdateResult updated = store.updateDoc("i", "_doc", "1", doc, null, false);
        assertEquals("updated", updated.result);
        assertEquals(2, updated.version);

        EsDoc got = store.getDoc("i", "_doc", "1");
        assertEquals(1, got.source.get("a"));
        assertEquals(2, got.source.get("b"));
        Map<?, ?> nested = (Map<?, ?>) got.source.get("nested");
        assertEquals(2, nested.get("y"));
        assertNull(nested.get("x"));

        // upsert creates when missing
        EsStore.UpdateResult upserted = store.updateDoc("i", "_doc", "9", mapOf("b", 2), mapOf("a", 10), false);
        assertEquals("created", upserted.result);
        assertEquals(10, store.getDoc("i", "_doc", "9").source.get("a"));

        // no upsert -> document_missing 404
        try {
            store.updateDoc("i", "_doc", "77", mapOf("b", 2), null, false);
            throw new AssertionError("expected 404");
        } catch (EsException e) {
            assertEquals(404, e.getStatus());
        }
    }

    @Test
    void persistsAcrossReload() {
        EsStore store = newStore();
        store.indexDoc("keep", "_doc", "1", mapOf("name", "ann"), false, null);
        store.indexDoc("keep", "_doc", "2", mapOf("name", "bob"), false, null);
        store.indexDoc("keep", "_doc", "3", mapOf("name", "cy"), false, null);
        store.deleteDoc("keep", "_doc", "2");
        store.indexDoc("keep", "_doc", "3", mapOf("name", "cy2"), false, null);

        EsStore reloaded = newStore(); // same temp dir, fresh instance
        assertTrue(reloaded.hasIndex("keep"));
        assertEquals(2, reloaded.totalDocs());
        assertEquals("cy2", reloaded.getDoc("keep", "_doc", "3").source.get("name"));

        assertTrue(reloaded.deleteIndex("keep"));
        assertFalse(newStore().hasIndex("keep"));
    }

    @Test
    void indexNameValidation() {
        EsStore store = newStore();
        try {
            store.createIndex("UPPER", null, null, false);
            throw new AssertionError("expected 400");
        } catch (EsException e) {
            assertEquals(400, e.getStatus());
        }
        try {
            store.createIndex("_hidden", null, null, false);
            throw new AssertionError("expected 400");
        } catch (EsException e) {
            assertEquals(400, e.getStatus());
        }
        try {
            store.createIndex("has space", null, null, false);
            throw new AssertionError("expected 400");
        } catch (EsException e) {
            assertEquals(400, e.getStatus());
        }
    }

    @Test
    void clearDocsKeepsIndexAndMappings() {
        EsStore store = newStore();
        store.createIndex("t", null, mapOf("_doc", mapOf("properties", mapOf("a", mapOf("type", "long")))), false);
        store.indexDoc("t", "_doc", "1", mapOf("a", 1), false, null);
        assertEquals(1, store.clearDocs("t"));
        assertEquals(0, store.totalDocs());
        EsIndex index = store.requireIndex("t");
        assertFalse(index.mappings.isEmpty());
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
