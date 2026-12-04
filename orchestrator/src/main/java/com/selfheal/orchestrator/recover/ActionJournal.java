package com.selfheal.orchestrator.recover;

import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.store.RecordStore;
import com.selfheal.orchestrator.store.Records;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Writes every repair step to the {@code action_journal} table <b>before</b> it runs,
 * and marks it done or failed afterwards (rule 6 of the design).
 *
 * <p>If the orchestrator crashes in the middle of a repair, recover/Reconciler finds the
 * unfinished step on the next start and finishes or undoes it (BP-02).
 */
public final class ActionJournal {

    private final RecordStore store;
    private final Clock clock;

    public ActionJournal(RecordStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public long start(String incidentId, ReplicaView replica, String step, Map<String, Object> detail) {
        return store.journalStart(new Records.JournalEntry(0, incidentId, replica.service(), replica.slot(),
                replica.containerId(), step, "STARTED", detail == null ? Map.of() : detail, clock.instant(), null));
    }

    public void done(long id, Map<String, Object> detail) {
        store.journalFinish(id, "DONE", detail == null ? Map.of() : detail, clock.instant());
    }

    public void failed(long id, String error) {
        store.journalFinish(id, "FAILED", Map.of("error", error == null ? "unknown" : error), clock.instant());
    }

    /**
     * Runs one step with journaling around it: STARTED before, DONE after, FAILED if it
     * throws (the exception is passed on).
     */
    public <T> T step(String incidentId, ReplicaView replica, String step, Map<String, Object> detail, Supplier<T> work) {
        long id = start(incidentId, replica, step, detail);
        try {
            T result = work.get();
            Map<String, Object> done = new LinkedHashMap<>();
            if (result != null) {
                done.put("result", String.valueOf(result));
            }
            done(id, done);
            return result;
        } catch (RuntimeException e) {
            failed(id, e.getMessage());
            throw e;
        }
    }

    /** Same as {@link #step(String, ReplicaView, String, Map, Supplier)} for work without a result. */
    public void run(String incidentId, ReplicaView replica, String step, Map<String, Object> detail, Runnable work) {
        step(incidentId, replica, step, detail, () -> {
            work.run();
            return null;
        });
    }
}
