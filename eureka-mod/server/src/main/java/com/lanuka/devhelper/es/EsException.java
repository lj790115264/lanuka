package com.lanuka.devhelper.es;

/**
 * ES-style failure carrying the HTTP status plus the error type/reason that the
 * REST layer renders into the standard error body:
 * {"error":{"root_cause":[{type,reason}],"type":...,"reason":...},"status":...}
 */
public class EsException extends RuntimeException {

    private final int status;
    private final String type;
    private final String reason;
    /** Extra root-cause fields, e.g. the offending index name for index_not_found. */
    private final String index;

    public EsException(int status, String type, String reason) {
        this(status, type, reason, null);
    }

    public EsException(int status, String type, String reason, String index) {
        super(reason);
        this.status = status;
        this.type = type;
        this.reason = reason;
        this.index = index;
    }

    /** 404 index_not_found_exception, the shape clients branch on. */
    public static EsException indexNotFound(String index) {
        return new EsException(404, "index_not_found_exception", "no such index", index);
    }

    public int getStatus() {
        return status;
    }

    public String getType() {
        return type;
    }

    public String getReason() {
        return reason;
    }

    public String getIndex() {
        return index;
    }
}
