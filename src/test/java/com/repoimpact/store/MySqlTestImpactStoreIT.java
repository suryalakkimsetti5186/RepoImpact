/*
 * GENERATED from JdbcTestImpactStoreTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.UUID;

/** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
class MySqlTestImpactStoreIT {

    private static DataSource source() {
        DataSource ds = MySqlTestKit.newDatabase();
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
