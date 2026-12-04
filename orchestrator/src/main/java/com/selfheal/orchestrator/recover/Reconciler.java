package com.selfheal.orchestrator.recover;

import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.PlatformException;
import com.selfheal.orchestrator.store.RecordStore;
import com.selfheal.orchestrator.store.Records;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs once when the orchestrator starts, before anything else, and makes sure no repair
 * was left half done by a crash (architecture walkthrough 8.7, breakpoint BP-02).
 *
 * <ul>
 *   <li><b>Interrupted replace.</b> A container named {@code <name>-old-<number>} is the
 *       old replica of a replace that did not finish. If the new {@code <name>} is
 *       running, the replace is finished by removing the old one. Otherwise it is undone:
 *       any half-made clone is removed and the old container gets its name back and is
 *       started.</li>
 *   <li><b>Other unfinished steps</b> (taken out of routing, drain, restart) need no undo:
 *       the gateway's list is rebuilt from fresh checks after the warm-up, and a replica
 *       that is still broken is detected again and repaired normally. These steps are
 *       marked ABANDONED in the journal.</li>
 * </ul>
 */
public final class Reconciler {

    private static final Logger LOG = Logger.getLogger(Reconciler.class.getName());

    private final PlatformAdapter platform;
    private final RecordStore store;
    private final String project;
    private final Clock clock;

    public Reconciler(PlatformAdapter platform, RecordStore store, String project, Clock clock) {
        this.platform = platform;
        this.store = store;
        this.project = project;
        this.clock = clock;
    }

    /** @return how many interrupted replaces were finished or undone */
    public int reconcile() {
        List<Records.JournalEntry> open = store.openJournal();
        if (!open.isEmpty()) {
            LOG.info(() -> open.size() + " repair step(s) were unfinished when the orchestrator stopped; checking reality");
        }
        int fixed = 0;
        List<ContainerInfo> containers;
        try {
            containers = platform.listProjectContainers(project);
        } catch (PlatformException e) {
            LOG.warning("Reconciler could not list containers (" + e.getMessage() + "); will rely on detection");
            return 0;
        }
        for (ContainerInfo leftover : containers) {
            if (!ServiceRegistry.isReplaceLeftover(leftover.name())) {
                continue;
            }
            String original = leftover.name().replaceAll("-old-\\d+$", "");
            Optional<ContainerInfo> replacement = containers.stream().filter(c -> c.name().equals(original)).findFirst();
            try {
                if (replacement.isPresent() && replacement.get().running()) {
                    platform.remove(leftover.id());
                    LOG.info(() -> "Finished an interrupted replace of " + original + ": removed the old container");
                } else {
                    if (replacement.isPresent()) {
                        platform.remove(replacement.get().id());
                    }
                    platform.rename(leftover.id(), original);
                    platform.start(leftover.id());
                    LOG.info(() -> "Undid an interrupted replace of " + original + ": the old container is back");
                }
                fixed++;
            } catch (PlatformException e) {
                LOG.log(Level.WARNING, "Could not reconcile " + leftover.name() + ": " + e.getMessage());
            }
        }
        if (!open.isEmpty()) {
            store.abandonOpenJournal("orchestrator restarted; state was read again from Docker", clock.instant());
        }
        return fixed;
    }
}
