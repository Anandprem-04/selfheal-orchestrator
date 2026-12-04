package com.selfheal.orchestrator.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.selfheal.orchestrator.api.StatusService;
import com.selfheal.orchestrator.chaos.ChaosService;
import com.selfheal.orchestrator.core.Engine;
import com.selfheal.orchestrator.decide.CostModel;
import com.selfheal.orchestrator.decide.DecisionEngine;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.detect.CrashLoopGuard;
import com.selfheal.orchestrator.detect.FailureDetector;
import com.selfheal.orchestrator.detect.SharedFailureBrake;
import com.selfheal.orchestrator.detect.TrendWatcher;
import com.selfheal.orchestrator.discovery.LabelReader;
import com.selfheal.orchestrator.discovery.LabelValidator;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.monitor.HealthCheckScheduler;
import com.selfheal.orchestrator.monitor.HealthState;
import com.selfheal.orchestrator.monitor.MetricsReceiver;
import com.selfheal.orchestrator.monitor.StatsCollector;
import com.selfheal.orchestrator.monitor.check.HttpHealthChecker;
import com.selfheal.orchestrator.monitor.check.ProcessHealthChecker;
import com.selfheal.orchestrator.monitor.check.TcpHealthChecker;
import com.selfheal.orchestrator.notify.AlertService;
import com.selfheal.orchestrator.notify.DashboardNotifier;
import com.selfheal.orchestrator.notify.EmailNotifier;
import com.selfheal.orchestrator.notify.LogCapture;
import com.selfheal.orchestrator.notify.MailTransport;
import com.selfheal.orchestrator.notify.SpringMailTransport;
import com.selfheal.orchestrator.platform.ActionMarkers;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.docker.ContainerCloner;
import com.selfheal.orchestrator.platform.docker.DockerAdapter;
import com.selfheal.orchestrator.platform.docker.DockerApiClient;
import com.selfheal.orchestrator.preflight.PreflightChecker;
import com.selfheal.orchestrator.preflight.rules.ComposeSetupRule;
import com.selfheal.orchestrator.preflight.rules.HealthEndpointRule;
import com.selfheal.orchestrator.preflight.rules.LabelRule;
import com.selfheal.orchestrator.preflight.rules.ResourceRule;
import com.selfheal.orchestrator.preflight.rules.RouteClashRule;
import com.selfheal.orchestrator.preflight.rules.StartCommandRule;
import com.selfheal.orchestrator.recover.ActionJournal;
import com.selfheal.orchestrator.recover.Reconciler;
import com.selfheal.orchestrator.recover.RecoveryExecutor;
import com.selfheal.orchestrator.recover.RoutingUpdater;
import com.selfheal.orchestrator.recover.action.ReplaceAction;
import com.selfheal.orchestrator.recover.action.RerouteAction;
import com.selfheal.orchestrator.recover.action.RestartAction;
import com.selfheal.orchestrator.store.InMemoryRecordStore;
import com.selfheal.orchestrator.store.PostgresRecordStore;
import com.selfheal.orchestrator.store.RecordStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Builds every part of the orchestrator and connects them.
 *
 * <p>The core classes have no Spring annotations, so they can be tested on their own;
 * this class is the only place that knows how they fit together. To add a new action,
 * check type, notifier or pre-flight rule, create the class and add it to the matching
 * list below (architecture Part 12.1).
 */
@Configuration
public class OrchestratorConfig {

    private static final Logger LOG = Logger.getLogger(OrchestratorConfig.class.getName());

    /** JSON for Docker, the gateway and the records database. Not a Spring bean, so the API's own JSON settings stay untouched. */
    private static final ObjectMapper PLAIN_JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConfigurationProperties(prefix = "selfheal")
    public SelfHealProperties selfHealProperties() {
        return new SelfHealProperties();
    }

    // ------------------------------------------------------------------ records

    @Bean
    public RecordStore recordStore(SelfHealProperties settings, ObjectProvider<DataSource> dataSource) {
        if (!settings.getRecords().isEnabled() || dataSource.getIfAvailable() == null) {
            LOG.warning("Records are kept in memory only (selfheal.records.enabled=false). They are lost on restart.");
            return new InMemoryRecordStore();
        }
        ObjectMapper snake = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        return new PostgresRecordStore(dataSource.getObject(), snake);
    }

    // ------------------------------------------------------------------ platform

    @Bean
    public ActionMarkers actionMarkers(Clock clock) {
        return new ActionMarkers(clock);
    }

    @Bean
    public PlatformAdapter platformAdapter(SelfHealProperties settings, ActionMarkers markers) {
        DockerApiClient api = new DockerApiClient(settings.getDocker().getUrl(), settings.getDocker().getApiVersion(), PLAIN_JSON);
        return new DockerAdapter(api, new ContainerCloner(PLAIN_JSON), markers, PLAIN_JSON);
    }

    // ------------------------------------------------------------------ discovery, detection, decision

    @Bean
    public ServiceRegistry serviceRegistry(SelfHealProperties settings) {
        return new ServiceRegistry(settings.getProject(), settings.getAppNetwork(),
                new LabelReader(settings.getDetector().getDefaultStartupGraceSeconds()), new LabelValidator());
    }

    @Bean
    public SharedFailureBrake sharedFailureBrake(SelfHealProperties settings) {
        return new SharedFailureBrake(settings.getBrakes());
    }

    @Bean
    public CrashLoopGuard crashLoopGuard(SelfHealProperties settings) {
        return new CrashLoopGuard(settings.getBrakes());
    }

    @Bean
    public EstimateStore estimateStore(SelfHealProperties settings, RecordStore store) {
        return new EstimateStore(settings.getCost(), store::saveEstimate);
    }

    @Bean
    public DecisionEngine decisionEngine(SelfHealProperties settings, EstimateStore estimates) {
        SelfHealProperties.Cost cost = settings.getCost();
        RestartAction restart = new RestartAction(cost.getRestart().getResource());
        // The order matters only for ties: the cheaper-to-run action comes first.
        return new DecisionEngine(List.of(
                new RerouteAction(cost.getReroute().getResource(), restart),
                restart,
                new ReplaceAction(cost.getReplace().getResource())),
                new CostModel(cost.getDowntimeCostPerSecond(), cost.getFailurePenaltySeconds()), estimates);
    }

    // ------------------------------------------------------------------ alerts

    @Bean
    public DashboardNotifier dashboardNotifier() {
        return new DashboardNotifier();
    }

    @Bean
    public EmailNotifier emailNotifier(SelfHealProperties settings, ObjectProvider<JavaMailSender> mailSender, Clock clock) {
        JavaMailSender sender = mailSender.getIfAvailable();
        MailTransport transport = sender == null ? null : new SpringMailTransport(sender);
        if (transport == null) {
            LOG.warning("No mail server configured (SPRING_MAIL_HOST); alerts appear on the dashboard only.");
        }
        return new EmailNotifier(settings.getNotify(), transport, clock);
    }

    @Bean
    public AlertService alertService(SelfHealProperties settings, DashboardNotifier dashboard, EmailNotifier email,
                                     RecordStore store, Clock clock) {
        return new AlertService(List.of(dashboard, email), store, clock,
                Duration.ofSeconds(settings.getNotify().getDedupSeconds()));
    }

    // ------------------------------------------------------------------ the engine

    @Bean
    public Engine engine(SelfHealProperties settings, Clock clock, ServiceRegistry registry, PlatformAdapter platform,
                         ActionMarkers markers, SharedFailureBrake sharedBrake, CrashLoopGuard crashLoop,
                         EstimateStore estimates, DecisionEngine decisions, AlertService alerts, EmailNotifier email,
                         RecordStore store) {
        // Thread pools are owned by the engine and stopped with it. They are not Spring beans,
        // so Spring Boot's own task executor is left as it is.
        ExecutorService checkPool = Executors.newFixedThreadPool(settings.getChecks().getThreads(), daemon("health-check"));
        ExecutorService recoveryPool = Executors.newFixedThreadPool(settings.getRecovery().getThreads(), daemon("recovery"));
        Duration timeout = Duration.ofMillis(settings.getChecks().getTimeoutMs());
        HttpHealthChecker http = new HttpHealthChecker(timeout, settings.getChecks().getMaxBodyBytes(), PLAIN_JSON, clock);
        RoutingUpdater routing = new RoutingUpdater(registry, settings.getGateway().getControlUrl(),
                settings.getSecurity().getControlToken(), PLAIN_JSON);
        PreflightChecker preflight = new PreflightChecker(List.of(
                new LabelRule(), new HealthEndpointRule(), new RouteClashRule(), new ComposeSetupRule(),
                new ResourceRule(), new StartCommandRule()),
                platform, http, settings.getOrchestratorService(), clock);
        TrendWatcher trends = new TrendWatcher(settings.getBrakes(), settings.getStats().getMemoryAlertFraction(), crashLoop);

        Engine engine = new Engine(settings, clock, registry, platform, markers,
                new HealthState(Duration.ofSeconds(settings.getDetector().getDegradedWindowSeconds())),
                new FailureDetector(settings.getChecks(), settings.getDetector()), sharedBrake, crashLoop, trends,
                alerts, email, routing, estimates, store, new Reconciler(platform, store, settings.getProject(), clock),
                preflight, checkPool);

        ActionJournal journal = new ActionJournal(store, clock);
        RecoveryExecutor recovery = new RecoveryExecutor(registry, platform, decisions, estimates, journal, store, alerts,
                sharedBrake, crashLoop, new LogCapture(platform, store, clock), engine, recoveryPool, settings, clock);
        HealthCheckScheduler checks = new HealthCheckScheduler(
                List.of(http, new TcpHealthChecker(timeout, clock), new ProcessHealthChecker(clock)),
                checkPool, engine::onReading, clock);
        StatsCollector stats = new StatsCollector(platform, checkPool, engine::onStats);
        engine.connect(recovery, checks, stats, recoveryPool);
        return engine;
    }

    @Bean
    public EngineLifecycle engineLifecycle(Engine engine) {
        return new EngineLifecycle(engine);
    }

    // ------------------------------------------------------------------ API helpers

    @Bean
    public MetricsReceiver metricsReceiver(Engine engine) {
        return new MetricsReceiver(engine::onMetrics);
    }

    @Bean
    public StatusService statusService(Engine engine, Clock clock) {
        return new StatusService(engine, clock);
    }

    @Bean
    public ChaosService chaosService(SelfHealProperties settings, PlatformAdapter platform, ActionMarkers markers,
                                     ServiceRegistry registry, RecordStore store, Clock clock) {
        if (settings.getChaos().isEnabled()) {
            LOG.warning("Chaos tests are ENABLED. Switch them off in production (CHAOS_ENABLED=false).");
        }
        return new ChaosService(settings, platform, markers, registry, store, clock);
    }

    private static java.util.concurrent.ThreadFactory daemon(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
