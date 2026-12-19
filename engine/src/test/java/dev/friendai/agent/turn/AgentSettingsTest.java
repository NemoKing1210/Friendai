package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.agent.route.PlannerMode;
import dev.friendai.infrastructure.config.ServerConfig;
import org.junit.jupiter.api.Test;

/** The live agent defaults are mirrors of the validated server config and must not drift. */
class AgentSettingsTest {
    @Test
    void defaultsMirrorTheValidatedServerConfig() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.validate();
        AgentSettings defaults = AgentSettings.DEFAULTS;

        assertEquals(cfg.agent.toolRouting, defaults.toolRouting());
        assertEquals(
                AgentSettings.Autonomy.parse(cfg.agent.autonomy).name(),
                defaults.autonomy().name(),
                "autonomy");
        assertEquals(cfg.agent.maxReplans, defaults.maxReplans());
        assertEquals(cfg.agent.goalTickSec, defaults.goalTickSec());
        assertEquals(cfg.agent.promptBudget, defaults.promptBudget());
        assertEquals(cfg.agent.plannerTimeoutSec, defaults.plannerTimeoutSec());
        assertEquals(PlannerMode.parse(cfg.agent.plannerMode), defaults.plannerMode());
    }
}
