package com.selfheal.orchestrator.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the records store against a real PostgreSQL 16 started in Docker, with the
 * project's own schema file. Skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class PostgresRecordStoreIT {

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16.4")
            .withDatabaseName("selfheal").withUsername("selfheal").withPassword("selfheal")
            .withCopyFileToContainer(MountableFile.forHostPath("../database/postgres/records/01_schema.sql"),
                    "/docker-entrypoint-initdb.d/01_schema.sql");

    private PostgresRecordStore store;

    @BeforeEach
    void open() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(DB.getJdbcUrl());
        ds.setUser(DB.getUsername());
        ds.setPassword(DB.getPassword());
        store = new PostgresRecordStore(ds, new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE));
    }

    @AfterEach
    void close() {
        store.close();
    }

    @Test
    void decisionsJournalAndEstimatesRoundTrip() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        long id = store.saveDecision(new Records.Decision(0, "inc-1", 1, "payment", "selfheal-payment-1", "abc",
                "NO_ANSWER", "no answer", List.of(Map.of("action", "REROUTE", "total", 18.5)), "REROUTE", 18.5,
                "PENDING", "", now, now, null, null));
        assertTrue(id > 0);
        store.finishDecision(id, "SUCCEEDED", "healthy again", now, 4200L);

        long step = store.journalStart(new Records.JournalEntry(0, "inc-1", "payment", "selfheal-payment-1", "abc",
                "RESTART", "STARTED", Map.of(), now, null));
        assertEquals(1, store.openJournal().size());
        store.journalFinish(step, "DONE", Map.of("ok", true), now);

        store.saveEstimate(new EstimateStore.Row("payment", "RESTART", 19.0, 0.9, 0));
        store.saveAlert(Alert.of(Alert.Level.WARNING, "REPLICA_FAILED", "payment", "selfheal-payment-1", "t", "m", now),
                "DASHBOARD", "SENT");
        store.savePreflight("payment", List.of(PreflightFinding.warning("payment", "PF-NO-MEMORY-LIMIT", "no limit")), now);
        Thread.sleep(500);   // queued writes run on the writer thread

        assertEquals(0, store.openJournal().size());
        assertEquals("SUCCEEDED", store.recentDecisions("payment", 5).get(0).outcome());
        assertEquals(18.5, ((Number) store.recentDecisions(null, 5).get(0).options().get(0).get("total")).doubleValue(), 0.001);
        assertEquals(1, store.loadEstimates().size());
        assertEquals(1, store.recentAlerts(5).size());
        assertEquals(1, store.openPreflight().size());

        store.savePreflight("payment", List.of(), now);
        Thread.sleep(300);
        assertEquals(0, store.openPreflight().size(), "a fixed finding disappears");
        assertTrue(store.available());
    }
}
