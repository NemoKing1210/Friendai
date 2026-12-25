package dev.friendai.agent.llm.provider;

import java.util.List;

/**
 * Optional OpenRouter upstream-provider routing preferences. Absent/empty preferences add no wire field at all; a
 * profile that is not the OpenRouter preset must never carry them to a request.
 */
public record ProviderPreferences(
        Boolean requireParameters, Boolean allowFallbacks, List<String> only, List<String> ignore) {
    public static final ProviderPreferences EMPTY = new ProviderPreferences(null, null, List.of(), List.of());

    public ProviderPreferences {
        only = only == null ? List.of() : List.copyOf(only);
        ignore = ignore == null ? List.of() : List.copyOf(ignore);
    }

    public boolean isEmpty() {
        return requireParameters == null && allowFallbacks == null && only.isEmpty() && ignore.isEmpty();
    }
}
