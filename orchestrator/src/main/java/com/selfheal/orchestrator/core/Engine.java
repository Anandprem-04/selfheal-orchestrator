package com.selfheal.orchestrator.core;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.detect.CrashLoopGuard;
import com.selfheal.orchestrator.detect.FailureDetector;
import com.selfheal.orchestrator.detect.SharedFailureBrake;
import com.selfheal.orchestrator.detect.TrendWatcher;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ContainerStats;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.PlatformEvent;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.model.ServiceGroup;
import com.selfheal.orchestrator.model.ServiceSpec;
import com.selfheal.orchestrator.model.ServiceView;
import com.selfheal.orchestrator.monitor.HealthCheckScheduler;
import com.selfheal.orchestrator.monitor.HealthState;
import com.selfheal.orchestrator.monitor.MetricsReceiver;
import com.selfheal.orchestrator.monitor.StatsCollector;
import com.selfheal.orchestrator.monitor.check.CheckTarget;
import com.selfheal.orchestrator.notify.AlertService;
import com.selfheal.orchestrator.notify.EmailNotifier;
import com.selfheal.orchestrator.platform.ActionMarkers;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.PlatformException;
import com.selfheal.orchestrator.platform.docker.DockerEventListener;
import com.selfheal.orchestrator.preflight.PreflightChecker;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import com.selfheal.orchestrator.recover.Reconciler;
import com.selfheal.orchestrator.recover.RecoveryExecutor;
import com.selfheal.orchestrator.recover.ReplicaStateWriter;
import com.selfheal.orchestrator.recover.RoutingUpdater;
import com.selfheal.orchestrator.store.RecordStore;
import com.selfheal.orchestrator.store.Records;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The heart of the orchestrator: receives every input, keeps replica states up to date
 * and starts repairs.
 *
 * <p><b>One writer.</b> Every change to services and replicas runs on one thread, the
 * engine thread, through {@link #submit(Runnable)}, while holding the registry's lock.
 * Docker events, health results, gateway figures, CPU readings, the detector tick and
 * the state changes reported by running repairs all arrive as small tasks on this
 * thread. Because only one thread changes state, the logic needs no other locking and
 * cannot race with itself.
 *
 * <p><b>Inputs and timers</b> (default values; all are settings):
 * <table>
 *   <tr><td>Docker events</td><td>as they happen</td><td>crash, out-of-memory kill, stop by a person, start, removal</td></tr>
 *   <tr><td>Health checks</td><td>every 2 s</td><td>{@link HealthCheckScheduler}</td></tr>
 *   <tr><td>Detector tick</td><td>every 1 s</td><td>{@link FailureDetector}, brakes, deployments, pending repairs</td></tr>
 *   <tr><td>CPU and memory</td><td>every 5 s</td><td>{@link StatsCollector}</td></tr>
 *   <tr><td>Gateway figures</td><td>every 2 s</td><td>{@link MetricsReceiver}</td></tr>
 *   <tr><td>Routing list</td><td>on change, and every 5 s</td><td>{@link RoutingUpdater}</td></tr>
 *   <tr><td>Compare with Docker</td><td>every 30 s</td><td>catches anything an event missed</td></tr>
 *   <tr><td>Pre-flight</td><td>every 60 s</td><td>{@link PreflightChecker}</td></tr>
 *   <tr><td>Minute summary</td><td>every 60 s</td><td>written to the records database</td></tr>
 *   <tr><td>Email</td><td>every 10 s</td><td>{@link EmailNotifier#flush()}</td></tr>
 * </table>
 *
 * <p><b>Start-up</b> (walkthrough 8.1): reconcile unfinished repairs, load the learned
 * estimates, read every container from Docker, start listening to events, then a
 * 10-second warm-up in which readings are collected but nothing is acted on and the
 * gateway's list is not touched.
 */
public final class Engine implements ReplicaStateWriter {

    private static final Logger LOG = Logger.getLogger(Engine.class.getName());
    private static final Duration OPERATOR_STOP_WINDOW = Duration.ofSeconds(30);

    private final SelfHealProperties settings;
    private final Clock clock;
    private final ServiceRegistry registry;
    private final PlatformAdapter platform;
    private final ActionMarkers markers;
    private final HealthState healthState;
    private final FailureDetector detector;
    private final SharedFailureBrake sharedBrake;
    private final CrashLoopGuard crashLoop;
    private final TrendWatcher trends;
    private final AlertService alerts;
    private final EmailNotifier email;
    private final RoutingUpdater routing;
    private final EstimateStore estimates;
    private final RecordStore store;
    private final Reconciler reconciler;
    private final PreflightChecker preflight;
    private final ExecutorService checkPool;

    private RecoveryExecutor recovery;
    private HealthCheckScheduler checks;
    private StatsCollector stats;
    private DockerEventListener events;

    private final ExecutorService engineThread = Executors.newSingleThreadExecutor(named("engine"));
    private final ExecutorService background = Executors.newFixedThreadPool(4, named("engine-background"));
    private final ScheduledExecutorService timers = Executors.newScheduledThreadPool(2, named("engine-timer"));

    private final List<ExecutorService> ownedPools = new ArrayList<>();
    private final Map<String, Set<String>> lastFindings = new HashMap<>();
    private final Object preflightLock = new Object();
    private final Map<String, String> observeOnlyAlerted = new HashMap<>();
    private volatile Instant startedAt = Instant.EPOCH;
    private volatile Instant warmUpUntil = Instant.MAX;
    private volatile boolean warmUpDone;
    private volatile boolean dockerReachable;
    private volatile Instant lastSync;
    private volatile boolean running;

    public Engine(SelfHealProperties settings, Clock clock, ServiceRegistry registry, PlatformAdapter platform,
                  ActionMarkers markers, HealthState healthState, FailureDetector detector,
                  SharedFailureBrake sharedBrake, CrashLoopGuard crashLoop, TrendWatcher trends, AlertService alerts,
                  EmailNotifier email, RoutingUpdater routing, EstimateStore estimates, RecordStore store,
                  Reconciler reconciler, PreflightChecker preflight, ExecutorService checkPool) {
        this.settings = settings;
        this.clock = clock;
        this.registry = registry;
        this.platform = platform;
        this.markers = markers;
        this.healthState = healthState;
        this.detector = detector;
        this.sharedBrake = sharedBrake;
        this.crashLoop = crashLoop;
        this.trends = trends;
        this.alerts = alerts;
        this.email = email;
        this.routing = routing;
        this.estimates = estimates;
        this.store = store;
        this.reconciler = reconciler;
        this.preflight = preflight;
        this.checkPool = checkPool;
    }

    /**
     * Connects the parts that need the engine itself; called once by the configuration.
     *
     * @param ownedPools extra thread pools to stop together with the engine
     */
    public void connect(RecoveryExecutor recovery, HealthCheckScheduler checks, StatsCollector stats,
                        ExecutorService... ownedPools) {
        this.recovery = recovery;
        this.checks = checks;
        this.stats = stats;
        this.ownedPools.addAll(List.of(ownedPools));
    }

    // =================================================================== lifecycle

    /** Starts everything in the background and returns at once. */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        startedAt = clock.instant();
        warmUpUntil = startedAt.plusSeconds(settings.getDetector().getWarmUpSeconds());
        background.execute(this::startUp);
    }

    private void startUp() {
        LOG.info("Orchestrator starting: watching compose project '" + settings.getProject() + "'");
        try {
            int fixed = reconciler.reconcile();
            if (fixed > 0) {
                LOG.info(fixed + " interrupted repair(s) were finished or undone");
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Reconciler failed; continuing", e);
        }
        estimates.load(store.loadEstimates());
        syncWithDocker(true);

        events = new DockerEventListener(platform, settings.getProject(), this::onEvent, () -> syncWithDocker(false));
        Thread eventThread = new Thread(events, "docker-events");
        eventThread.setDaemon(true);
        eventThread.start();

        long checkMs = settings.getChecks().getIntervalMs();
        timers.scheduleWithFixedDelay(guard("checks", this::checkRound), checkMs, checkMs, TimeUnit.MILLISECONDS);
        long tickMs = settings.getDetector().getTickMs();
        timers.scheduleWithFixedDelay(() -> submit(this::tick), tickMs, tickMs, TimeUnit.MILLISECONDS);
        long statsMs = settings.getStats().getIntervalMs();
        timers.scheduleWithFixedDelay(guard("stats", this::statsRound), statsMs, statsMs, TimeUnit.MILLISECONDS);
        timers.scheduleWithFixedDelay(guard("routing", routing::sendIfChanged), 250, 250, TimeUnit.MILLISECONDS);
        long syncMs = settings.getGateway().getSyncIntervalMs();
        timers.scheduleWithFixedDelay(() -> background.execute(guard("routing-full", routing::sendFull)), syncMs, syncMs, TimeUnit.MILLISECONDS);
        timers.scheduleWithFixedDelay(() -> background.execute(() -> syncWithDocker(false)), 30, 30, TimeUnit.SECONDS);
        timers.scheduleWithFixedDelay(() -> background.execute(guard("preflight", this::preflightRound)), 5, 60, TimeUnit.SECONDS);
        timers.scheduleWithFixedDelay(() -> background.execute(guard("email", email::flush)), 10, 10, TimeUnit.SECONDS);
        long toNextMinute = 60 - clock.instant().atZone(java.time.ZoneOffset.UTC).getSecond();
        timers.scheduleAtFixedRate(() -> submit(this::minuteSummary), toNextMinute, 60, TimeUnit.SECONDS);
        timers.scheduleWithFixedDelay(() -> background.execute(guard("retention", () -> {
            Map<String, Integer> removed = store.purge(settings.getRecords(), clock.instant());
            LOG.info("Old records removed: " + removed);
        })), 1, 6 * 60, TimeUnit.MINUTES);
        LOG.info("Warm-up: collecting readings for " + settings.getDetector().getWarmUpSeconds() + " s before acting");
    }

    public synchronized void stop() {
        running = false;
        if (events != null) {
            events.stop();
        }
        timers.shutdownNow();
        background.shutdownNow();
        engineThread.shutdownNow();
        checkPool.shutdownNow();
        ownedPools.forEach(ExecutorService::shutdownNow);
    }

    /** Runs a change on the engine thread, holding the registry's lock. */
    public void submit(Runnable change) {
        if (engineThread.isShutdown()) {
            return;
        }
        try {
            engineThread.execute(() -> {
                try {
                    synchronized (registry.lock()) {
                        change.run();
                    }
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Engine task failed", e);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // shutting down
        }
    }

    // =================================================================== Docker

    /**
     * Reads every container of the project and brings the registry in line with it.
     *
     * @param initial true on start-up: replicas found stopped are classified once
     */
    void syncWithDocker(boolean initial) {
        List<ContainerInfo> containers;
        try {
            containers = platform.listProjectContainers(settings.getProject());
            dockerReachable = true;
            lastSync = clock.instant();
        } catch (PlatformException e) {
            if (dockerReachable || initial) {
                LOG.warning("Docker not reachable through the socket proxy: " + e.getMessage()
                        + ". Services keep running; repairs wait until it is back (BP-15).");
            }
            dockerReachable = false;
            return;
        }
        submit(() -> applySync(containers, initial));
    }

    void applySync(List<ContainerInfo> containers, boolean initial) {
        Instant now = clock.instant();
        Set<String> seen = new HashSet<>();
        for (ContainerInfo c : containers) {
            if (!registry.accepts(c)) {
                continue;
            }
            seen.add(c.id());
            boolean known = registry.byContainerId(c.id()).isPresent();
            ReplicaState before = known ? registry.byContainerId(c.id()).get().state() : null;
            boolean wasRunning = known && registry.byContainerId(c.id()).get().running();
            ServiceRegistry.Upsert u = registry.upsert(c, now);
            Replica r = u.replica();
            if (u.newService()) {
                LOG.info("Found service " + u.group().name() + (u.group().observeOnly()
                        ? " (observe-only: " + u.group().labelErrors() + ")" : ""));
            }
            if (!known) {
                if (c.running() || c.paused()) {
                    r.moveTo(ReplicaState.STARTING, "found running; waiting for checks", now);
                } else {
                    classifyStoppedAtStart(r, c, now, initial);
                }
                if (u.group().currentImageId() == null) {
                    u.group().currentImageId(c.imageId());
                }
            } else if (wasRunning && !c.running() && !c.paused() && before != null && !before.isHandsOff()) {
                // A crash whose event was missed (for example while the event stream reconnected)
                handleExit(r, u.group(), c.exitCode(), c.oomKilled(), now);
            }
        }
        for (String id : registry.containerIds()) {
            if (!seen.contains(id)) {
                registry.removeContainer(id).ifPresent(r -> {
                    healthState.forget(r.slot());
                    LOG.info("Replica " + r.slot() + " no longer exists in Docker");
                });
            }
        }
        routing.markChanged();
    }

    private void classifyStoppedAtStart(Replica r, ContainerInfo c, Instant now, boolean initial) {
        r.running(false);
        int code = c.exitCode();
        boolean cleanStop = code == 0 || code == 143 || (code == 137 && !c.oomKilled());
        ServiceGroup g = registry.group(r.service()).orElse(null);
        if (g != null && g.spec() != null && g.spec().check() == CheckType.PROCESS && code == 0) {
            r.moveTo(ReplicaState.FINISHED, "exited with code 0: finished its work", now);
        } else if (cleanStop) {
            r.moveTo(ReplicaState.STOPPED_BY_OPERATOR, initial
                    ? "was not running when the orchestrator started (exit code " + code + ")"
                    : "stopped (exit code " + code + ")", now);
        } else {
            r.moveTo(ReplicaState.FAILED, (c.oomKilled() ? "killed for memory" : "exited with code " + code)
                    + " while the orchestrator was not watching", now);
            r.failureType(c.oomKilled() ? FailureType.OUT_OF_MEMORY : FailureType.CRASH);
        }
    }

    void onEvent(PlatformEvent e) {
        switch (e.type()) {
            case START:
                background.execute(() -> {
                    try {
                        platform.inspect(e.containerId()).ifPresent(c -> submit(() -> onStarted(c, e.at())));
                    } catch (PlatformException ex) {
                        LOG.fine(() -> "Could not inspect started container: " + ex.getMessage());
                    }
                });
                break;
            case DIE:
                submit(() -> onDie(e));
                break;
            case KILL:
            case STOP:
                submit(() -> onKill(e));
                break;
            case OOM:
                submit(() -> registry.byContainerId(e.containerId()).ifPresent(r -> r.oomSeen(true)));
                break;
            case DESTROY:
                submit(() -> onDestroy(e));
                break;
            case PAUSE:
                submit(() -> registry.byContainerId(e.containerId()).ifPresent(r -> r.paused(true)));
                break;
            case UNPAUSE:
                submit(() -> registry.byContainerId(e.containerId()).ifPresent(r -> r.paused(false)));
                break;
            case RENAME:
                if (!markers.isOwnAction(e.containerId())) {
                    background.execute(() -> syncWithDocker(false));
                }
                break;
            default:
                break;
        }
    }

    void onStarted(ContainerInfo c, Instant at) {
        if (!registry.accepts(c)) {
            return;
        }
        Instant now = clock.instant();
        ServiceRegistry.Upsert u = registry.upsert(c, now);
        Replica r = u.replica();
        r.resetForNewStart(c.startedAt() != null ? c.startedAt() : at);
        if (r.state() != ReplicaState.RECOVERING) {
            r.moveTo(ReplicaState.STARTING, "started", now);
            r.failureType(null);
        }
        if (u.newService()) {
            LOG.info("New service " + u.group().name());
            background.execute(guard("preflight", this::preflightRound));
        }
        trackDeployment(u.group(), r, now);
        routing.markChanged();
    }

    void onKill(PlatformEvent e) {
        String id = e.containerId();
        if (markers.isOwnAction(id) || markers.isChaosCrash(id)) {
            return;
        }
        registry.byContainerId(id).ifPresent(r -> {
            if (r.killSeenAt() == null) {
                r.killSeenAt(clock.instant());
            }
        });
    }

    void onDie(PlatformEvent e) {
        Optional<Replica> found = registry.byContainerId(e.containerId());
        if (found.isEmpty()) {
            return;
        }
        Replica r = found.get();
        r.running(false);
        if (markers.isOwnAction(e.containerId())) {
            return;
        }
        ServiceGroup g = registry.group(r.service()).orElse(null);
        Instant now = clock.instant();
        boolean chaos = markers.isChaosCrash(e.containerId());
        if (!chaos && r.killSeenAt() != null && Duration.between(r.killSeenAt(), now).compareTo(OPERATOR_STOP_WINDOW) < 0) {
            boolean deployment = g != null && g.deploying() && !java.util.Objects.equals(r.imageId(), g.currentImageId());
            r.moveTo(ReplicaState.STOPPED_BY_OPERATOR, deployment ? "stopped for a deployment"
                    : "stopped on purpose (docker stop, compose stop or similar); not repaired", now);
            r.openIncidentId(null);
            routing.markChanged();
            return;
        }
        markers.clearChaosCrash(e.containerId());
        if (r.state() == ReplicaState.RECOVERING) {
            return;
        }
        Integer code = e.exitCode();
        handleExit(r, g, code == null ? -1 : code, r.oomSeen(), now);
    }

    private void handleExit(Replica r, ServiceGroup g, int code, boolean oom, Instant now) {
        r.running(false);
        if (g != null && g.spec() != null && g.spec().check() == CheckType.PROCESS && code == 0) {
            r.moveTo(ReplicaState.FINISHED, "exited with code 0: finished its work", now);
            routing.markChanged();
            return;
        }
        FailureType type = oom ? FailureType.OUT_OF_MEMORY : FailureType.CRASH;
        String reason = oom ? "killed for using more memory than its limit (out of memory)"
                : "the process exited with code " + code;
        broken(r, g, ReplicaState.FAILED, type, reason, now);
    }

    void onDestroy(PlatformEvent e) {
        registry.removeContainer(e.containerId()).ifPresent(r -> {
            healthState.forget(r.slot());
            routing.markChanged();
            if (!markers.isOwnAction(e.containerId())) {
                LOG.info("Replica " + r.slot() + " was removed");
            }
        });
    }

    // =================================================================== detection

    /** The detector tick: states, brakes, deployments and pending repairs. Runs on the engine thread. */
    void tick() {
        Instant now = clock.instant();
        boolean warming = now.isBefore(warmUpUntil);
        if (!warming && !warmUpDone) {
            warmUpDone = true;
            routing.enable();
            LOG.info("Warm-up finished; healing is active");
        }
        int total = 0;
        int brokenNow = 0;
        for (ServiceGroup g : new ArrayList<>(registry.groups())) {
            ServiceSpec spec = g.spec();
            if (spec == null) {
                continue;
            }
            for (Replica r : new ArrayList<>(g.replicaList())) {
                total++;
                com.selfheal.orchestrator.monitor.MetricsWindow.Totals window = healthState.window(r.slot(), now);
                r.window(window.requests(), window.errorRate() * 100.0);
                if (!warming) {
                    FailureDetector.Verdict verdict = detector.evaluate(r, spec, window, now, g.deploying());
                    if (verdict != null) {
                        apply(r, g, verdict, now);
                    }
                }
                if (r.state().isBroken()) {
                    brokenNow++;
                }
                if (r.state() == ReplicaState.HEALTHY && r.version() != null && r.imageId() != null
                        && r.imageId().equals(g.currentImageId())) {
                    g.currentVersion(r.version());
                }
            }
            deploymentProgress(g, now);
        }
        if (sharedBrake.tick(now, brokenNow, total)) {
            alerts.raise(Alert.Level.INFO, "REPAIRS_RESUMED", null, null, "Repairs resumed",
                    "Fewer than a third of replicas have been failing for " + settings.getBrakes().getSharedReleaseSeconds()
                            + " s, so the shared-failure brake released.");
        }
        if (!warming) {
            for (Replica r : registry.replicas()) {
                if (r.state().isBroken() && r.openIncidentId() == null) {
                    registry.group(r.service()).ifPresent(g -> startRepair(r, g, now));
                }
            }
        }
    }

    private void apply(Replica r, ServiceGroup g, FailureDetector.Verdict verdict, Instant now) {
        if (verdict.state() == ReplicaState.HEALTHY) {
            ReplicaState before = r.state();
            r.moveTo(ReplicaState.HEALTHY, verdict.reason(), now);
            r.failureType(null);
            routing.markChanged();
            if (before == ReplicaState.STARTING && r.startedAt() != null) {
                double seconds = Duration.between(r.startedAt(), now).toMillis() / 1000.0;
                if (seconds < 600) {
                    estimates.observeStartup(r.service(), seconds);
                }
            }
            if ((before.isBroken() || before == ReplicaState.NEEDS_ATTENTION) && r.openIncidentId() == null) {
                alerts.raise(Alert.Level.INFO, "RECOVERED", r.service(), r.slot(), r.slot() + " recovered on its own",
                        "It is passing its checks again without a repair.");
            }
            return;
        }
        broken(r, g, verdict.state(), verdict.failureType(), verdict.reason(), now);
    }

    /** A replica turned failed, degraded or needs-attention. Runs on the engine thread. */
    private void broken(Replica r, ServiceGroup g, ReplicaState state, FailureType type, String reason, Instant now) {
        boolean changed = r.moveTo(state, reason, now);
        r.failureType(type);
        routing.markChanged();
        if (!changed) {
            return;
        }
        String service = r.service();
        if (state == ReplicaState.NEEDS_ATTENTION) {
            if (g != null && g.deploying() && r.imageId() != null && r.imageId().equals(g.currentImageId())) {
                failDeployment(g, now);
            } else {
                alerts.raise(Alert.Level.CRITICAL, "NEEDS_ATTENTION", service, r.slot(), r.slot() + " needs attention", reason);
            }
            return;
        }
        Alert.Level level = state == ReplicaState.DEGRADED ? Alert.Level.WARNING : Alert.Level.CRITICAL;
        String kind = type == FailureType.OUT_OF_MEMORY ? "OUT_OF_MEMORY"
                : state == ReplicaState.DEGRADED ? "REPLICA_DEGRADED" : "REPLICA_FAILED";
        alerts.raise(level, kind, service, r.slot(), r.slot() + " is " + state.label(), reason);
        if (sharedBrake.onBroken(r.slot(), now, registry.replicaCount())) {
            alerts.raise(Alert.Level.CRITICAL, "SHARED_FAILURE", null, null, "Shared cause suspected: repairs paused",
                    sharedBrake.reason() + ". No replica will be restarted until fewer than a third are failing for "
                            + settings.getBrakes().getSharedReleaseSeconds() + " s, or a person resumes repairs on the dashboard.");
        }
        if (g != null) {
            startRepair(r, g, now);
        }
    }

    private void startRepair(Replica r, ServiceGroup g, Instant now) {
        if (now.isBefore(warmUpUntil) || sharedBrake.engaged() || r.openIncidentId() != null || g.spec() == null) {
            return;
        }
        if (g.observeOnly()) {
            String key = r.slot() + "|" + r.stateSince();
            if (!key.equals(observeOnlyAlerted.get(r.slot()))) {
                observeOnlyAlerted.put(r.slot(), key);
                alerts.raise(Alert.Level.WARNING, "OBSERVE_ONLY", g.name(), r.slot(), r.slot() + " is not repaired (observe-only)",
                        "The service has configuration errors, so it is only watched: "
                                + String.join("; ", g.labelErrors().isEmpty() ? g.blockingFindings() : g.labelErrors()));
            }
            return;
        }
        String incidentId = RecoveryExecutor.newIncidentId(now);
        r.openIncidentId(incidentId);
        FailureType type = r.failureType() == null ? FailureType.NO_ANSWER : r.failureType();
        recovery.start(incidentId, r.slot(), type, r.reason(), r.stateSince(), now);
    }

    // =================================================================== deployments

    private void trackDeployment(ServiceGroup g, Replica r, Instant now) {
        if (r.imageId() == null || r.imageId().isEmpty()) {
            return;
        }
        if (g.currentImageId() == null) {
            g.currentImageId(r.imageId());
            return;
        }
        if (r.imageId().equals(g.currentImageId())) {
            return;
        }
        String oldImage = g.currentImageId();
        String oldVersion = g.currentVersion();
        g.previousImageId(oldImage);
        g.previousVersion(oldVersion);
        g.currentImageId(r.imageId());
        g.currentVersion(null);
        g.deployingSince(now);
        g.deploymentRecordId(-1);
        String service = g.name();
        String newImage = r.imageId();
        String imageRef = r.imageRef();
        background.execute(() -> {
            long id = store.startDeployment(new Records.Deployment(0, service, oldImage, newImage, oldVersion,
                    imageRef, "IN_PROGRESS", now, null));
            submit(() -> registry.group(service).ifPresent(group -> {
                if (newImage.equals(group.currentImageId())) {
                    group.deploymentRecordId(id);
                }
            }));
        });
        alerts.raise(Alert.Level.INFO, "DEPLOYMENT_STARTED", service, null, "New version of " + service + " is being deployed",
                "Image " + imageRef + " replaces the previous one. Stops caused by the deployment are not treated as failures.");
    }

    private void deploymentProgress(ServiceGroup g, Instant now) {
        if (!g.deploying() || g.spec() == null) {
            return;
        }
        int newHealthy = 0;
        int newTotal = 0;
        int oldRunning = 0;
        for (Replica r : g.replicaList()) {
            boolean isNew = g.currentImageId().equals(r.imageId());
            if (isNew) {
                newTotal++;
                if (r.state() == ReplicaState.HEALTHY) {
                    newHealthy++;
                }
            } else if (r.running()) {
                oldRunning++;
            }
        }
        long limit = g.spec().startupGraceSeconds() + settings.getRecovery().getExtraSecondsAfterGrace() + 120L;
        boolean done = newTotal > 0 && newHealthy == newTotal && oldRunning == 0;
        boolean timedOut = Duration.between(g.deployingSince(), now).getSeconds() > limit;
        if (done || (timedOut && newHealthy > 0)) {
            store.finishDeployment(g.deploymentRecordId(), "SUCCEEDED", now);
            alerts.raise(Alert.Level.INFO, "DEPLOYMENT_SUCCEEDED", g.name(), null,
                    "Deployment of " + g.name() + " finished", newHealthy + " replica(s) of the new version are healthy.");
            g.deployingSince(null);
        } else if (timedOut) {
            failDeployment(g, now);
        }
    }

    /** The new-version brake (architecture Part 6.3): no repeated restarts of a broken version. */
    private void failDeployment(ServiceGroup g, Instant now) {
        if (!g.deploying()) {
            return;
        }
        store.finishDeployment(g.deploymentRecordId(), "FAILED", now);
        String previous = g.previousVersion() != null ? g.previousVersion()
                : (g.previousImageId() == null ? "unknown" : shortImage(g.previousImageId()));
        String failing = g.currentVersion() != null ? g.currentVersion() : shortImage(g.currentImageId());
        alerts.raise(Alert.Level.CRITICAL, "NEW_VERSION_FAILING", g.name(), null,
                "Version " + failing + " of " + g.name() + " is failing",
                "Its replicas never became healthy, so they are not restarted again (new-version brake). "
                        + "The previous version was " + previous + " (image " + shortImage(g.previousImageId())
                        + "). Roll back with docker compose, or fix and redeploy.");
        g.deployingSince(null);
    }

    private static String shortImage(String imageId) {
        if (imageId == null) {
            return "unknown";
        }
        String id = imageId.startsWith("sha256:") ? imageId.substring(7) : imageId;
        return id.length() > 12 ? id.substring(0, 12) : id;
    }

    // =================================================================== readings

    void checkRound() {
        List<CheckTarget> targets = targets(null);
        checks.runRound(targets);
    }

    /** Check targets for every running replica, or for one service when {@code service} is given. */
    List<CheckTarget> targets(String service) {
        List<CheckTarget> targets = new ArrayList<>();
        synchronized (registry.lock()) {
            for (ServiceGroup g : registry.groups()) {
                if (g.spec() == null || (service != null && !service.equals(g.name()))) {
                    continue;
                }
                for (Replica r : g.replicaList()) {
                    if (!r.running() || r.state() == ReplicaState.STOPPED_BY_OPERATOR || r.state() == ReplicaState.FINISHED) {
                        continue;
                    }
                    targets.add(new CheckTarget(r.slot(), g.spec().check(), r.ip(), g.spec().healthPort(),
                            g.spec().healthPath(), r.running()));
                }
            }
        }
        return targets;
    }

    /** A health result from a check thread. */
    public void onReading(String slot, HealthReading reading) {
        submit(() -> registry.bySlot(slot).ifPresent(r -> {
            ServiceSpec spec = registry.group(r.service()).map(ServiceGroup::spec).orElse(null);
            healthState.recordReading(r, reading, spec == null ? 1000 : spec.latencyLimitMs());
        }));
    }

    void statsRound() {
        Map<String, String> running = new LinkedHashMap<>();
        synchronized (registry.lock()) {
            for (Replica r : registry.replicas()) {
                if (r.running() && !r.paused() && r.containerId() != null) {
                    running.put(r.slot(), r.containerId());
                }
            }
        }
        stats.runRound(running);
    }

    /** A CPU and memory reading from a stats thread. */
    public void onStats(String slot, ContainerStats reading) {
        submit(() -> registry.bySlot(slot).ifPresent(r -> {
            r.cpuPercent(reading.cpuPercent());
            r.memoryMb(Math.round(reading.memoryMb() * 10.0) / 10.0);
            long limit = r.memoryLimitBytes() > 0 ? r.memoryLimitBytes() : 0;
            r.memoryHighInRow(trends.isMemoryHigh(reading.memoryMb(), limit) ? r.memoryHighInRow() + 1 : 0);
            trends.memoryTrend(r.slot(), reading.memoryMb(), limit, r.memoryHighInRow(), clock.instant())
                    .ifPresent(msg -> alerts.raise(Alert.Level.WARNING, "MEMORY_HIGH", r.service(), r.slot(),
                            r.slot() + " is close to its memory limit", msg));
        }));
    }

    /** The gateway's request figures. */
    public void onMetrics(List<MetricsReceiver.ReplicaMetrics> metrics) {
        submit(() -> {
            Instant now = clock.instant();
            for (MetricsReceiver.ReplicaMetrics m : metrics) {
                if (registry.bySlot(m.slot()).isPresent()) {
                    healthState.recordRequests(m.slot(), now, m.requests(), m.errors(), m.totalMs(), m.maxMs());
                }
            }
        });
    }

    /** Checks every replica of one service now, for the status API. */
    public Map<String, HealthReading> checkNow(String service) {
        return checks.checkNow(targets(service), Duration.ofMillis(1500));
    }

    private void minuteSummary() {
        Instant minute = clock.instant().truncatedTo(ChronoUnit.MINUTES).minus(Duration.ofMinutes(1));
        store.saveMinuteSummaries(healthState.drainMinute(registry.replicas(), minute));
        Instant now = clock.instant();
        for (Replica r : registry.replicas()) {
            trends.restartTrend(r.slot(), now).ifPresent(msg ->
                    alerts.raise(Alert.Level.WARNING, "RESTART_TREND", r.service(), r.slot(), r.slot() + " restarts often", msg));
        }
    }

    // =================================================================== pre-flight

    void preflightRound() {
        synchronized (preflightLock) {
            preflightRoundLocked();
        }
    }

    private void preflightRoundLocked() {
        List<ServiceView> all = registry.snapshot();
        Instant now = clock.instant();
        for (ServiceView service : all) {
            List<PreflightFinding> findings = preflight.check(service, all);
            store.savePreflight(service.name(), findings, now);
            List<String> blocking = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (PreflightFinding f : findings) {
                ids.add(f.ruleId());
                if (f.level() == PreflightFinding.Level.ERROR && !f.ruleId().startsWith("PF-LABEL")) {
                    blocking.add(f.ruleId() + ": " + f.message());
                }
            }
            submit(() -> registry.group(service.name()).ifPresent(g -> g.blockingFindings(blocking)));
            Set<String> previous = lastFindings.getOrDefault(service.name(), Set.of());
            Set<String> added = new HashSet<>(ids);
            added.removeAll(previous);
            lastFindings.put(service.name(), ids);
            if (!added.isEmpty()) {
                StringBuilder message = new StringBuilder();
                for (PreflightFinding f : findings) {
                    if (added.contains(f.ruleId())) {
                        message.append(f.level()).append(' ').append(f.ruleId()).append(": ").append(f.message()).append('\n');
                    }
                }
                boolean errors = findings.stream().anyMatch(f -> added.contains(f.ruleId()) && f.level() == PreflightFinding.Level.ERROR);
                alerts.raise(errors ? Alert.Level.CRITICAL : Alert.Level.WARNING, "PREFLIGHT", service.name(), null,
                        "Pre-flight found " + added.size() + " problem(s) in " + service.name(), message.toString().trim());
            }
        }
    }

    // =================================================================== operator actions

    /** A person confirmed the shared cause is fixed. */
    public void resumeRepairs(String actor, String ip) {
        sharedBrake.resume();
        store.audit(actor, "BRAKE_RESUMED", "shared-failure brake", Map.of(), ip, clock.instant());
        alerts.raise(Alert.Level.INFO, "REPAIRS_RESUMED", null, null, "Repairs resumed by " + actor,
                "The shared-failure brake was released from the dashboard.");
    }

    /** Clears needs-attention so the orchestrator tries again. Returns false when the replica is unknown. */
    public boolean retry(String slot, String actor, String ip) {
        if (registry.bySlot(slot).isEmpty()) {
            return false;
        }
        submit(() -> registry.bySlot(slot).ifPresent(r -> {
            if (r.state() == ReplicaState.NEEDS_ATTENTION || r.state() == ReplicaState.FAILED) {
                crashLoop.reset(slot);
                r.openIncidentId(null);
                r.moveTo(ReplicaState.FAILED, "retry requested by " + actor, clock.instant());
                if (r.failureType() == null || r.failureType() == FailureType.NEVER_HEALTHY) {
                    r.failureType(r.running() ? FailureType.NO_ANSWER : FailureType.CRASH);
                }
            }
        }));
        store.audit(actor, "RETRY", slot, Map.of(), ip, clock.instant());
        return true;
    }

    // =================================================================== ReplicaStateWriter

    @Override
    public void markRecovering(String slot, String incidentId, String action) {
        submit(() -> registry.bySlot(slot).ifPresent(r -> {
            r.moveTo(ReplicaState.RECOVERING, "repair running: " + action.toLowerCase(java.util.Locale.ROOT), clock.instant());
            r.openIncidentId(incidentId);
            routing.markChanged();
        }));
    }

    @Override
    public void markRecovered(String slot, String note) {
        submit(() -> registry.bySlot(slot).ifPresent(r -> {
            r.moveTo(ReplicaState.HEALTHY, note, clock.instant());
            r.failureType(null);
            r.openIncidentId(null);
            routing.markChanged();
        }));
    }

    @Override
    public void markNeedsAttention(String slot, String reason, FailureType type) {
        submit(() -> registry.bySlot(slot).ifPresent(r -> {
            r.moveTo(ReplicaState.NEEDS_ATTENTION, reason, clock.instant());
            r.failureType(type);
            r.openIncidentId(null);
            routing.markChanged();
        }));
    }

    @Override
    public void closeIncident(String slot) {
        submit(() -> registry.bySlot(slot).ifPresent(r -> {
            r.openIncidentId(null);
            if (r.state() == ReplicaState.RECOVERING) {
                r.moveTo(ReplicaState.FAILED, "repair stopped", clock.instant());
            }
        }));
    }

    // =================================================================== status

    /** Ends the warm-up at the given time; used by start() and by tests. */
    void warmUpEnds(Instant at) {
        warmUpUntil = at;
    }

    public boolean warmingUp() {
        return clock.instant().isBefore(warmUpUntil);
    }

    public Instant startedAt() {
        return startedAt;
    }

    public Instant warmUpUntil() {
        return warmUpUntil;
    }

    public boolean dockerReachable() {
        return dockerReachable;
    }

    public Instant lastSync() {
        return lastSync;
    }

    public SharedFailureBrake sharedBrake() {
        return sharedBrake;
    }

    public boolean gatewayInSync() {
        return routing.inSync();
    }

    public boolean recordsAvailable() {
        return store.available();
    }

    public ServiceRegistry registry() {
        return registry;
    }

    public ExecutorService checkPool() {
        return checkPool;
    }

    // =================================================================== helpers

    private static Runnable guard(String name, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Timer task '" + name + "' failed", e);
            }
        };
    }

    private static ThreadFactory named(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
