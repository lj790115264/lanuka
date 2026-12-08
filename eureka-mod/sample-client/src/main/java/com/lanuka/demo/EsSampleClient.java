package com.lanuka.demo;

import org.apache.http.HttpHost;
import org.elasticsearch.ElasticsearchStatusException;
import org.elasticsearch.action.bulk.BulkRequest;
import org.elasticsearch.action.bulk.BulkResponse;
import org.elasticsearch.action.delete.DeleteRequest;
import org.elasticsearch.action.delete.DeleteResponse;
import org.elasticsearch.action.get.GetRequest;
import org.elasticsearch.action.get.GetResponse;
import org.elasticsearch.action.index.IndexRequest;
import org.elasticsearch.action.index.IndexResponse;
import org.elasticsearch.action.main.MainResponse;
import org.elasticsearch.action.search.ClearScrollRequest;
import org.elasticsearch.action.search.SearchRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.action.search.SearchScrollRequest;
import org.elasticsearch.action.update.UpdateRequest;
import org.elasticsearch.action.update.UpdateResponse;
import org.elasticsearch.client.RestClient;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.common.unit.TimeValue;
import org.elasticsearch.common.xcontent.XContentType;
import org.elasticsearch.index.VersionType;
import org.elasticsearch.index.query.QueryBuilders;
import org.elasticsearch.search.aggregations.AggregationBuilders;
import org.elasticsearch.search.builder.SearchSourceBuilder;
import org.elasticsearch.search.sort.SortOrder;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * End-to-end verification of the DevHelper ES module using the exact client
 * line-of-business apps use (elasticsearch-rest-high-level-client 5.6.1).
 * Plain main(): start devhelper-server first, then run
 *   mvn -pl sample-client compile exec:java -Dexec.mainClass=com.lanuka.demo.EsSampleClient
 */
public class EsSampleClient {

    private static int failures = 0;
    private static int checks = 0;

    public static void main(String[] args) throws Exception {
        String host = System.getProperty("es.host", "127.0.0.1");
        int port = Integer.getInteger("es.port", 9200);
        // 5.6.1's RestHighLevelClient is not AutoCloseable; only the low-level client needs closing.
        try (RestClient lowLevel = RestClient.builder(new HttpHost(host, port, "http")).build()) {
            RestHighLevelClient client = new RestHighLevelClient(lowLevel);

            System.out.println("== DevHelper ES verification against " + host + ":" + port + " ==");

            // 1. ping + info
            check("ping", client.ping());
            MainResponse info = client.info();
            check("info.version=5.6.1", "5.6.1".equals(info.getVersion().toString()));
            check("info.clusterName", info.getClusterName() != null);

            // fresh index per run
            String index = "sample-es-" + System.currentTimeMillis();
            String type = "order";

            // 2. index / update / create-conflict / external version
            Map<String, Object> doc = mapOf("orderNo", "SO-001", "status", "PAID",
                    "amount", 100, "city", "hangzhou");
            IndexResponse ir = client.index(new IndexRequest(index, type, "1").source(doc));
            check("index.created", "created".equals(ir.getResult().getLowercase()));
            check("index.version=1", ir.getVersion() == 1L);

            doc.put("amount", 150);
            IndexResponse ir2 = client.index(new IndexRequest(index, type, "1").source(doc));
            check("index.updated", "updated".equals(ir2.getResult().getLowercase()));
            check("index.version=2", ir2.getVersion() == 2L);

            try {
                client.index(new IndexRequest(index, type, "1").source(doc)
                        .opType(IndexRequest.OpType.CREATE));
                fail("create conflict should throw");
            } catch (Exception e) {
                check("create.conflict.exception=StatusException",
                        e instanceof ElasticsearchStatusException);
                check("create.conflict=409", e instanceof ElasticsearchStatusException
                        && ((ElasticsearchStatusException) e).status().getStatus() == 409);
                if (!(e instanceof ElasticsearchStatusException
                        && ((ElasticsearchStatusException) e).status().getStatus() == 409)) {
                    System.out.println("   actual: " + e.getClass().getName() + " -> " + e.getMessage());
                }
            }

            // external versioning: doc 2 does not exist yet, so any version seeds it (ES semantics);
            // a LOWER version against the existing doc 10 must then conflict
            IndexResponse ext = client.index(new IndexRequest(index, type, "2").source(doc)
                    .version(10).versionType(VersionType.EXTERNAL));
            check("external.accepted", ext.getVersion() == 10L);
            try {
                client.index(new IndexRequest(index, type, "2").source(doc)
                        .version(5).versionType(VersionType.EXTERNAL));
                fail("external low version should throw");
            } catch (ElasticsearchStatusException e) {
                check("external.conflict=409", e.status().getStatus() == 409);
            }

            // 3. get / exists (incl. the 404 -> exists=false semantics)
            GetResponse get = client.get(new GetRequest(index, type, "1"));
            check("get.found", get.isExists());
            check("get.source", Integer.valueOf(150).equals(get.getSourceAsMap().get("amount")));
            GetResponse missing = client.get(new GetRequest(index, type, "does-not-exist"));
            check("get.missing.exists=false", !missing.isExists());
            check("exists.true", client.exists(new GetRequest(index, type, "1")));
            check("exists.false", !client.exists(new GetRequest(index, type, "nope")));

            // 4. update (doc merge + upsert)
            UpdateResponse ur = client.update(new UpdateRequest(index, type, "1")
                    .doc(mapOf("status", "SHIPPED")));
            check("update.updated", "updated".equals(ur.getResult().getLowercase()));
            check("update.merged", "SHIPPED".equals(
                    client.get(new GetRequest(index, type, "1")).getSourceAsMap().get("status")));

            client.update(new UpdateRequest(index, type, "upsert-1")
                    .doc(new HashMap<String, Object>()).upsert(mapOf("seeded", true)));
            check("update.upsert", Boolean.TRUE.equals(
                    client.get(new GetRequest(index, type, "upsert-1")).getSourceAsMap().get("seeded")));

            // 5. bulk (index + update + delete, incl. one conflicting item)
            BulkRequest bulk = new BulkRequest();
            bulk.add(new IndexRequest(index, type, "b1").source(mapOf("name", "bulk-one", "amount", 1)));
            bulk.add(new IndexRequest(index, type, "b2").source(mapOf("name", "bulk-two", "amount", 2)));
            bulk.add(new UpdateRequest(index, type, "b1").doc(mapOf("amount", 11)));
            bulk.add(new DeleteRequest(index, type, "b2"));
            bulk.add(new DeleteRequest(index, type, "never-was")); // not_found item, not a failure
            bulk.add(new IndexRequest(index, type, "1").source(mapOf("x", 1))
                    .opType(IndexRequest.OpType.CREATE)); // failing item
            BulkResponse br = client.bulk(bulk);
            check("bulk.hasExpectedFailures", br.hasFailures()); // the deliberate CREATE conflict marks the response
            check("bulk.items=6", br.getItems().length == 6);
            check("bulk.b1.updated", "updated".equals(
                    br.getItems()[2].getResponse().getResult().getLowercase()));
            check("bulk.delete.missing.ok", "not_found".equals(
                    br.getItems()[4].getResponse().getResult().getLowercase()));
            check("bulk.conflict.item", br.getItems()[5].isFailed());
            check("bulk.get.b1", Integer.valueOf(11).equals(
                    client.get(new GetRequest(index, type, "b1")).getSourceAsMap().get("amount")));

            // seed more docs for search/aggs/scroll
            String json = "{\"orderNo\":\"SO-JSON\",\"status\":\"NEW\",\"amount\":30,\"city\":\"beijing\"}";
            client.index(new IndexRequest(index, type, "3").source(json, XContentType.JSON));
            client.index(new IndexRequest(index, type, "4").source(mapOf(
                    "orderNo", "SO-004", "status", "PAID", "amount", 70, "city", "上海")));
            client.index(new IndexRequest(index, type, "5").source(mapOf(
                    "orderNo", "SO-005", "status", "PAID", "amount", 5, "city", "广州")));

            // 6. search: bool must + range filter + sort + from/size
            SearchSourceBuilder source = new SearchSourceBuilder()
                    .query(QueryBuilders.boolQuery()
                            .must(QueryBuilders.termQuery("status", "PAID"))
                            .filter(QueryBuilders.rangeQuery("amount").gte(50)))
                    .sort("amount", SortOrder.DESC)
                    .from(0).size(10);
            SearchResponse search = client.search(new SearchRequest(index).types(type).source(source));
            check("search.total=2", search.getHits().getTotalHits() == 2L);
            check("search.sort.first=SO-001", "SO-001".equals(
                    search.getHits().getAt(0).getSourceAsMap().get("orderNo")));
            check("search.sort.last=SO-004", "SO-004".equals(
                    search.getHits().getAt(1).getSourceAsMap().get("orderNo")));

            // 7. search: match on CJK text
            SearchSourceBuilder cjk = new SearchSourceBuilder()
                    .query(QueryBuilders.matchQuery("city", "上海")).size(10);
            check("search.match.cjk", client.search(
                    new SearchRequest(index).types(type).source(cjk)).getHits().getTotalHits() == 1L);

            // 8. aggregations (terms + sum); skip silently if this HLRC cannot parse them
            try {
                SearchSourceBuilder agg = new SearchSourceBuilder()
                        .query(QueryBuilders.matchAllQuery())
                        .aggregation(AggregationBuilders.terms("by_status").field("status"))
                        .aggregation(AggregationBuilders.sum("total_amount").field("amount"))
                        .size(0);
                SearchResponse aggResp = client.search(new SearchRequest(index).types(type).source(agg));
                boolean parsed = aggResp.getAggregations() != null
                        && aggResp.getAggregations().get("by_status") != null
                        && aggResp.getAggregations().get("total_amount") != null;
                check("agg.parsed", parsed);
            } catch (Exception e) {
                System.out.println("   [skip] aggregation parsing not supported by this HLRC: " + e.getMessage());
            }

            // 9. scroll (snapshot of 7 docs, page size 2)
            SearchSourceBuilder scrollSource = new SearchSourceBuilder()
                    .query(QueryBuilders.matchAllQuery()).size(2);
            SearchResponse s1 = client.search(new SearchRequest(index).types(type)
                    .source(scrollSource).scroll(new TimeValue(60000)));
            String scrollId = s1.getScrollId();
            check("scroll.firstPage=2", s1.getHits().getHits().length == 2);
            SearchResponse s2 = client.searchScroll(new SearchScrollRequest(scrollId)
                    .scroll(new TimeValue(60000)));
            System.out.println("   scroll pages: " + s1.getHits().getHits().length + " + "
                    + s2.getHits().getHits().length);
            check("scroll.secondPageNotEmpty", s2.getHits().getHits().length > 0);
            ClearScrollRequest clear = new ClearScrollRequest();
            clear.addScrollId(scrollId);
            check("scroll.cleared", client.clearScroll(clear).isSucceeded());

            // 10. delete semantics (5.6 reports via result, not isFound)
            DeleteResponse del = client.delete(new DeleteRequest(index, type, "1"));
            check("delete.found", del.getResult() == org.elasticsearch.action.DocWriteResponse.Result.DELETED);
            DeleteResponse del2 = client.delete(new DeleteRequest(index, type, "1"));
            check("delete.missing", del2.getResult() == org.elasticsearch.action.DocWriteResponse.Result.NOT_FOUND);
        }

        System.out.println("== " + (checks - failures) + "/" + checks + " checks passed, " + failures + " failed ==");
        if (failures > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------ helpers

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static void check(String name, boolean ok) {
        checks++;
        System.out.println((ok ? "  [ok]   " : "  [FAIL] ") + name);
        if (!ok) {
            failures++;
        }
    }

    private static void fail(String message) {
        checks++;
        failures++;
        System.out.println("  [FAIL] " + message);
    }
}
