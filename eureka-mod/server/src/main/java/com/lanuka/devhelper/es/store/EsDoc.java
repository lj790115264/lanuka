package com.lanuka.devhelper.es.store;

import java.util.Map;

/** A single stored document: id, mapping type, version and the raw source map. */
public class EsDoc {

    public String id;
    public String type;
    public long version;
    public Map<String, Object> source;

    public EsDoc() {
    }

    public EsDoc(String id, String type, long version, Map<String, Object> source) {
        this.id = id;
        this.type = type;
        this.version = version;
        this.source = source;
    }
}
