package com.selfheal.orchestrator.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Every orchestrator setting, as one Java object.
 *
 * <p>Spring Boot fills it from {@code application.yml} (prefix {@code selfheal}), then
 * from the external file {@code config/orchestrator.yml}, then from environment
 * variables. Each setting is explained in docs/02-configuration-reference.md and its
 * starting value comes from Part 14 of the architecture document.
 *
 * <p>This class has no Spring imports, so the core logic and its tests can use it
 * directly. Spring binds it in {@link OrchestratorConfig#selfHealProperties()}.
 */
public class SelfHealProperties {

    /** Compose project to watch. Containers of other projects are ignored (EC-28). */
    private String project = "selfheal";
    /** Docker network on which replicas are reached for checks and traffic. */
    private String appNetwork = "selfheal_app";
    /** The orchestrator's own compose service name; no service may depend on it (EC-29). */
    private String orchestratorService = "orchestrator";

    private final Docker docker = new Docker();
    private final Gateway gateway = new Gateway();
    private final Security security = new Security();
    private final Checks checks = new Checks();
    private final Detector detector = new Detector();
    private final Brakes brakes = new Brakes();
    private final Recovery recovery = new Recovery();
    private final Cost cost = new Cost();
    private final Stats stats = new Stats();
    private final Notify notify = new Notify();
    private final Chaos chaos = new Chaos();
    private final Records records = new Records();

    public String getProject() { return project; }
    public void setProject(String project) { this.project = project; }
    public String getAppNetwork() { return appNetwork; }
    public void setAppNetwork(String appNetwork) { this.appNetwork = appNetwork; }
    public String getOrchestratorService() { return orchestratorService; }
    public void setOrchestratorService(String value) { this.orchestratorService = value; }
    public Docker getDocker() { return docker; }
    public Gateway getGateway() { return gateway; }
    public Security getSecurity() { return security; }
    public Checks getChecks() { return checks; }
    public Detector getDetector() { return detector; }
    public Brakes getBrakes() { return brakes; }
    public Recovery getRecovery() { return recovery; }
    public Cost getCost() { return cost; }
    public Stats getStats() { return stats; }
    public Notify getNotify() { return notify; }
    public Chaos getChaos() { return chaos; }
    public Records getRecords() { return records; }

    /** Connection to Docker, through the socket proxy. */
    public static class Docker {
        /** The socket proxy's address. The orchestrator never touches the Docker socket itself (SEC-01). */
        private String url = "http://socket-proxy:2375";
        /** Docker API version used in every request path. 1.41 works with Docker 20.10 and later. */
        private String apiVersion = "v1.41";
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getApiVersion() { return apiVersion; }
        public void setApiVersion(String apiVersion) { this.apiVersion = apiVersion; }
    }

    /** Where to send the healthy-replica list. */
    public static class Gateway {
        private String controlUrl = "http://gateway:8081";
        /** How often the full list is sent even when nothing changed, to correct any drift. */
        private long syncIntervalMs = 5000;
        public String getControlUrl() { return controlUrl; }
        public void setControlUrl(String controlUrl) { this.controlUrl = controlUrl; }
        public long getSyncIntervalMs() { return syncIntervalMs; }
        public void setSyncIntervalMs(long syncIntervalMs) { this.syncIntervalMs = syncIntervalMs; }
    }

    /** Tokens, dashboard users and lock-out. Secrets come from .env, never from this file. */
    public static class Security {
        /** Shared with the gateway: protects /internal endpoints on both sides. */
        private String controlToken = "";
        /** For tools that read the status API without logging in (header X-Api-Token). Empty disables it. */
        private String apiToken = "";
        private String adminUser = "admin";
        private String adminPassword = "";
        /** Optional read-only dashboard user. Empty password disables it. */
        private String viewerUser = "viewer";
        private String viewerPassword = "";
        private int lockoutFailures = 5;
        private int lockoutMinutes = 15;
        /** Refuse web requests that arrive on the app network, so a broken-into service cannot reach the API (SEC-04). */
        private boolean rejectAppNetwork = true;
        public String getControlToken() { return controlToken; }
        public void setControlToken(String controlToken) { this.controlToken = controlToken; }
        public String getApiToken() { return apiToken; }
        public void setApiToken(String apiToken) { this.apiToken = apiToken; }
        public String getAdminUser() { return adminUser; }
        public void setAdminUser(String adminUser) { this.adminUser = adminUser; }
        public String getAdminPassword() { return adminPassword; }
        public void setAdminPassword(String adminPassword) { this.adminPassword = adminPassword; }
        public String getViewerUser() { return viewerUser; }
        public void setViewerUser(String viewerUser) { this.viewerUser = viewerUser; }
        public String getViewerPassword() { return viewerPassword; }
        public void setViewerPassword(String viewerPassword) { this.viewerPassword = viewerPassword; }
        public int getLockoutFailures() { return lockoutFailures; }
        public void setLockoutFailures(int lockoutFailures) { this.lockoutFailures = lockoutFailures; }
        public int getLockoutMinutes() { return lockoutMinutes; }
        public void setLockoutMinutes(int lockoutMinutes) { this.lockoutMinutes = lockoutMinutes; }
        public boolean isRejectAppNetwork() { return rejectAppNetwork; }
        public void setRejectAppNetwork(boolean rejectAppNetwork) { this.rejectAppNetwork = rejectAppNetwork; }
    }

    /** Health checks (Part 2.2). */
    public static class Checks {
        private long intervalMs = 2000;
        private long timeoutMs = 1000;
        /** Failed checks in a row before a replica is failed. */
        private int failedAfter = 3;
        /** Good checks in a row before a replica is healthy. */
        private int healthyAfter = 2;
        /** Only this much of a health answer is read (EC-06). */
        private int maxBodyBytes = 4096;
        private int threads = 16;
        public long getIntervalMs() { return intervalMs; }
        public void setIntervalMs(long intervalMs) { this.intervalMs = intervalMs; }
        public long getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(long timeoutMs) { this.timeoutMs = timeoutMs; }
        public int getFailedAfter() { return failedAfter; }
        public void setFailedAfter(int failedAfter) { this.failedAfter = failedAfter; }
        public int getHealthyAfter() { return healthyAfter; }
        public void setHealthyAfter(int healthyAfter) { this.healthyAfter = healthyAfter; }
        public int getMaxBodyBytes() { return maxBodyBytes; }
        public void setMaxBodyBytes(int maxBodyBytes) { this.maxBodyBytes = maxBodyBytes; }
        public int getThreads() { return threads; }
        public void setThreads(int threads) { this.threads = threads; }
    }

    /** How replica states are worked out (Part 6.2). */
    public static class Detector {
        private long tickMs = 1000;
        /** After the orchestrator starts, readings are collected but no action is taken (BP-03). */
        private int warmUpSeconds = 10;
        /** Used when a service has no selfheal.startup.grace label. */
        private int defaultStartupGraceSeconds = 30;
        private int degradedWindowSeconds = 10;
        /** Share of failed customer requests above which a replica is degraded. */
        private double degradedErrorRate = 0.20;
        /** Fewer requests than this in the window are too few to judge. */
        private int degradedMinRequests = 5;
        /** Health answers slower than the latency limit this many times in a row also mean degraded. */
        private int slowChecksInRow = 3;
        public long getTickMs() { return tickMs; }
        public void setTickMs(long tickMs) { this.tickMs = tickMs; }
        public int getWarmUpSeconds() { return warmUpSeconds; }
        public void setWarmUpSeconds(int warmUpSeconds) { this.warmUpSeconds = warmUpSeconds; }
        public int getDefaultStartupGraceSeconds() { return defaultStartupGraceSeconds; }
        public void setDefaultStartupGraceSeconds(int value) { this.defaultStartupGraceSeconds = value; }
        public int getDegradedWindowSeconds() { return degradedWindowSeconds; }
        public void setDegradedWindowSeconds(int value) { this.degradedWindowSeconds = value; }
        public double getDegradedErrorRate() { return degradedErrorRate; }
        public void setDegradedErrorRate(double value) { this.degradedErrorRate = value; }
        public int getDegradedMinRequests() { return degradedMinRequests; }
        public void setDegradedMinRequests(int value) { this.degradedMinRequests = value; }
        public int getSlowChecksInRow() { return slowChecksInRow; }
        public void setSlowChecksInRow(int value) { this.slowChecksInRow = value; }
    }

    /** The three brakes (Part 6.3). */
    public static class Brakes {
        /** More than this share of all replicas broken within the window engages the shared-failure brake. */
        private double sharedFraction = 1.0 / 3.0;
        private int sharedWindowSeconds = 10;
        /** The brake releases after the share stays below the limit this long. */
        private int sharedReleaseSeconds = 60;
        /** A single broken replica is never a shared cause, however small the system. */
        private int sharedMinReplicas = 2;
        private int crashLoopRestarts = 3;
        private int crashLoopWindowMinutes = 5;
        /** Slow-leak alert: this many restarts of one replica within the trend window (EC-32). */
        private int trendRestarts = 4;
        private int trendWindowHours = 24;
        public double getSharedFraction() { return sharedFraction; }
        public void setSharedFraction(double value) { this.sharedFraction = value; }
        public int getSharedWindowSeconds() { return sharedWindowSeconds; }
        public void setSharedWindowSeconds(int value) { this.sharedWindowSeconds = value; }
        public int getSharedReleaseSeconds() { return sharedReleaseSeconds; }
        public void setSharedReleaseSeconds(int value) { this.sharedReleaseSeconds = value; }
        public int getSharedMinReplicas() { return sharedMinReplicas; }
        public void setSharedMinReplicas(int value) { this.sharedMinReplicas = value; }
        public int getCrashLoopRestarts() { return crashLoopRestarts; }
        public void setCrashLoopRestarts(int value) { this.crashLoopRestarts = value; }
        public int getCrashLoopWindowMinutes() { return crashLoopWindowMinutes; }
        public void setCrashLoopWindowMinutes(int value) { this.crashLoopWindowMinutes = value; }
        public int getTrendRestarts() { return trendRestarts; }
        public void setTrendRestarts(int value) { this.trendRestarts = value; }
        public int getTrendWindowHours() { return trendWindowHours; }
        public void setTrendWindowHours(int value) { this.trendWindowHours = value; }
    }

    /** How repairs run (Part 6.4). */
    public static class Recovery {
        /** Wait after removing a running replica from routing, so requests in progress finish (EC-15). */
        private int drainSeconds = 5;
        /** Seconds Docker waits for a clean stop before killing. */
        private int stopTimeoutSeconds = 10;
        /** A repair has start-up grace plus this many seconds to produce a healthy replica. */
        private int extraSecondsAfterGrace = 30;
        /** Attempts per incident before the replica is marked needs-attention. */
        private int maxAttempts = 3;
        /** Reroute is possible only when a healthy sibling's CPU is below this. */
        private double rerouteMaxSiblingCpu = 70.0;
        private int threads = 8;
        public int getDrainSeconds() { return drainSeconds; }
        public void setDrainSeconds(int value) { this.drainSeconds = value; }
        public int getStopTimeoutSeconds() { return stopTimeoutSeconds; }
        public void setStopTimeoutSeconds(int value) { this.stopTimeoutSeconds = value; }
        public int getExtraSecondsAfterGrace() { return extraSecondsAfterGrace; }
        public void setExtraSecondsAfterGrace(int value) { this.extraSecondsAfterGrace = value; }
        public int getMaxAttempts() { return maxAttempts; }
        public void setMaxAttempts(int value) { this.maxAttempts = value; }
        public double getRerouteMaxSiblingCpu() { return rerouteMaxSiblingCpu; }
        public void setRerouteMaxSiblingCpu(double value) { this.rerouteMaxSiblingCpu = value; }
        public int getThreads() { return threads; }
        public void setThreads(int value) { this.threads = value; }
    }

    /**
     * The cost model (Part 6.5): E[C(s,a)] = R(a) + w_s x d x T(s,a) + (1 - p(s,a)) x F_s,
     * with F_s = w_s x d x failurePenaltySeconds.
     */
    public static class Cost {
        /** d: cost of one second of downtime for a weight-1 service. */
        private double downtimeCostPerSecond = 1.0;
        /** F_s is the cost of this many seconds of downtime of the service. */
        private double failurePenaltySeconds = 30.0;
        private final ActionCost reroute = new ActionCost(1.0, 2.0, 0.95);
        private final ActionCost restart = new ActionCost(5.0, 20.0, 0.90);
        private final ActionCost replace = new ActionCost(8.0, 24.0, 0.90);
        /** Replace's first time estimate is the restart estimate plus this. */
        private double replaceExtraSeconds = 4.0;
        public double getDowntimeCostPerSecond() { return downtimeCostPerSecond; }
        public void setDowntimeCostPerSecond(double value) { this.downtimeCostPerSecond = value; }
        public double getFailurePenaltySeconds() { return failurePenaltySeconds; }
        public void setFailurePenaltySeconds(double value) { this.failurePenaltySeconds = value; }
        public ActionCost getReroute() { return reroute; }
        public ActionCost getRestart() { return restart; }
        public ActionCost getReplace() { return replace; }
        public double getReplaceExtraSeconds() { return replaceExtraSeconds; }
        public void setReplaceExtraSeconds(double value) { this.replaceExtraSeconds = value; }
    }

    /** Starting values for one action, used until real repairs have been measured. */
    public static class ActionCost {
        /** R(a): resource cost of the action. */
        private double resource;
        /** First guess of T(s,a), in seconds, before anything was measured. */
        private double initialSeconds;
        /** First guess of p(s,a). */
        private double initialSuccess;
        public ActionCost() {
        }
        public ActionCost(double resource, double initialSeconds, double initialSuccess) {
            this.resource = resource;
            this.initialSeconds = initialSeconds;
            this.initialSuccess = initialSuccess;
        }
        public double getResource() { return resource; }
        public void setResource(double value) { this.resource = value; }
        public double getInitialSeconds() { return initialSeconds; }
        public void setInitialSeconds(double value) { this.initialSeconds = value; }
        public double getInitialSuccess() { return initialSuccess; }
        public void setInitialSuccess(double value) { this.initialSuccess = value; }
    }

    /** CPU and memory readings. */
    public static class Stats {
        private long intervalMs = 5000;
        /** Memory above this share of the limit, three readings in a row, raises a trend alert. */
        private double memoryAlertFraction = 0.90;
        public long getIntervalMs() { return intervalMs; }
        public void setIntervalMs(long value) { this.intervalMs = value; }
        public double getMemoryAlertFraction() { return memoryAlertFraction; }
        public void setMemoryAlertFraction(double value) { this.memoryAlertFraction = value; }
    }

    /** Alerts. */
    public static class Notify {
        private boolean emailEnabled = true;
        private String emailFrom = "selfheal@localhost";
        private List<String> emailTo = new ArrayList<>(List.of("ops@localhost"));
        /** Link put in emails; emails never contain internal details (SEC-14). */
        private String dashboardUrl = "http://localhost:9090";
        /** At most one email per service in this many seconds; alerts in between are grouped. */
        private int emailGroupSeconds = 60;
        /** Unsent emails are retried for this long (BP-10). */
        private int emailRetryHours = 24;
        /** The same alert for the same replica is not repeated within this many seconds. */
        private int dedupSeconds = 60;
        public boolean isEmailEnabled() { return emailEnabled; }
        public void setEmailEnabled(boolean value) { this.emailEnabled = value; }
        public String getEmailFrom() { return emailFrom; }
        public void setEmailFrom(String value) { this.emailFrom = value; }
        public List<String> getEmailTo() { return emailTo; }
        public void setEmailTo(List<String> value) { this.emailTo = value; }
        public String getDashboardUrl() { return dashboardUrl; }
        public void setDashboardUrl(String value) { this.dashboardUrl = value; }
        public int getEmailGroupSeconds() { return emailGroupSeconds; }
        public void setEmailGroupSeconds(int value) { this.emailGroupSeconds = value; }
        public int getEmailRetryHours() { return emailRetryHours; }
        public void setEmailRetryHours(int value) { this.emailRetryHours = value; }
        public int getDedupSeconds() { return dedupSeconds; }
        public void setDedupSeconds(int value) { this.dedupSeconds = value; }
    }

    /** Breaking replicas on purpose, for tests and demos only (SEC-08). */
    public static class Chaos {
        private boolean enabled = false;
        /** Sent to the demo services' /fault endpoints. Must match FAULT_TOKEN in their settings. */
        private String faultToken = "";
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean value) { this.enabled = value; }
        public String getFaultToken() { return faultToken; }
        public void setFaultToken(String value) { this.faultToken = value; }
    }

    /** The records database and how long rows are kept. */
    public static class Records {
        /** false keeps records in memory only; useful for a quick trial without records-db. */
        private boolean enabled = true;
        private int decisionsDays = 90;
        private int journalDays = 30;
        private int restartsDays = 30;
        private int alertsDays = 90;
        private int minuteSummaryDays = 14;
        private int deploymentsDays = 90;
        private int auditDays = 365;
        private int capturedLogsDays = 14;
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean value) { this.enabled = value; }
        public int getDecisionsDays() { return decisionsDays; }
        public void setDecisionsDays(int value) { this.decisionsDays = value; }
        public int getJournalDays() { return journalDays; }
        public void setJournalDays(int value) { this.journalDays = value; }
        public int getRestartsDays() { return restartsDays; }
        public void setRestartsDays(int value) { this.restartsDays = value; }
        public int getAlertsDays() { return alertsDays; }
        public void setAlertsDays(int value) { this.alertsDays = value; }
        public int getMinuteSummaryDays() { return minuteSummaryDays; }
        public void setMinuteSummaryDays(int value) { this.minuteSummaryDays = value; }
        public int getDeploymentsDays() { return deploymentsDays; }
        public void setDeploymentsDays(int value) { this.deploymentsDays = value; }
        public int getAuditDays() { return auditDays; }
        public void setAuditDays(int value) { this.auditDays = value; }
        public int getCapturedLogsDays() { return capturedLogsDays; }
        public void setCapturedLogsDays(int value) { this.capturedLogsDays = value; }
    }
}
