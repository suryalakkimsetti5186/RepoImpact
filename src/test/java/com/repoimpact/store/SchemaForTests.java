package com.repoimpact.store;

import javax.sql.DataSource;

/** Lets tests of other packages load the real schema.sql (twice, to prove it is re-runnable) into an H2 database. */
public final class SchemaForTests {

    private SchemaForTests() {
    }

    public static void apply(DataSource ds) {
        JdbcAnalysisStoreTest.applySchema(ds);
    }
}
