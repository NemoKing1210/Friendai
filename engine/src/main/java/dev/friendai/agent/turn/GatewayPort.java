package dev.friendai.agent.turn;

import java.util.function.Supplier;

/**
 * Chooses the gateway for one request by what the request is for, so a cheap conversation can use a different model
 * profile from a careful planning or recovery turn. The planner already has its own gateway; this covers the brain's
 * ordinary and social turns.
 *
 * <p>It is a {@link Supplier} as well, answering {@link #get()} with the work gateway, so a caller that only knows the
 * old single-gateway shape keeps compiling. A port made from a plain supplier answers every purpose with the same
 * gateway, so an installation that names only an active profile behaves exactly as before.
 */
@FunctionalInterface
public interface GatewayPort extends Supplier<LlmGateway> {

    /** What a request is for. */
    enum Purpose {
        /** Ordinary work, tool use and events. */
        WORK,
        /** Plain conversation and social turns, which ask for the cheapest good reply. */
        CHAT,
        /** A turn repairing a failed or blocked plan; it may want the most careful profile. */
        RECOVERY
    }

    /** The gateway for this purpose; never null for a configured installation. */
    LlmGateway forPurpose(Purpose purpose);

    /** The work gateway, for a caller that does not distinguish purposes. */
    @Override
    default LlmGateway get() {
        return forPurpose(Purpose.WORK);
    }

    /**
     * A port that answers every purpose with one supplier, keeping the old single-gateway behaviour. A supplier that is
     * already a port is returned unchanged.
     */
    static GatewayPort of(Supplier<LlmGateway> gateway) {
        // A port already routes by purpose; wrapping it in a plain supplier would erase that routing.
        if (gateway instanceof GatewayPort port) {
            return port;
        }
        Supplier<LlmGateway> source = gateway == null ? () -> null : gateway;
        return purpose -> source.get();
    }
}
