package io.devflow.ai.internal.config;

import io.devflow.ai.internal.llm.AiFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

/**
 * LLM client settings for the AI service module (T-030). Bound to prefix {@code devflow.ai}.
 *
 * <p>{@code AI_PROVIDER} selects the chat provider: {@code deterministic} (default, offline), {@code gemini}
 * or {@code openai}. Each provider keeps its own key, model and endpoint, so switching environments
 * changes one variable. A selected provider without a key falls back to the deterministic model unless
 * {@code AI_REQUIRE_PROVIDER=true}, which makes startup fail instead.
 */
@Component
@Validated
@ConfigurationProperties(prefix = "devflow.ai")
public class AiProperties {

    /** Chat providers the AI module can build a {@code ChatModel} for. */
    public enum Provider {
        DETERMINISTIC, GEMINI, OPENAI
    }

    /** Maximum character length of an optional per-feature model override. */
    public static final int MAX_MODEL_LENGTH = 128;

    /** Disallows whitespace and control characters while permitting empty (unset) overrides. */
    public static final String MODEL_PATTERN = "^[^\\s\\p{Cntrl}]*$";

    static final String MODEL_PATTERN_MESSAGE = "must not contain whitespace or control characters";

    /** Effective chat options resolved for a single {@link AiFeature} invocation (T-081). */
    public record ResolvedFeatureOptions(String model, double temperature, int maxTokens) {
    }

    /** Selected chat provider; an unknown value fails binding at startup. */
    @NotNull
    private Provider provider = Provider.DETERMINISTIC;

    /** When true, startup fails if the selected provider cannot be used (deterministic included). */
    private boolean requireProvider;

    /** Zone of the dates in answers to callers that name none, such as the MCP tools. */
    @NotNull
    private ZoneId defaultTimeZone = ZoneId.of("UTC");

    @Valid
    private final Chat chat = new Chat();

    @Valid
    private final ProviderEndpoint openai = new ProviderEndpoint(
            "https://api.openai.com", "/v1/chat/completions", "gpt-4o-mini");

    @Valid
    private final ProviderEndpoint gemini = new ProviderEndpoint(
            "https://generativelanguage.googleapis.com", "/v1beta/openai/chat/completions",
            "gemini-3.5-flash-lite");

    @Valid
    private final Resilience resilience = new Resilience();

    @Valid
    private final RateLimit rateLimit = new RateLimit();

    @Valid
    private final Breakdown breakdown = new Breakdown();

    @Valid
    private final Qa qa = new Qa();

    private final ProjectAsk projectAsk = new ProjectAsk();
    private final TaskHelp taskHelp = new TaskHelp();
    private final Planning planning = new Planning();

    @Valid
    private final CiSummary ciSummary = new CiSummary();

    @Valid
    private final Embedding embedding = new Embedding();

    @Valid
    private final SuggestedFix suggestedFix = new SuggestedFix();

    @Valid
    private final AiChecklist aiChecklist = new AiChecklist();

    @Valid
    private final TaskSummary taskSummary = new TaskSummary();

    @Valid
    private final BoardDraft boardDraft = new BoardDraft();

    @Valid
    private final Mcp mcp = new Mcp();

    @Valid
    private final Risk risk = new Risk();

    @Valid
    private final RiskLabels riskLabels = new RiskLabels();

    private final AutoAnalysis autoAnalysis = new AutoAnalysis();

    public Provider getProvider() {
        return provider;
    }

    public void setProvider(Provider provider) {
        this.provider = provider;
    }

    public ZoneId getDefaultTimeZone() {
        return defaultTimeZone;
    }

    public void setDefaultTimeZone(ZoneId defaultTimeZone) {
        this.defaultTimeZone = defaultTimeZone;
    }

    public boolean isRequireProvider() {
        return requireProvider;
    }

    public void setRequireProvider(boolean requireProvider) {
        this.requireProvider = requireProvider;
    }

    public Chat getChat() {
        return chat;
    }

    public ProviderEndpoint getOpenai() {
        return openai;
    }

    public ProviderEndpoint getGemini() {
        return gemini;
    }

    /** Endpoint settings of a remote provider; {@code null} for {@link Provider#DETERMINISTIC}. */
    public ProviderEndpoint endpoint(Provider selected) {
        return switch (selected) {
            case OPENAI -> openai;
            case GEMINI -> gemini;
            case DETERMINISTIC -> null;
        };
    }

    public Resilience getResilience() {
        return resilience;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public Breakdown getBreakdown() {
        return breakdown;
    }

    public Qa getQa() {
        return qa;
    }

    public Mcp getMcp() {
        return mcp;
    }

    public CiSummary getCiSummary() {
        return ciSummary;
    }

    public Embedding getEmbedding() {
        return embedding;
    }

    public SuggestedFix getSuggestedFix() {
        return suggestedFix;
    }

    public AiChecklist getAiChecklist() {
        return aiChecklist;
    }

    public TaskSummary getTaskSummary() {
        return taskSummary;
    }

    public BoardDraft getBoardDraft() {
        return boardDraft;
    }

    public Risk getRisk() {
        return risk;
    }

    public RiskLabels getRiskLabels() {
        return riskLabels;
    }

    /** Deadline-risk labels on task cards and in the project panel (ai-deadline-risk-labels). */
    public static class RiskLabels {

        /** {@code DEVFLOW_AI_RISK_LABELS_ENABLED}: off, the route answers 404 and neither the board nor the panel shows risks. */
        private boolean enabled;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public AutoAnalysis getAutoAnalysis() {
        return autoAnalysis;
    }

    public ProjectAsk getProjectAsk() {
        return projectAsk;
    }

    public TaskHelp getTaskHelp() {
        return taskHelp;
    }

    public Planning getPlanning() {
        return planning;
    }

    /** Plans that look for similar tasks and ask back first. Off: the earlier breakdown. */
    public static class Planning {
        private boolean enabled;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /** What blocks a task without AI, a shared summary and a checklist that knows the task. Off: the earlier assistant. */
    public static class TaskHelp {
        private boolean enabled;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /** Project questions answered by rules first. Off keeps the earlier chat answers. */
    public static class ProjectAsk {
        private boolean enabled;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /** Analyses of failed CI runs without a request (ci-ai-flow-redesign). */
    public static class AutoAnalysis {

        /** {@code DEVFLOW_AI_AUTO_ANALYSIS_ENABLED}: the operator's switch for the whole installation. */
        private boolean enabled;

        /** The thread that works through the stored analyses, also those that people ask for. */
        private boolean worker = true;

        private Duration pollInterval = Duration.ofSeconds(2);

        /** {@code DEVFLOW_AI_CI_LEVELS_ENABLED}: analyses from the evidence of the log, with a level set by code. */
        private boolean levelsEnabled;

        public boolean isLevelsEnabled() {
            return levelsEnabled;
        }

        public void setLevelsEnabled(boolean levelsEnabled) {
            this.levelsEnabled = levelsEnabled;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isWorker() {
            return worker;
        }

        public void setWorker(boolean worker) {
            this.worker = worker;
        }

        public Duration getPollInterval() {
            return pollInterval;
        }

        public void setPollInterval(Duration pollInterval) {
            this.pollInterval = pollInterval;
        }
    }

    /**
     * Resolves the effective model, temperature, and completion-token cap for {@code feature}.
     *
     * <p>Blank per-feature {@code model} overrides fall back to {@code providerDefaultModel}.
     * {@code callerTemperature} takes precedence over the feature override, which in turn overrides
     * {@code devflow.ai.chat.temperature}. When {@code callerMaxTokens} is {@code null},
     * {@code devflow.ai.chat.max-tokens} is preserved (feature services pass their own
     * {@code maxOutputTokens} explicitly).
     */
    public ResolvedFeatureOptions resolveFeatureOptions(AiFeature feature, String providerDefaultModel,
            Integer callerMaxTokens, Double callerTemperature) {
        Objects.requireNonNull(feature, "feature");
        String featureModel = switch (feature) {
            case CHAT -> chat.getModel();
            case TASK_BREAKDOWN -> breakdown.getModel();
            case CI_SUMMARY -> ciSummary.getModel();
            case PROJECT_QA, PROJECT_FILTER, PROJECT_EXPLANATION -> qa.getModel();
            case SUGGESTED_FIX -> suggestedFix.getModel();
            case AI_CHECKLIST -> aiChecklist.getModel();
            case TASK_SUMMARY -> taskSummary.getModel();
            case BOARD_DRAFT -> boardDraft.getModel();
        };
        String resolvedModel = StringUtils.hasText(featureModel)
                ? featureModel.trim()
                : (providerDefaultModel != null ? providerDefaultModel.trim() : null);

        Double featureTemperature = switch (feature) {
            case CHAT -> null;
            case TASK_BREAKDOWN -> breakdown.getTemperature();
            case CI_SUMMARY -> ciSummary.getTemperature();
            case PROJECT_QA, PROJECT_FILTER, PROJECT_EXPLANATION -> qa.getTemperature();
            case SUGGESTED_FIX -> suggestedFix.getTemperature();
            case AI_CHECKLIST -> aiChecklist.getTemperature();
            case TASK_SUMMARY -> taskSummary.getTemperature();
            case BOARD_DRAFT -> boardDraft.getTemperature();
        };
        double resolvedTemperature = callerTemperature != null
                ? callerTemperature
                : (featureTemperature != null ? featureTemperature : chat.getTemperature());
        int resolvedMaxTokens = callerMaxTokens != null ? callerMaxTokens : chat.getMaxTokens();
        return new ResolvedFeatureOptions(resolvedModel, resolvedTemperature, resolvedMaxTokens);
    }

    /**
     * Deadline risk detection (T-037, design D2/D5). The scan runs on {@code devflow.ai.risk.cron} (UTC) and the
     * completion-pace purge on {@code devflow.ai.risk.pace-purge-cron}; both are read by {@code @Scheduled}, and
     * {@code "-"} turns a schedule off.
     */
    public static class Risk {

        /** {@code AI_RISK_SCAN_ENABLED}: when false the scan does nothing and publishes nothing. */
        private boolean enabled = true;

        /** Scan schedule (Spring cron, UTC); documented here, read by the scan job's {@code @Scheduled}. */
        @NotBlank
        private String cron = "0 15 * * * *";

        /** Completion-pace purge schedule (Spring cron, UTC). */
        @NotBlank
        private String pacePurgeCron = "0 40 3 * * *";

        /** TODO tasks due within this are HIGH; IN_PROGRESS / IN_REVIEW tasks due within it are MEDIUM. */
        @NotNull
        private Duration highWithin = Duration.ofHours(24);

        /** TODO tasks due within this are MEDIUM. */
        @NotNull
        private Duration mediumWithinTodo = Duration.ofHours(72);

        /** Tasks due later than this are not evaluated; also the period of the pace-based LOW rule. */
        @NotNull
        private Duration lookAhead = Duration.ofDays(7);

        /** Tasks overdue for longer than this are no longer evaluated. */
        @NotNull
        private Duration overdueLookback = Duration.ofDays(3);

        /** Trailing period over which a workspace's completions are counted. */
        @NotNull
        private Duration paceWindow = Duration.ofDays(14);

        /** A task in progress or in review with at least this many points is at least MEDIUM when due early. */
        @Min(1)
        @Max(1000)
        private int largePoints = 5;

        /** A large or urgent task due within this many calendar days in the reader's zone is at least MEDIUM. */
        @Min(0)
        @Max(365)
        private int earlyDays = 3;

        /** Completion-pace rows older than this are purged. */
        @NotNull
        private Duration paceRetention = Duration.ofDays(30);

        /** Most tasks one scan reads and evaluates; the rest wait for the next run. */
        @Min(1)
        @Max(1000)
        private int maxTasksPerRun = 500;

        /** A scan stops evaluating once it has run this long. */
        @NotNull
        private Duration timeBudget = Duration.ofSeconds(30);

        /** Thresholds must be positive and nested: high-within &lt;= medium-within-todo &lt;= look-ahead. */
        @AssertTrue(message = "devflow.ai.risk thresholds must be positive and nested")
        public boolean isThresholdOrderValid() {
            if (highWithin == null || mediumWithinTodo == null || lookAhead == null || overdueLookback == null
                    || paceWindow == null || paceRetention == null || timeBudget == null) {
                return true; // reported by @NotNull
            }
            return positive(highWithin) && positive(overdueLookback) && positive(timeBudget) && positive(paceWindow)
                    && highWithin.compareTo(mediumWithinTodo) <= 0 && mediumWithinTodo.compareTo(lookAhead) <= 0
                    && paceRetention.compareTo(paceWindow) >= 0;
        }

        private static boolean positive(Duration value) {
            return !value.isNegative() && !value.isZero();
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getCron() {
            return cron;
        }

        public void setCron(String cron) {
            this.cron = cron;
        }

        public String getPacePurgeCron() {
            return pacePurgeCron;
        }

        public void setPacePurgeCron(String pacePurgeCron) {
            this.pacePurgeCron = pacePurgeCron;
        }

        public Duration getHighWithin() {
            return highWithin;
        }

        public void setHighWithin(Duration highWithin) {
            this.highWithin = highWithin;
        }

        public Duration getMediumWithinTodo() {
            return mediumWithinTodo;
        }

        public void setMediumWithinTodo(Duration mediumWithinTodo) {
            this.mediumWithinTodo = mediumWithinTodo;
        }

        public Duration getLookAhead() {
            return lookAhead;
        }

        public void setLookAhead(Duration lookAhead) {
            this.lookAhead = lookAhead;
        }

        public Duration getOverdueLookback() {
            return overdueLookback;
        }

        public void setOverdueLookback(Duration overdueLookback) {
            this.overdueLookback = overdueLookback;
        }

        public Duration getPaceWindow() {
            return paceWindow;
        }

        public void setPaceWindow(Duration paceWindow) {
            this.paceWindow = paceWindow;
        }

        public int getLargePoints() {
            return largePoints;
        }

        public void setLargePoints(int largePoints) {
            this.largePoints = largePoints;
        }

        public int getEarlyDays() {
            return earlyDays;
        }

        public void setEarlyDays(int earlyDays) {
            this.earlyDays = earlyDays;
        }

        public Duration getPaceRetention() {
            return paceRetention;
        }

        public void setPaceRetention(Duration paceRetention) {
            this.paceRetention = paceRetention;
        }

        public int getMaxTasksPerRun() {
            return maxTasksPerRun;
        }

        public void setMaxTasksPerRun(int maxTasksPerRun) {
            this.maxTasksPerRun = maxTasksPerRun;
        }

        public Duration getTimeBudget() {
            return timeBudget;
        }

        public void setTimeBudget(Duration timeBudget) {
            this.timeBudget = timeBudget;
        }
    }

    /** Per-user token bucket shared by all AI features (each call consumes one token). */
    public static class RateLimit {

        @Min(1)
        private long capacity = 10;

        @NotNull
        private Duration period = Duration.ofMinutes(10);

        public long getCapacity() {
            return capacity;
        }

        public void setCapacity(long capacity) {
            this.capacity = capacity;
        }

        public Duration getPeriod() {
            return period;
        }

        public void setPeriod(Duration period) {
            this.period = period;
        }
    }

    /** Task breakdown proposals (T-032, T-081). */
    public static class Breakdown {

        /** Optional model override within the active provider; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Sampling temperature for the initial breakdown attempt (null inherits {@code chat.temperature}). */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature = 0.1;

        /** Sampling temperature for validator-feedback repair attempts (null inherits {@link #temperature}). */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double repairTemperature = 0.0;

        /** Completion-token cap; a 5-subtask answer with checklists needs more than the chat default. */
        @Min(256)
        @Max(16384)
        private int maxOutputTokens = 2048;

        /** Model calls per request when the answer is malformed or invalid (1 = no second try). */
        @Min(1)
        @Max(3)
        private int maxOutputAttempts = 2;

        /** Include 2 compact few-shot exemplars on the initial attempt (off by default per T-081 ablation). */
        private boolean fewShotEnabled;

        /** Include active workspace task titles as untrusted backlog context (off by default; unbenchmarked). */
        private boolean backlogContextEnabled;

        /** Maximum active workspace task titles included when {@link #backlogContextEnabled} is true. */
        @Min(1)
        @Max(50)
        private int backlogContextMaxTasks = 10;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public Double getRepairTemperature() {
            return repairTemperature;
        }

        public void setRepairTemperature(Double repairTemperature) {
            this.repairTemperature = repairTemperature;
        }

        public int getMaxOutputTokens() {
            return maxOutputTokens;
        }

        public void setMaxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
        }

        public int getMaxOutputAttempts() {
            return maxOutputAttempts;
        }

        public void setMaxOutputAttempts(int maxOutputAttempts) {
            this.maxOutputAttempts = maxOutputAttempts;
        }

        public boolean isFewShotEnabled() {
            return fewShotEnabled;
        }

        public void setFewShotEnabled(boolean fewShotEnabled) {
            this.fewShotEnabled = fewShotEnabled;
        }

        public boolean isBacklogContextEnabled() {
            return backlogContextEnabled;
        }

        public void setBacklogContextEnabled(boolean backlogContextEnabled) {
            this.backlogContextEnabled = backlogContextEnabled;
        }

        public int getBacklogContextMaxTasks() {
            return backlogContextMaxTasks;
        }

        public void setBacklogContextMaxTasks(int backlogContextMaxTasks) {
            this.backlogContextMaxTasks = backlogContextMaxTasks;
        }
    }

    /**
     * Suggested-fix remediations (T-060 D3): one structured answer per failed CI attempt, bounded by the field caps in
     * {@link io.devflow.ai.api.SuggestedFix}.
     */
    public static class SuggestedFix {

        /** Optional model override within the active provider; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Optional sampling temperature override; {@code null} inherits {@code devflow.ai.chat.temperature}. */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature;

        /** Completion-token cap; a summary, up to 8 steps and a diff need more than the chat default. */
        @Min(256)
        @Max(16384)
        private int maxOutputTokens = 2048;

        /** Model calls per request when the answer is malformed or invalid (1 = no second try). */
        @Min(1)
        @Max(3)
        private int maxOutputAttempts = 2;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public int getMaxOutputTokens() {
            return maxOutputTokens;
        }

        public void setMaxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
        }

        public int getMaxOutputAttempts() {
            return maxOutputAttempts;
        }

        public void setMaxOutputAttempts(int maxOutputAttempts) {
            this.maxOutputAttempts = maxOutputAttempts;
        }
    }

    /**
     * AI checklist proposals (T-060 D2): 1-10 short items grounded on the task and its optional CI summary, so a
     * smaller completion budget than a remediation suffices.
     */
    public static class AiChecklist {

        /** Optional model override within the active provider; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Optional sampling temperature override; {@code null} inherits {@code devflow.ai.chat.temperature}. */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature;

        /** Completion-token cap; ten checklist items fit well inside the chat default. */
        @Min(128)
        @Max(16384)
        private int maxOutputTokens = 1024;

        /** Model calls per request when the answer is malformed or invalid (1 = no second try). */
        @Min(1)
        @Max(3)
        private int maxOutputAttempts = 2;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public int getMaxOutputTokens() {
            return maxOutputTokens;
        }

        public void setMaxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
        }

        public int getMaxOutputAttempts() {
            return maxOutputAttempts;
        }

        public void setMaxOutputAttempts(int maxOutputAttempts) {
            this.maxOutputAttempts = maxOutputAttempts;
        }
    }

    /**
     * AI card comment and Git/CI summarizer (T-073): bounded 4-section structured summary, read-only.
     */
    public static class TaskSummary {

        /** Optional model override within the active provider; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Optional sampling temperature override; {@code null} inherits {@code devflow.ai.chat.temperature}. */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature;

        /** Completion-token cap; a 4-section summary with bounded bullets fits comfortably in 1024 tokens. */
        @Min(128)
        @Max(16384)
        private int maxOutputTokens = 1024;

        /** Model calls per request when the answer is malformed or invalid (1 = no second try). */
        @Min(1)
        @Max(3)
        private int maxOutputAttempts = 2;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public int getMaxOutputTokens() {
            return maxOutputTokens;
        }

        public void setMaxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
        }

        public int getMaxOutputAttempts() {
            return maxOutputAttempts;
        }

        public void setMaxOutputAttempts(int maxOutputAttempts) {
            this.maxOutputAttempts = maxOutputAttempts;
        }
    }

    /**
     * AI board draft generator (T-073): 2-6 columns with status categories and 1-12 starter tasks, read-only.
     */
    public static class BoardDraft {

        /** Optional model override within the active provider; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Optional sampling temperature override; {@code null} inherits {@code devflow.ai.chat.temperature}. */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature;

        /** Completion-token cap; a max-size 6-column / 12-task board draft needs headroom beyond 1024 tokens. */
        @Min(256)
        @Max(16384)
        private int maxOutputTokens = 2048;

        /** Model calls per request when the answer is malformed or invalid (1 = no second try). */
        @Min(1)
        @Max(3)
        private int maxOutputAttempts = 2;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public int getMaxOutputTokens() {
            return maxOutputTokens;
        }

        public void setMaxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
        }

        public int getMaxOutputAttempts() {
            return maxOutputAttempts;
        }

        public void setMaxOutputAttempts(int maxOutputAttempts) {
            this.maxOutputAttempts = maxOutputAttempts;
        }
    }

    /** MCP server for AI coding agents (T-035). */
    public static class Mcp {
        /** Upper bound on open MCP sessions overall; when reached, new streams are refused with 503. */
        @Min(1)
        @Max(1_000_000)
        private long maxSessions = 10_000;

        /** Open MCP sessions per user; opening one more closes the binding of that user's oldest session. */
        @Min(1)
        @Max(1_000)
        private int maxSessionsPerUser = 20;

        /** A session binding with no message for this long is forgotten; its owner must reconnect. */
        @NotNull
        private Duration sessionIdleTtl = Duration.ofDays(7);

        public long getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(long maxSessions) {
            this.maxSessions = maxSessions;
        }

        public int getMaxSessionsPerUser() {
            return maxSessionsPerUser;
        }

        public void setMaxSessionsPerUser(int maxSessionsPerUser) {
            this.maxSessionsPerUser = maxSessionsPerUser;
        }

        public Duration getSessionIdleTtl() {
            return sessionIdleTtl;
        }

        public void setSessionIdleTtl(Duration sessionIdleTtl) {
            this.sessionIdleTtl = sessionIdleTtl;
        }
    }

    /** CI failure log summarization (T-031, T-080, T-081). */
    public static class CiSummary {

        /** Optional model override within the active provider; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Sampling temperature for CI failure summarization (null inherits {@code chat.temperature}). */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature = 0.0;

        /** Maximum raw CI log window in KB around errors sent to LLM. */
        @Min(1)
        @Max(1024)
        private int maxLogSizeKb = 32;

        /** Target character budget for the reduced CI log (capped dynamically by {@code chat.max-prompt-chars}). */
        @Min(256)
        @Max(200_000)
        private int logBudgetChars = 9600;

        /** Upper bound on word count for CI failure summary. */
        @Min(10)
        @Max(500)
        private int maxSummaryWords = 100;

        /** Completion token budget for CI summary. */
        @Min(64)
        @Max(4096)
        private int maxOutputTokens = 512;

        /** Total model calls per summary when output fails validation (1 = no retry, 2 = one repair retry). */
        @Min(1)
        @Max(3)
        private int maxOutputAttempts = 2;

        /** Maximum character budget for the extracted {@code [VERIFIED LOG SIGNALS]} block (0 disables it). */
        @Min(0)
        @Max(4000)
        private int maxSignalsChars = 960;

        /** Additional regex patterns to redact sensitive secrets from CI logs. */
        private List<String> secretPatterns = new ArrayList<>();

        /** HTTPS hostnames allowed when fetching external CI logs (SSRF protection). */
        private List<String> allowedLogHosts = new ArrayList<>(List.of(
                "api.github.com",
                "pipelines.actions.githubusercontent.com",
                "objects.githubusercontent.com"
        ));

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public int getMaxLogSizeKb() {
            return maxLogSizeKb;
        }

        public void setMaxLogSizeKb(int maxLogSizeKb) {
            this.maxLogSizeKb = maxLogSizeKb;
        }

        public int getLogBudgetChars() {
            return logBudgetChars;
        }

        public void setLogBudgetChars(int logBudgetChars) {
            this.logBudgetChars = logBudgetChars;
        }

        public int getMaxSummaryWords() {
            return maxSummaryWords;
        }

        public void setMaxSummaryWords(int maxSummaryWords) {
            this.maxSummaryWords = maxSummaryWords;
        }

        public int getMaxOutputTokens() {
            return maxOutputTokens;
        }

        public void setMaxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
        }

        public int getMaxOutputAttempts() {
            return maxOutputAttempts;
        }

        public void setMaxOutputAttempts(int maxOutputAttempts) {
            this.maxOutputAttempts = maxOutputAttempts;
        }

        public int getMaxSignalsChars() {
            return maxSignalsChars;
        }

        public void setMaxSignalsChars(int maxSignalsChars) {
            this.maxSignalsChars = maxSignalsChars;
        }

        public List<String> getSecretPatterns() {
            return secretPatterns;
        }

        public void setSecretPatterns(List<String> secretPatterns) {
            this.secretPatterns = secretPatterns != null ? new ArrayList<>(secretPatterns) : new ArrayList<>();
        }

        public List<String> getAllowedLogHosts() {
            return allowedLogHosts;
        }

        public void setAllowedLogHosts(List<String> allowedLogHosts) {
            this.allowedLogHosts = allowedLogHosts != null ? new ArrayList<>(allowedLogHosts) : new ArrayList<>();
        }
    }

    /**
     * Independent embedding provider settings for CI failure clustering (T-080), decoupled from the chat
     * {@link #provider} so clustering works when chat uses Gemini or the deterministic fallback.
     */
    public static class Embedding {

        /** Supported embedding provider modes. */
        public enum EmbeddingProvider {
            NONE, OPENAI, OPENAI_COMPATIBLE
        }

        /** Selected embedding provider; {@link EmbeddingProvider#NONE} disables outbound embedding calls. */
        @NotNull
        private EmbeddingProvider provider = EmbeddingProvider.NONE;

        /** Scheme, host, and optional base path of the embedding endpoint. */
        private String baseUrl = "https://api.openai.com";

        /** Secret; never logged. */
        private String apiKey = "";

        /** Embedding model identifier sent to the provider. */
        private String model = "text-embedding-3-small";

        /** Expected embedding vector dimension (right-zero-padded into {@code vector(1536)} when &lt; 1536). */
        @Min(1)
        @Max(1536)
        private int dimensions = 1536;

        /** Default cosine similarity threshold shared as fallback by {@code devflow.gitci.clustering.threshold}. */
        @DecimalMin("-1.0")
        @DecimalMax("1.0")
        private double threshold = 0.85;

        /** Whether to include the {@code dimensions} field in the embedding request JSON body. */
        private boolean sendDimensions = true;

        /** Total per-request HTTP deadline including response body consumption. */
        @NotNull
        private Duration timeout = Duration.ofSeconds(5);

        /** Deadline must be strictly positive (null is reported by {@code @NotNull}). */
        @AssertTrue(message = "devflow.ai.embedding.timeout must be positive")
        public boolean isTimeoutPositive() {
            return timeout == null || (!timeout.isNegative() && !timeout.isZero());
        }

        public EmbeddingProvider getProvider() {
            return provider;
        }

        public void setProvider(EmbeddingProvider provider) {
            this.provider = provider;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getDimensions() {
            return dimensions;
        }

        public void setDimensions(int dimensions) {
            this.dimensions = dimensions;
        }

        public double getThreshold() {
            return threshold;
        }

        public void setThreshold(double threshold) {
            this.threshold = threshold;
        }

        public boolean isSendDimensions() {
            return sendDimensions;
        }

        public void setSendDimensions(boolean sendDimensions) {
            this.sendDimensions = sendDimensions;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }
    }

    /**
     * Grounded project Q&amp;A (T-033, T-082). Summary counts always cover every task; these limits only bound
     * the per-task list given to the model, which also stays within {@code chat.max-prompt-chars}.
     */
    public static class Qa {

        /** Grounding strictness for project Q&amp;A (T-082): {@code STRICT} enables Pass-2 NLI and full gap checks. */
        public enum AbstentionMode {
            STRICT, BALANCED
        }

        /** Optional model override within the active provider; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Sampling temperature for grounded project Q&amp;A (null inherits {@code chat.temperature}). */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature = 0.0;

        /** Most tasks listed one by one in the prompt; unfinished tasks are listed first. */
        @Min(1)
        @Max(1000)
        private int maxTasks = 150;

        /** Task titles longer than this are cut in the prompt. */
        @Min(20)
        @Max(255)
        private int maxTitleChars = 120;

        /** Character budget of the project data block (summary plus task list). */
        @Min(1000)
        @Max(400_000)
        private int maxContextChars = 10_000;

        /** People named in the summary; the rest are counted as one remainder. */
        @Min(1)
        @Max(200)
        private int maxAssignees = 30;

        /** Completion-token cap; 6-field grounded JSON with scratchpad requires 1024 tokens (T-082). */
        @Min(64)
        @Max(4096)
        private int maxOutputTokens = 1024;

        /** Model calls per request when the answer is empty or invalid (1 = no second try). */
        @Min(1)
        @Max(3)
        private int maxOutputAttempts = 2;

        /** Abstention policy ({@code strict} = strict gap audit + conditional Pass-2 NLI; {@code balanced} = relaxed gap audit). */
        @NotNull
        private AbstentionMode abstentionMode = AbstentionMode.STRICT;

        /** Completion-token cap for conditional Pass-2 NLI verification calls (T-082). */
        @Min(32)
        @Max(512)
        private int nliMaxTokens = 80;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public int getMaxTasks() {
            return maxTasks;
        }

        public void setMaxTasks(int maxTasks) {
            this.maxTasks = maxTasks;
        }

        public int getMaxTitleChars() {
            return maxTitleChars;
        }

        public void setMaxTitleChars(int maxTitleChars) {
            this.maxTitleChars = maxTitleChars;
        }

        public int getMaxContextChars() {
            return maxContextChars;
        }

        public void setMaxContextChars(int maxContextChars) {
            this.maxContextChars = maxContextChars;
        }

        public int getMaxAssignees() {
            return maxAssignees;
        }

        public void setMaxAssignees(int maxAssignees) {
            this.maxAssignees = maxAssignees;
        }

        public int getMaxOutputTokens() {
            return maxOutputTokens;
        }

        public void setMaxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
        }

        public int getMaxOutputAttempts() {
            return maxOutputAttempts;
        }

        public void setMaxOutputAttempts(int maxOutputAttempts) {
            this.maxOutputAttempts = maxOutputAttempts;
        }

        public AbstentionMode getAbstentionMode() {
            return abstentionMode;
        }

        public void setAbstentionMode(AbstentionMode abstentionMode) {
            this.abstentionMode = abstentionMode;
        }

        public int getNliMaxTokens() {
            return nliMaxTokens;
        }

        public void setNliMaxTokens(int nliMaxTokens) {
            this.nliMaxTokens = nliMaxTokens;
        }
    }

    public static class Chat {

        /** Optional model override for {@link AiFeature#CHAT}; blank falls back to the provider default. */
        @Size(max = MAX_MODEL_LENGTH)
        @Pattern(regexp = MODEL_PATTERN, message = MODEL_PATTERN_MESSAGE)
        private String model;

        /** Upper bound on completion tokens per call (cost and latency guard). */
        @Min(1)
        @Max(16384)
        private int maxTokens = 1024;

        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private double temperature = 0.2;

        /** Use native {@code response_format: json_schema} on OpenAI/Gemini for {@code completeEntity} (T-081). */
        private boolean structuredOutputEnabled = true;

        /** Maximum combined system + user prompt length in characters; longer prompts are rejected. */
        @Min(1)
        @Max(500_000)
        private int maxPromptChars = 16_000;

        /** Whether a question may use the turns before it. Off, the turns that a client sends are ignored. */
        private boolean historyEnabled = true;

        /** Artificial delay in milliseconds between emitted chunks; set to 0 in tests for fast execution. */
        @Min(0)
        @Max(1000)
        private long streamDelayMs = 20;

        /** Chat streams one user may have running at the same time over STOMP (T-034). */
        @Min(1)
        @Max(20)
        private int maxStreamsPerUser = 2;

        /** Chat streams the whole instance runs at once; bounds the chat worker threads (T-034). */
        @Min(1)
        @Max(500)
        private int maxConcurrentStreams = 32;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(int maxTokens) {
            this.maxTokens = maxTokens;
        }

        public double getTemperature() {
            return temperature;
        }

        public void setTemperature(double temperature) {
            this.temperature = temperature;
        }

        public boolean isStructuredOutputEnabled() {
            return structuredOutputEnabled;
        }

        public void setStructuredOutputEnabled(boolean structuredOutputEnabled) {
            this.structuredOutputEnabled = structuredOutputEnabled;
        }

        public int getMaxPromptChars() {
            return maxPromptChars;
        }

        public void setMaxPromptChars(int maxPromptChars) {
            this.maxPromptChars = maxPromptChars;
        }

        public boolean isHistoryEnabled() {
            return historyEnabled;
        }

        public void setHistoryEnabled(boolean historyEnabled) {
            this.historyEnabled = historyEnabled;
        }

        public long getStreamDelayMs() {
            return streamDelayMs;
        }

        public void setStreamDelayMs(long streamDelayMs) {
            this.streamDelayMs = streamDelayMs;
        }

        public int getMaxStreamsPerUser() {
            return maxStreamsPerUser;
        }

        public void setMaxStreamsPerUser(int maxStreamsPerUser) {
            this.maxStreamsPerUser = maxStreamsPerUser;
        }

        public int getMaxConcurrentStreams() {
            return maxConcurrentStreams;
        }

        public void setMaxConcurrentStreams(int maxConcurrentStreams) {
            this.maxConcurrentStreams = maxConcurrentStreams;
        }
    }

    /**
     * An OpenAI-compatible chat completions endpoint. OpenAI and Gemini (its OpenAI compatibility
     * layer) differ only in these values, so both use the same Spring AI client.
     */
    public static class ProviderEndpoint {

        /** Secret; never logged. Blank selects the deterministic fallback. */
        private String apiKey = "";

        /** Scheme and host of the provider (tests point this at a local stub). */
        @NotBlank
        private String baseUrl;

        /** Chat completions path appended to {@link #baseUrl}. */
        @NotBlank
        private String completionsPath;

        /** Model id sent to the provider; blank selects the deterministic fallback. */
        private String model;

        @NotNull
        private Duration connectTimeout = Duration.ofSeconds(5);

        @NotNull
        private Duration readTimeout = Duration.ofSeconds(20);

        public ProviderEndpoint(String baseUrl, String completionsPath, String model) {
            this.baseUrl = baseUrl;
            this.completionsPath = completionsPath;
            this.model = model;
        }

        public String getCompletionsPath() {
            return completionsPath;
        }

        public void setCompletionsPath(String completionsPath) {
            this.completionsPath = completionsPath;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }
    }

    /**
     * Retry and circuit breaker for provider calls. Configured here rather than under
     * {@code resilience4j.*} because which failures are transient is decided in code.
     */
    public static class Resilience {

        /** Total attempts including the first call; only transient failures are retried. */
        @Min(1)
        @Max(5)
        private int maxAttempts = 3;

        @NotNull
        private Duration initialBackoff = Duration.ofMillis(500);

        @DecimalMin("1.0")
        private double backoffMultiplier = 2.0;

        @Min(1)
        private int slidingWindowSize = 20;

        @Min(1)
        private int minimumNumberOfCalls = 10;

        @DecimalMin("1.0")
        @DecimalMax("100.0")
        private float failureRateThreshold = 50;

        @NotNull
        private Duration waitDurationInOpenState = Duration.ofSeconds(30);

        @Min(1)
        private int permittedNumberOfCallsInHalfOpenState = 3;

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public Duration getInitialBackoff() {
            return initialBackoff;
        }

        public void setInitialBackoff(Duration initialBackoff) {
            this.initialBackoff = initialBackoff;
        }

        public double getBackoffMultiplier() {
            return backoffMultiplier;
        }

        public void setBackoffMultiplier(double backoffMultiplier) {
            this.backoffMultiplier = backoffMultiplier;
        }

        public int getSlidingWindowSize() {
            return slidingWindowSize;
        }

        public void setSlidingWindowSize(int slidingWindowSize) {
            this.slidingWindowSize = slidingWindowSize;
        }

        public int getMinimumNumberOfCalls() {
            return minimumNumberOfCalls;
        }

        public void setMinimumNumberOfCalls(int minimumNumberOfCalls) {
            this.minimumNumberOfCalls = minimumNumberOfCalls;
        }

        public float getFailureRateThreshold() {
            return failureRateThreshold;
        }

        public void setFailureRateThreshold(float failureRateThreshold) {
            this.failureRateThreshold = failureRateThreshold;
        }

        public Duration getWaitDurationInOpenState() {
            return waitDurationInOpenState;
        }

        public void setWaitDurationInOpenState(Duration waitDurationInOpenState) {
            this.waitDurationInOpenState = waitDurationInOpenState;
        }

        public int getPermittedNumberOfCallsInHalfOpenState() {
            return permittedNumberOfCallsInHalfOpenState;
        }

        public void setPermittedNumberOfCallsInHalfOpenState(int permittedNumberOfCallsInHalfOpenState) {
            this.permittedNumberOfCallsInHalfOpenState = permittedNumberOfCallsInHalfOpenState;
        }
    }
}
