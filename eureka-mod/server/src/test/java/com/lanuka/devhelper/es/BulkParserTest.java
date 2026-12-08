package com.lanuka.devhelper.es;

import com.lanuka.devhelper.es.http.BulkParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BulkParserTest {

    @Test
    void parsesAllFourOperations() {
        String ndjson = ""
                + "{\"index\":{\"_index\":\"users\",\"_type\":\"customer\",\"_id\":\"1\"}}\n"
                + "{\"name\":\"ann\"}\n"
                + "{\"delete\":{\"_index\":\"users\",\"_type\":\"customer\",\"_id\":\"2\"}}\n"
                + "{\"create\":{\"_index\":\"users\",\"_type\":\"customer\",\"_id\":\"3\"}}\n"
                + "{\"name\":\"cy\"}\n"
                + "{\"update\":{\"_index\":\"users\",\"_id\":\"4\"}}\n"
                + "{\"doc\":{\"age\":30},\"doc_as_upsert\":true}\n"
                + "\n"; // trailing blank line must be ignored
        List<BulkParser.BulkAction> actions = BulkParser.parse(
                ndjson.getBytes(StandardCharsets.UTF_8), null, null);

        assertEquals(4, actions.size());
        assertEquals(BulkParser.Op.INDEX, actions.get(0).op);
        assertEquals("users", actions.get(0).index);
        assertEquals("customer", actions.get(0).type);
        assertEquals("ann", actions.get(0).source.get("name"));

        assertEquals(BulkParser.Op.DELETE, actions.get(1).op);
        assertEquals("2", actions.get(1).id);
        assertNull(actions.get(1).source);

        assertEquals(BulkParser.Op.CREATE, actions.get(2).op);

        assertEquals(BulkParser.Op.UPDATE, actions.get(3).op);
        assertNull(actions.get(3).source);
        assertEquals(30, actions.get(3).doc.get("age"));
        assertTrue(actions.get(3).docAsUpsert);
    }

    @Test
    void pathDefaultsFillMissingMeta() {
        String ndjson = "{\"index\":{\"_id\":\"9\"}}\n{\"x\":1}\n";
        List<BulkParser.BulkAction> actions = BulkParser.parse(
                ndjson.getBytes(StandardCharsets.UTF_8), "def-index", "def-type");
        assertEquals("def-index", actions.get(0).index);
        assertEquals("def-type", actions.get(0).type);
    }

    @Test
    void externalVersionsArePickedUp() {
        String ndjson = "{\"index\":{\"_id\":\"1\",\"version\":42,\"version_type\":\"external\"}}\n{\"x\":1}\n";
        assertEquals(42L, BulkParser.parse(ndjson.getBytes(StandardCharsets.UTF_8), null, null).get(0).externalVersion);
        String internal = "{\"index\":{\"_id\":\"1\",\"version\":42,\"version_type\":\"internal\"}}\n{\"x\":1}\n";
        assertNull(BulkParser.parse(internal.getBytes(StandardCharsets.UTF_8), null, null).get(0).externalVersion);
    }

    @Test
    void malformedLinesThrow400() {
        String[] bad = {
                "not json\n",
                "{\"frobnicate\":{\"_id\":\"1\"}}\n{\"x\":1}\n",                       // unknown op
                "{\"update\":{\"_id\":\"1\"}}\n",                                     // missing source
                "{\"update\":{\"_id\":\"1\"}}\n{\"script\":{\"source\":\"1\"}}\n",    // scripted update
        };
        for (String ndjson : bad) {
            try {
                BulkParser.parse(ndjson.getBytes(StandardCharsets.UTF_8), "idx", null);
                throw new AssertionError("expected EsException for: " + ndjson);
            } catch (com.lanuka.devhelper.es.EsException e) {
                assertEquals(400, e.getStatus(), ndjson);
            }
        }
    }
}
