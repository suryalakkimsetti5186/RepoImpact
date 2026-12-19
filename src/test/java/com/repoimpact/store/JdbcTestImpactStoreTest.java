package com.repoimpact.store;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.UUID;

/**
 * The shared test impact store behaviour against the real {@code schema.sql} and JDBC code on H2 in MySQL
 * mode, including the foreign keys to the Phase 4 run. Strong evidence for MySQL, but not a MySQL run.
 */
class JdbcTestImpactStoreTest {

    private static DataSource source() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcAnalysisStoreTest.applySchema(ds);
        return ds;
    }

    @Test
    void completedResultsRoundTrip() {
        DataSource ds = source();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestImpactStore store = new JdbcTestImpactStore(ds);
        TiaStoreContract.completedResultsRoundTrip(runs, store);
    }

    @Test
    void inheritedAndDisabledTestsKeepTheirDetails() {
        DataSource ds = source();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestImpactStore store = new JdbcTestImpactStore(ds);
        TiaStoreContract.inheritedAndDisabledTestsKeepTheirDetails(runs, store);
    }

    @Test
    void recomputingReplacesEveryRowWithoutDuplicates() {
        DataSource ds = source();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestImpactStore store = new JdbcTestImpactStore(ds);
        TiaStoreContract.recomputingReplacesEveryRowWithoutDuplicates(runs, store);
    }

    @Test
    void failureIsRecordedAndEarlierResultsSurviveUntilReplaced() {
        DataSource ds = source();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestImpactStore store = new JdbcTestImpactStore(ds);
        TiaStoreContract.failureIsRecordedAndEarlierResultsSurviveUntilReplaced(runs, store);
    }

    @Test
    void failureWithoutAnEarlierRunCreatesTheState() {
        DataSource ds = source();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestImpactStore store = new JdbcTestImpactStore(ds);
        TiaStoreContract.failureWithoutAnEarlierRunCreatesTheState(runs, store);
    }

    @Test
    void resultsBelongToTheirOwnAnalysis() {
        DataSource ds = source();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestImpactStore store = new JdbcTestImpactStore(ds);
        TiaStoreContract.resultsBelongToTheirOwnAnalysis(runs, store);
    }

    @Test
    void anEmptyReportIsStoredAsCompleted() {
        DataSource ds = source();
        JdbcAnalysisStore runs = new JdbcAnalysisStore(ds);
        JdbcTestImpactStore store = new JdbcTestImpactStore(ds);
        TiaStoreContract.anEmptyReportIsStoredAsCompleted(runs, store);
    }

    @Test
    void unknownAnalysesAreEmpty() {
        TiaStoreContract.unknownAnalysesAreEmpty(new JdbcTestImpactStore(source()));
    }
}
