package com.lanuka.devhelper.es.http;

import com.lanuka.devhelper.config.DevHelperProperties;
import com.lanuka.devhelper.es.EsException;
import com.lanuka.devhelper.es.EsJson;
import com.lanuka.devhelper.es.query.QueryEngine;
import com.lanuka.devhelper.es.query.SearchService;
import com.lanuka.devhelper.es.store.EsDoc;
import com.lanuka.devhelper.es.store.EsIndex;
import com.lanuka.devhelper.es.store.EsStore;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The whole ES 5.6 REST surface the high-level client (plus curl debugging)
 * uses: main/health, index & mapping & settings management, document CRUD,
 * _update, _bulk (NDJSON), _search with scroll, _count and _refresh/_flush.
 * Everything else answers ES's plain "no handler found" error.
 *
 * Stateless (all fields final), so a single instance is shared across
 * connections via @Sharable.
 */
@io.netty.channel.ChannelHandler.Sharable
public class EsHttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {

    private static final Logger log = LoggerFactory.getLogger(EsHttpHandler.class);

    private final EsStore store;
    private final SearchService searchService;
    private final ScrollRegistry scrolls;
    private final DevHelperProperties.Es cfg;

    public EsHttpHandler(EsStore store, SearchService searchService, ScrollRegistry scrolls,
                         DevHelperProperties.Es cfg) {
        this.store = store;
        this.searchService = searchService;
        this.scrolls = scrolls;
        this.cfg = cfg;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        QueryStringDecoder decoder = new QueryStringDecoder(request.uri());
        String method = request.method().name();
        String path = decoder.path();
        Map<String, List<String>> params = decoder.parameters();
        byte[] raw = new byte[request.content().readableBytes()];
        request.content().readBytes(raw);

        FullHttpResponse response;
        try {
            List<String> segs = segments(path);
            log.info("[ES] request: method={} path={} segments={} bodyLen={}", method, path, segs, raw.length);
            Resp resp = route(method, path, segs, params, raw);
            response = render(method, resp);
        } catch (EsException e) {
            response = render(method, new Resp(e.getStatus(), errorBody(e)));
        } catch (Exception e) {
            log.error("[ES] failed to handle {} {}: {}", method, path, e.getMessage(), e);
            response = render(method, new Resp(500, errorBody(
                    new EsException(500, "illegal_state_exception", String.valueOf(e.getMessage())))));
        }
        boolean keepAlive = HttpUtil.isKeepAlive(request);
        if (keepAlive) {
            response.headers().set("Connection", "keep-alive");
            ctx.writeAndFlush(response);
        } else {
            response.headers().set("Connection", "close");
            ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
        }
    }

    // ------------------------------------------------------------ routing

    private Resp route(String method, String path, List<String> segs,
                       Map<String, List<String>> params, byte[] raw) {
        if (segs.isEmpty()) {
            if (method.equals("GET")) {
                return main();
            }
            if (method.equals("HEAD")) {
                // client.ping() probes with HEAD /
                return Resp.empty(HttpResponseStatus.OK.code());
            }
            throw new EsException(405, "illegal_argument_exception", "method not allowed on /");
        }
        String first = segs.get(0);
        if (first.startsWith("_")) {
            switch (first) {
                case "_bulk":
                    return bulk(method, params, raw, null, null);
                case "_search":
                    if (segs.size() >= 2 && segs.get(1).equals("scroll")) {
                        // 5.6.1 HLRC sends GET with a body; curl users typically POST
                        if (method.equals("POST") || method.equals("GET")) {
                            return scrollNext(params, raw);
                        }
                        if (method.equals("DELETE")) {
                            return clearScroll(raw, segs.size() >= 3 && segs.get(2).equals("_all"));
                        }
                        throw new EsException(405, "illegal_argument_exception",
                                "method not allowed on /_search/scroll");
                    }
                    return search(method, params, raw, null, null);
                case "_count":
                    return count(method, params, raw, null, null);
                case "_refresh":
                case "_flush":
                    if (method.equals("POST")) {
                        return ok();
                    }
                    break;
                case "_cluster":
                    if (segs.size() >= 2 && segs.get(1).equals("health") && method.equals("GET")) {
                        return health(segs.size() >= 3 ? segs.get(2) : null);
                    }
                    break;
                default:
                    break;
            }
            throw noHandler(method, path);
        }

        String index = first;
        if (segs.size() == 1) {
            switch (method) {
                case "PUT":
                    return createIndex(raw, index);
                case "HEAD":
                    return store.hasIndex(index) ? Resp.empty(HttpResponseStatus.OK.code())
                            : Resp.empty(HttpResponseStatus.NOT_FOUND.code());
                case "DELETE":
                    return deleteIndex(index);
                case "GET":
                    return indexInfo(index);
                default:
                    throw noHandler(method, path);
            }
        }

        String second = segs.get(1);
        switch (second) {
            case "_mapping":
                return mapping(method, raw, index, null);
            case "_settings":
                return settings(method, raw, index);
            case "_search":
                return search(method, params, raw, index, null);
            case "_count":
                return count(method, params, raw, index, null);
            case "_bulk":
                return bulk(method, params, raw, index, null);
            case "_refresh":
            case "_flush":
                if (method.equals("POST")) {
                    return ok();
                }
                break;
            default:
                break;
        }

        String type = second;
        if (segs.size() == 2) {
            if (method.equals("POST")) {
                return indexDoc(params, raw, index, type, null);
            }
            throw noHandler(method, path);
        }

        String third = segs.get(2);
        switch (third) {
            case "_mapping":
                return mapping(method, raw, index, type);
            case "_search":
                return search(method, params, raw, index, type);
            case "_count":
                return count(method, params, raw, index, type);
            case "_bulk":
                return bulk(method, params, raw, index, type);
            default:
                break;
        }

        String id = third;
        if (segs.size() == 3) {
            switch (method) {
                case "PUT":
                case "POST":
                    return indexDoc(params, raw, index, type, id);
                case "GET":
                    return getDoc(index, type, id);
                case "HEAD":
                    return docExists(index, type, id);
                case "DELETE":
                    return deleteDoc(index, type, id);
                default:
                    throw noHandler(method, path);
            }
        }
        if (segs.size() == 4 && segs.get(3).equals("_update") && method.equals("POST")) {
            return updateDoc(raw, index, type, id);
        }
        if (segs.size() == 4 && segs.get(3).equals("_create") && (method.equals("PUT") || method.equals("POST"))) {
            // 5.6.1 HLRC creates documents via PUT /{index}/{type}/{id}/_create
            Map<String, Object> source = jsonMapOrEmpty(raw);
            EsStore.DocResult result = store.indexDoc(index, type, id, source, true, null);
            return new Resp(result.created ? 201 : 200, docResultBody(result.index, result.type, result.id,
                    result.version, result.created ? "created" : "updated"));
        }
        throw noHandler(method, path);
    }

    // ------------------------------------------------------------ main / health

    private Resp main() {
        Map<String, Object> version = new LinkedHashMap<>();
        version.put("number", "5.6.1");
        version.put("build_hash", "devhelper");
        version.put("build_date", "2017-09-18T00:00:00.000Z");
        version.put("build_snapshot", false);
        version.put("lucene_version", "6.6.1");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "devhelper-node");
        body.put("cluster_name", cfg.getClusterName());
        body.put("cluster_uuid", "devhelper-es-00000000");
        body.put("tagline", "You Know, for Search");
        body.put("version", version);
        return new Resp(200, body);
    }

    private Resp health(String indexName) {
        long activeShards = indexName == null ? store.indices().size() : (store.hasIndex(indexName) ? 1 : 0);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("cluster_name", cfg.getClusterName());
        body.put("status", "green");
        body.put("timed_out", false);
        body.put("number_of_nodes", 1);
        body.put("number_of_data_nodes", 1);
        body.put("active_primary_shards", activeShards);
        body.put("active_shards", activeShards);
        body.put("relocating_shards", 0);
        body.put("initializing_shards", 0);
        body.put("unassigned_shards", 0);
        body.put("delayed_unassigned_shards", 0);
        body.put("number_of_pending_tasks", 0);
        body.put("number_of_in_flight_fetch", 0);
        body.put("task_max_waiting_in_queue_millis", 0);
        body.put("active_shards_percent_as_number", 100.0);
        if (indexName != null && !store.hasIndex(indexName)) {
            throw EsException.indexNotFound(indexName);
        }
        return new Resp(200, body);
    }

    // ------------------------------------------------------------ index management

    private Resp createIndex(byte[] raw, String index) {
        Map<String, Object> body = jsonMapOrEmpty(raw);
        Map<String, Object> settings = QueryEngine.asMap(body.get("settings"));
        Map<String, Object> mappings = QueryEngine.asMap(body.get("mappings"));
        store.createIndex(index, settings, mappings, false);
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("acknowledged", true);
        ack.put("shards_acknowledged", true);
        return new Resp(200, ack);
    }

    private Resp deleteIndex(String index) {
        if (!store.deleteIndex(index)) {
            throw EsException.indexNotFound(index);
        }
        return ack();
    }

    private Resp indexInfo(String index) {
        EsIndex idx = store.requireIndex(index);
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("aliases", new LinkedHashMap<>());
        inner.put("mappings", idx.mappings);
        inner.put("settings", settingsForDisplay(idx));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(index, inner);
        return new Resp(200, body);
    }

    private Map<String, Object> settingsForDisplay(EsIndex idx) {
        Map<String, Object> inner = new LinkedHashMap<>();
        Map<String, Object> stored = idx.settings;
        Object namespace = stored.get("index");
        if (namespace instanceof Map) {
            inner.putAll(QueryEngine.asMap(namespace));
        } else {
            inner.putAll(stored);
        }
        if (!inner.containsKey("creation_date")) {
            inner.put("creation_date", String.valueOf(idx.createdAt));
        }
        if (!inner.containsKey("provided_name")) {
            inner.put("provided_name", idx.name);
        }
        if (!inner.containsKey("uuid")) {
            inner.put("uuid", "dev-" + Integer.toHexString(idx.name.hashCode()));
        }
        if (!inner.containsKey("version")) {
            Map<String, Object> version = new LinkedHashMap<>();
            version.put("created", "5060199");
            inner.put("version", version);
        }
        return inner;
    }

    private Resp mapping(String method, byte[] raw, String index, String type) {
        if (method.equals("PUT") || method.equals("POST")) {
            EsIndex idx = store.requireIndex(index);
            Map<String, Object> body = jsonMapOrEmpty(raw);
            if (body.containsKey("properties") || body.isEmpty()) {
                // lenient: {"properties": ...} without the type key -> key by URL type
                String key = type != null ? type : "_doc";
                Map<String, Object> existing = QueryEngine.asMap(idx.mappings.get(key));
                Map<String, Object> merged = existing == null ? new LinkedHashMap<>() : existing;
                merged.putAll(body);
                idx.mappings.put(key, merged);
            } else {
                for (Map.Entry<String, Object> entry : body.entrySet()) {
                    Map<String, Object> mapping = QueryEngine.asMap(entry.getValue());
                    if (mapping == null) {
                        throw new EsException(400, "parsing_exception",
                                "invalid mapping body for type [" + entry.getKey() + "]");
                    }
                    Map<String, Object> existing = QueryEngine.asMap(idx.mappings.get(entry.getKey()));
                    Map<String, Object> merged = existing == null ? new LinkedHashMap<>() : existing;
                    merged.putAll(mapping);
                    idx.mappings.put(entry.getKey(), merged);
                }
            }
            store.persistIndices(java.util.Collections.singletonList(index));
            return ack();
        }
        if (method.equals("GET")) {
            EsIndex idx = store.requireIndex(index);
            Map<String, Object> inner = new LinkedHashMap<>();
            inner.put("mappings", idx.mappings);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put(index, inner);
            return new Resp(200, body);
        }
        throw noHandler(method, "/" + index + "/_mapping");
    }

    private Resp settings(String method, byte[] raw, String index) {
        EsIndex idx = store.requireIndex(index);
        if (method.equals("GET")) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put(index, settingsForDisplay(idx));
            return new Resp(200, body);
        }
        if (method.equals("PUT")) {
            Map<String, Object> body = jsonMapOrEmpty(raw);
            Map<String, Object> incoming = body;
            Object namespace = body.get("index");
            if (namespace instanceof Map) {
                incoming = QueryEngine.asMap(namespace);
            }
            Object existingNamespace = idx.settings.get("index");
            if (existingNamespace instanceof Map) {
                QueryEngine.asMap(existingNamespace).putAll(incoming);
            } else {
                idx.settings.putAll(incoming);
            }
            store.persistIndices(java.util.Collections.singletonList(index));
            return ack();
        }
        throw noHandler(method, "/" + index + "/_settings");
    }

    // ------------------------------------------------------------ document CRUD

    private Resp indexDoc(Map<String, List<String>> params, byte[] raw, String index, String type, String id) {
        Map<String, Object> source = jsonMapOrEmpty(raw);
        boolean createOnly = "create".equals(param(params, "op_type"));
        Long externalVersion = null;
        String versionParam = param(params, "version");
        if (versionParam != null) {
            String versionType = param(params, "version_type");
            if (versionType != null && versionType.startsWith("external")) {
                try {
                    externalVersion = Long.parseLong(versionParam);
                } catch (NumberFormatException e) {
                    throw new EsException(400, "illegal_argument_exception",
                            "illegal version value [" + versionParam + "]");
                }
            }
        }
        String docId = id != null ? id : EsStore.newDocId();
        EsStore.DocResult result = store.indexDoc(index, type, docId, source, createOnly, externalVersion);
        return new Resp(result.created ? 201 : 200, docResultBody(result.index, result.type, result.id,
                result.version, result.created ? "created" : "updated"));
    }

    private Resp getDoc(String index, String type, String id) {
        EsDoc doc = store.getDoc(index, type, id);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("_index", index);
        body.put("_type", type);
        body.put("_id", id);
        if (doc == null) {
            body.put("found", false);
            return new Resp(404, body);
        }
        body.put("_version", doc.version);
        body.put("found", true);
        body.put("_source", doc.source);
        return new Resp(200, body);
    }

    private Resp docExists(String index, String type, String id) {
        EsDoc doc = store.getDoc(index, type, id);
        return Resp.empty(doc != null ? HttpResponseStatus.OK.code() : HttpResponseStatus.NOT_FOUND.code());
    }

    private Resp deleteDoc(String index, String type, String id) {
        EsStore.DeleteResult result = store.deleteDoc(index, type, id);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("found", result.found);
        body.put("_index", index);
        body.put("_type", type);
        body.put("_id", id);
        if (!result.found) {
            // exact shape DeleteResponse.fromXContent expects on a 404
            body.put("_version", -3);
            body.put("result", "not_found");
            body.put("_shards", shards());
            return new Resp(404, body);
        }
        body.put("_version", result.version);
        body.put("result", "deleted");
        body.put("_shards", shards());
        return new Resp(200, body);
    }

    @SuppressWarnings("unchecked")
    private Resp updateDoc(byte[] raw, String index, String type, String id) {
        Map<String, Object> body = jsonMapOrEmpty(raw);
        if (body.containsKey("script")) {
            throw new EsException(400, "illegal_argument_exception",
                    "scripted updates are not supported by devhelper-es (use doc / upsert)");
        }
        Map<String, Object> doc = QueryEngine.asMap(body.get("doc"));
        Map<String, Object> upsert = QueryEngine.asMap(body.get("upsert"));
        boolean docAsUpsert = Boolean.TRUE.equals(body.get("doc_as_upsert"));
        if (doc == null && upsert == null && !docAsUpsert) {
            throw new EsException(400, "parsing_exception",
                    "update source must contain doc / upsert / doc_as_upsert");
        }
        EsStore.UpdateResult result = store.updateDoc(index, type, id, doc, upsert, docAsUpsert);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("_index", result.index);
        json.put("_type", result.type);
        json.put("_id", result.id);
        json.put("_version", result.version);
        json.put("result", result.result);
        json.put("_shards", shards());
        return new Resp(200, json);
    }

    private Map<String, Object> docResultBody(String index, String type, String id, long version, String result) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("_index", index);
        json.put("_type", type);
        json.put("_id", id);
        json.put("_version", version);
        json.put("result", result);
        json.put("_shards", shards());
        json.put("created", "created".equals(result));
        return json;
    }

    // ------------------------------------------------------------ bulk

    private Resp bulk(String method, Map<String, List<String>> params, byte[] raw,
                      String defaultIndex, String defaultType) {
        if (!method.equals("POST")) {
            throw noHandler(method, "/_bulk");
        }
        long start = System.currentTimeMillis();
        List<BulkParser.BulkAction> actions = BulkParser.parse(raw, defaultIndex, defaultType);
        List<Map<String, Object>> items = new ArrayList<>();
        boolean errors = false;
        Set<String> touched = new HashSet<>();
        for (BulkParser.BulkAction action : actions) {
            Map<String, Object> inner = new LinkedHashMap<>();
            try {
                switch (action.op) {
                    case INDEX:
                    case CREATE: {
                        EsStore.DocResult r = store.applyIndex(action.index, action.type, action.id,
                                action.source, action.op == BulkParser.Op.CREATE, action.externalVersion);
                        touched.add(r.index);
                        inner.put("_index", r.index);
                        inner.put("_type", r.type);
                        inner.put("_id", r.id);
                        inner.put("_version", r.version);
                        inner.put("result", r.created ? "created" : "updated");
                        inner.put("_shards", shards());
                        inner.put("status", r.created ? 201 : 200);
                        break;
                    }
                    case DELETE: {
                        EsStore.DeleteResult r = store.applyDelete(action.index, action.type, action.id);
                        if (r.found) {
                            touched.add(r.index);
                        }
                        inner.put("_index", r.index);
                        inner.put("_type", r.type);
                        inner.put("_id", r.id);
                        inner.put("_version", r.version);
                        inner.put("result", r.found ? "deleted" : "not_found");
                        inner.put("_shards", shards());
                        inner.put("status", r.found ? 200 : 404);
                        break;
                    }
                    case UPDATE: {
                        EsStore.UpdateResult r = store.applyUpdate(action.index, action.type, action.id,
                                action.doc, action.upsert, action.docAsUpsert);
                        touched.add(r.index);
                        inner.put("_index", r.index);
                        inner.put("_type", r.type);
                        inner.put("_id", r.id);
                        inner.put("_version", r.version);
                        inner.put("result", r.result);
                        inner.put("_shards", shards());
                        inner.put("status", 200);
                        break;
                    }
                    default:
                        throw new EsException(400, "illegal_argument_exception", "unsupported bulk op");
                }
            } catch (EsException e) {
                errors = true;
                if (action.index != null) {
                    inner.put("_index", action.index);
                }
                if (action.type != null) {
                    inner.put("_type", action.type);
                }
                if (action.id != null) {
                    inner.put("_id", action.id);
                }
                inner.put("status", e.getStatus());
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("type", e.getType());
                error.put("reason", e.getReason());
                inner.put("error", error);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put(action.opName, inner);
            items.add(item);
        }
        store.persistIndices(touched);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("took", System.currentTimeMillis() - start);
        body.put("errors", errors);
        body.put("items", items);
        return new Resp(200, body);
    }

    // ------------------------------------------------------------ search / count / scroll

    private Resp search(String method, Map<String, List<String>> params, byte[] raw,
                        String indexExpr, String type) {
        if (!method.equals("GET") && !method.equals("POST")) {
            throw noHandler(method, "/_search");
        }
        Map<String, Object> body = jsonMapOrEmpty(raw);
        applyParamOverrides(params, body);

        List<EsIndex> indices = searchService.resolveIndices(indexExpr);
        boolean typedKeys = "true".equals(param(params, "typed_keys"));
        String scrollParam = param(params, "scroll");
        if (scrollParam != null) {
            SearchService.Outcome outcome = searchService.compute(indices, type, body, typedKeys);
            int pageSize = outcome.size;
            List<Map<String, Object>> allHits = new ArrayList<>();
            for (QueryEngine.ScoredHit hit : outcome.hits) {
                allHits.add(searchService.renderHit(hit, body));
            }
            double maxScore = 0;
            for (QueryEngine.ScoredHit hit : outcome.hits) {
                maxScore = Math.max(maxScore, hit.score);
            }
            long ttl = ScrollRegistry.parseTtl(scrollParam, cfg.getScrollTtlSeconds() * 1000L);
            String scrollId = scrolls.register(allHits, outcome.hits.size(),
                    outcome.hits.isEmpty() || outcome.sorted ? null : maxScore, pageSize, ttl);
            int end = Math.min(allHits.size(), pageSize);
            return new Resp(200, searchService.envelope(outcome,
                    new ArrayList<>(allHits.subList(0, end)), outcome.hits.size(),
                    outcome.hits.isEmpty() || outcome.sorted ? null : maxScore, scrollId));
        }
        SearchService.Outcome outcome = searchService.compute(indices, type, body, typedKeys);
        return new Resp(200, searchService.render(outcome));
    }

    private Resp scrollNext(Map<String, List<String>> params, byte[] raw) {
        Map<String, Object> body = jsonMapOrEmpty(raw);
        String scrollId = str(body.get("scroll_id"), param(params, "scroll_id"));
        if (scrollId == null || scrollId.isEmpty()) {
            throw new EsException(400, "search_phase_execution_exception", "scroll_id is required");
        }
        long ttl = ScrollRegistry.parseTtl(
                str(body.get("scroll"), param(params, "scroll")), cfg.getScrollTtlSeconds() * 1000L);
        ScrollRegistry.Page page = scrolls.next(scrollId, ttl);
        if (page == null) {
            throw new EsException(400, "search_phase_execution_exception",
                    "scroll id is expired or unknown (contexts live in memory only)");
        }
        Map<String, Object> empty = new LinkedHashMap<>();
        SearchService.Outcome outcome = new SearchService.Outcome();
        outcome.body = empty;
        return new Resp(200, searchService.envelope(outcome, page.hits, page.total, page.maxScore, scrollId));
    }

    private Resp clearScroll(byte[] raw, boolean all) {
        int freed = 0;
        if (all) {
            freed = scrolls.clearAll();
        } else {
            Map<String, Object> body = jsonMapOrEmpty(raw);
            Object one = body.get("scroll_id");
            if (one != null) {
                freed = scrolls.clear(str(one, null)) ? 1 : 0;
            } else {
                for (Object id : QueryEngine.asList(body.get("scroll_ids"))) {
                    if (scrolls.clear(str(id, null))) {
                        freed++;
                    }
                }
            }
        }
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("succeeded", true);
        ack.put("num_freed", freed);
        return new Resp(200, ack);
    }

    private Resp count(String method, Map<String, List<String>> params, byte[] raw,
                       String indexExpr, String type) {
        if (!method.equals("GET") && !method.equals("POST")) {
            throw noHandler(method, "/_count");
        }
        Map<String, Object> body = jsonMapOrEmpty(raw);
        applyParamOverrides(params, body);
        List<EsIndex> indices = searchService.resolveIndices(indexExpr);
        long total = searchService.count(indices, type, body);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", total);
        result.put("_shards", shards());
        return new Resp(200, result);
    }

    /** ?from/?size/?q complement the request body (body wins). */
    private void applyParamOverrides(Map<String, List<String>> params, Map<String, Object> body) {
        String size = param(params, "size");
        if (size != null && !body.containsKey("size")) {
            body.put("size", size);
        }
        String from = param(params, "from");
        if (from != null && !body.containsKey("from")) {
            body.put("from", from);
        }
        String q = param(params, "q");
        if (q != null && !body.containsKey("query")) {
            Map<String, Object> qs = new LinkedHashMap<>();
            qs.put("query", q);
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("query_string", qs);
            body.put("query", wrapper);
        }
    }

    // ------------------------------------------------------------ response plumbing

    private static final class Resp {
        final int status;
        final Object body;

        Resp(int status, Object body) {
            this.status = status;
            this.body = body;
        }

        static Resp empty(int status) {
            return new Resp(status, null);
        }
    }

    private FullHttpResponse render(String method, Resp resp) {
        boolean head = "HEAD".equals(method);
        byte[] content = resp.body == null ? new byte[0]
                : EsJson.valueToBytes(resp.body);
        FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1,
                HttpResponseStatus.valueOf(resp.status),
                head ? Unpooled.EMPTY_BUFFER : Unpooled.wrappedBuffer(content));
        response.headers()
                .set("Content-Type", "application/json; charset=UTF-8")
                .setInt("Content-Length", head ? 0 : content.length);
        return response;
    }

    private Map<String, Object> errorBody(EsException e) {
        Map<String, Object> cause = new LinkedHashMap<>();
        cause.put("type", e.getType());
        cause.put("reason", e.getReason());
        if (e.getIndex() != null) {
            cause.put("index", e.getIndex());
            cause.put("index_uuid", "_na_");
        }
        List<Map<String, Object>> rootCauses = new ArrayList<>();
        rootCauses.add(cause);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("root_cause", rootCauses);
        error.put("type", e.getType());
        error.put("reason", e.getReason());
        if (e.getIndex() != null) {
            error.put("index", e.getIndex());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        body.put("status", e.getStatus());
        return body;
    }

    private static Map<String, Object> shards() {
        Map<String, Object> shards = new LinkedHashMap<>();
        shards.put("total", 1);
        shards.put("successful", 1);
        shards.put("failed", 0);
        return shards;
    }

    private static Resp ack() {
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("acknowledged", true);
        return new Resp(200, ack);
    }

    private static Resp ok() {
        Map<String, Object> ack = new LinkedHashMap<>();
        ack.put("_shards", shards());
        return new Resp(200, ack);
    }

    private static EsException noHandler(String method, String path) {
        return new EsException(400, "illegal_argument_exception",
                "no handler found for uri [" + path + "] and method [" + method + "]");
    }

    private static List<String> segments(String path) {
        List<String> segs = new ArrayList<>();
        for (String seg : path.split("/")) {
            if (!seg.isEmpty()) {
                segs.add(seg);
            }
        }
        return segs;
    }

    private static Map<String, Object> jsonMapOrEmpty(byte[] raw) {
        String text = new String(raw, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> map = EsJson.MAPPER.readValue(text, Map.class);
            return map == null ? new LinkedHashMap<>() : map;
        } catch (Exception e) {
            throw new EsException(400, "parsing_exception", "request body is not valid JSON: " + e.getMessage());
        }
    }

    private static String param(Map<String, List<String>> params, String name) {
        List<String> values = params.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static String str(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }
}
