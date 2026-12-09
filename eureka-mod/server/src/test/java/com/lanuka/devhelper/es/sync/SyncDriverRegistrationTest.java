package com.lanuka.devhelper.es.sync;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sync module connects with plain DriverManager, so both URL schemes the
 * console accepts must resolve to a registered driver on the server classpath:
 * jdbc:oceanbase: (OceanBase official driver) and jdbc:mysql: (MySQL/OB MySQL tenant).
 */
class SyncDriverRegistrationTest {

    @Test
    void oceanbaseUrlResolvesToRegisteredDriver() throws SQLException {
        assertNotNull(DriverManager.getDriver("jdbc:oceanbase://127.0.0.1:2883/db?useSSL=false"),
                "no driver accepts jdbc:oceanbase: URLs - check the oceanbase-client dependency");
    }

    @Test
    void mysqlUrlResolvesToRegisteredDriver() throws SQLException {
        assertNotNull(DriverManager.getDriver("jdbc:mysql://127.0.0.1:3306/db?useSSL=false"),
                "no driver accepts jdbc:mysql: URLs - check the mysql-connector-j dependency");
    }

    @Test
    void oracleUrlResolvesToRegisteredDriver() throws SQLException {
        assertNotNull(DriverManager.getDriver("jdbc:oracle:thin:@127.0.0.1:1521/service"),
                "no driver accepts jdbc:oracle: URLs - check the ojdbc8 dependency");
    }

    @Test
    void nonJdbcUrlStillRejected() {
        Throwable thrown = null;
        try {
            DriverManager.getDriver("jdbc:postgresql://127.0.0.1:5432/db");
        } catch (SQLException e) {
            thrown = e;
        }
        assertTrue(thrown != null, "unexpected postgres driver on the classpath");
    }
}
