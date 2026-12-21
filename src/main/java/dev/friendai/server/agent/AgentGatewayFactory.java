package dev.friendai.server.agent;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.foundation.diagnostics.ConfigException;
import dev.friendai.foundation.diagnostics.SecretRedactor;
import dev.friendai.foundation.diagnostics.SecretRotation;
import dev.friendai.infrastructure.config.SecretResolver;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.llm.LlmClient;
import dev.friendai.llm.http.HttpTransport;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

/** Builds the configured model gateways and keeps their redacted display metadata. */
public final class AgentGatewayFactory {
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final Function<String, String> env;
    private final LongSupplier clock;
    private final SecretRotation rotatedSecrets;
    private final UnaryOperator<String> redactor = SecretRedactor.of(this::configuredSecrets);
    private ServerConfig config;
    private LlmGateway current;
    private LlmGateway planner;
    private LlmGateway chat;
    private boolean usable;
    private String activeModel = "";
    private String activeProvider = "";
    private String plannerProfileName = "";
    private String plannerModel = "";

    public AgentGatewayFactory() {
        this(System::getenv, System::currentTimeMillis);
    }

    /** Test seam for the environment and the grace clock. */
    AgentGatewayFactory(Function<String, String> env, LongSupplier clock) {
        this.env = java.util.Objects.requireNonNull(env, "env");
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
        this.rotatedSecrets = new SecretRotation(clock);
    }

    /** Rebuilds both clients from the live config; broken profiles become reportable gateways. */
    public void reload(ServerConfig cfg) {
        rotatedSecrets.refresh(resolvedSecrets(cfg));
        this.config = cfg;
        this.usable = false;
        ServerConfig.ProfileConfig profile = cfg.profiles.get(cfg.activeProfile);
        activeProvider = profile == null ? "?" : profile.provider;
        activeModel = profile == null ? "?" : profile.model;
        Duration timeout = Duration.ofSeconds(cfg.brain.requestTimeoutSec);
        // One budget for the whole exchange: a retry and a streamed fallback spend it, they do not each get a fresh
        // one.
        HttpTransport transport = new HttpTransport(httpClient, timeout, 2, Duration.ofMillis(500), timeout);
        dev.friendai.agent.llm.StreamingHttpTransport streaming =
                new dev.friendai.infrastructure.llm.HttpStreamingTransport(httpClient, timeout);
        try {
            current =
                    new LlmClient(ProviderRegistry.withBuiltins(transport), cfg.toLlmProfile(env), streaming, timeout);
            usable = true;
        } catch (ConfigException e) {
            current = (system, messages, toolSpecs) -> CompletableFuture.failedFuture(e);
        }
        planner = null;
        plannerProfileName = cfg.activeProfile;
        plannerModel = profile == null ? "?" : profile.model;
        String selectedProfile = cfg.agent.planner;
        boolean separateProfile = selectedProfile != null && !selectedProfile.isBlank();
        if (separateProfile && !cfg.profiles.containsKey(selectedProfile)) {
            FriendaiMod.LOGGER.warn("agent.planner names an unknown profile; the main profile plans instead");
            separateProfile = false;
        }
        // The planner keeps its own exchange budget: its deadline is allowed to be longer than the chat request
        // timeout, which must not cut a slow plan short.
        Duration plannerTimeout = Duration.ofSeconds(cfg.agent.plannerTimeoutSec);
        HttpTransport plannerTransport =
                new HttpTransport(httpClient, plannerTimeout, 2, Duration.ofMillis(500), plannerTimeout);
        String plannerProfile = separateProfile ? selectedProfile : cfg.activeProfile;
        try {
            planner = new LlmClient(
                    ProviderRegistry.withBuiltins(plannerTransport),
                    cfg.toLlmProfile(plannerProfile, env),
                    null,
                    plannerTimeout);
            plannerProfileName = plannerProfile;
            plannerModel = cfg.profiles.get(plannerProfile) == null ? "?" : cfg.profiles.get(plannerProfile).model;
        } catch (ConfigException e) {
            if (separateProfile) {
                FriendaiMod.LOGGER.warn("The planner profile is unusable; the main profile plans instead");
            }
        }
        // A cheaper profile for plain conversation: the chat gateway falls back to the main one when none is named or
        // the named profile is unusable, so an installation that sets no chatProfile behaves exactly as before.
        chat = null;
        String chatProfileName = cfg.agent.chatProfile;
        if (chatProfileName != null
                && !chatProfileName.isBlank()
                && !chatProfileName.equals(cfg.activeProfile)
                && cfg.profiles.containsKey(chatProfileName)) {
            try {
                chat = new LlmClient(
                        ProviderRegistry.withBuiltins(transport),
                        cfg.toLlmProfile(chatProfileName, env),
                        streaming,
                        timeout);
            } catch (ConfigException e) {
                FriendaiMod.LOGGER.warn("The chat profile is unusable; conversation uses the active profile");
            }
        }
        FriendaiMod.LOGGER.info(
                "Planner profile: {} (model {})",
                redactor.apply(String.valueOf(plannerProfileName)),
                redactor.apply(String.valueOf(plannerModel)));
    }

    LlmGateway main(CompanionSession session) {
        return Optional.ofNullable(session.gatewayOverride()).orElse(current);
    }

    /** The gateway for one request purpose: the chat profile for conversation, the main one otherwise. */
    LlmGateway forPurpose(CompanionSession session, dev.friendai.agent.turn.GatewayPort.Purpose purpose) {
        LlmGateway override = session.gatewayOverride();
        if (override != null) return override;
        if (purpose == dev.friendai.agent.turn.GatewayPort.Purpose.CHAT && chat != null) return chat;
        return current;
    }

    LlmGateway planner(CompanionSession session) {
        LlmGateway override = session.gatewayOverride();
        if (override != null) return override;
        return planner == null ? current : planner;
    }

    UnaryOperator<String> redactor() {
        return redactor;
    }

    public String activeProvider() {
        return activeProvider;
    }

    public boolean usable() {
        return usable;
    }

    public String activeModel() {
        return activeModel;
    }

    public String plannerProfileName() {
        return plannerProfileName;
    }

    public String plannerModel() {
        return plannerModel;
    }

    private List<String> configuredSecrets() {
        return rotatedSecrets.secrets();
    }

    private List<String> resolvedSecrets(ServerConfig cfg) {
        List<String> secrets = new ArrayList<>();
        if (cfg != null && cfg.profiles != null) {
            for (ServerConfig.ProfileConfig profile : cfg.profiles.values()) {
                if (profile != null) secrets.add(SecretResolver.resolve(profile.apiKey, env));
            }
        }
        return secrets;
    }
}
