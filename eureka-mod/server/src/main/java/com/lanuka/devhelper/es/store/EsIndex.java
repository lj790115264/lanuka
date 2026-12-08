package com.lanuka.devhelper.es.store;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One index: raw settings/mappings blobs plus its documents (insertion ordered,
 * which is what "?sort=_doc" and stable pagination rely on).
 */
public class EsIndex {

    public String name;
    public long createdAt = System.currentTimeMillis();
    /** As provided by the client; may hold the ES "index" namespace or flat keys. */
    public Map<String, Object> settings = new LinkedHashMap<>();
    /** Mappings keyed by type (5.6 style: {type: {properties: {...}}}). */
    public Map<String, Object> mappings = new LinkedHashMap<>();
    public final Map<String, EsDoc> docs = new LinkedHashMap<>();

    public EsIndex() {
    }

    public EsIndex(String name) {
        this.name = name;
    }
}
