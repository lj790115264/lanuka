package com.lanuka.devhelper.es.sync;

/** A saved JDBC datasource (OceanBase / MySQL / any driver on the server classpath). */
public class EsSyncDatasource {

    public String id;
    /** UI label: oceanbase | mysql | custom. Derived from the URL when absent. */
    public String type = "";
    public String name;
    public String jdbcUrl;
    public String username;
    /** Plaintext on purpose: local debugging fixture, never leaves the machine. */
    public String password;
    public long createdAt = System.currentTimeMillis();

    public EsSyncDatasource() {
    }

    public EsSyncDatasource(String id, String type, String name, String jdbcUrl, String username, String password) {
        this.id = id;
        this.type = type;
        this.name = name;
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
    }

    /** Falls back to URL-prefix detection for records saved before the type field existed. */
    public String effectiveType() {
        if (type != null && !type.isEmpty()) {
            return type;
        }
        String url = jdbcUrl == null ? "" : jdbcUrl.toLowerCase();
        if (url.startsWith("jdbc:oceanbase:")) {
            return "oceanbase";
        }
        if (url.startsWith("jdbc:mysql:")) {
            return "mysql";
        }
        return "custom";
    }
}
