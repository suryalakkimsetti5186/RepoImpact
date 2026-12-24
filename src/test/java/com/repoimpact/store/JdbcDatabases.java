package com.repoimpact.store;

import org.h2.jdbcx.JdbcDataSource;

/** Public access to a fresh H2 (MySQL mode) database with schema.sql applied, for tests in other packages. */
public final class JdbcDatabases {

    private JdbcDatabases() {
    }

    public static JdbcDataSource newDatabase() {
        return JdbcLifecycleTest.newDatabase();
    }
}
