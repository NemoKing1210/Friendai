package dev.friendai.features.acquisition;

/**
 * Decides whether a resource search that ran only a short local sweep should widen to an expedition, instead of
 * quietly reporting "not found" for ground it never covered. A local surface search that exhausted its radius without
 * evidence is the exact case item 702 named: the tree was 45 blocks out, past the local sweep and inside an expedition.
 *
 * <p>Pure and conservative: escalation needs an owner request (a guest may not spend an expedition), the server to
 * allow expeditions and chunk loading, the current scope to still be local, and at least one local search to have
 * failed without evidence. A line that already ran an expedition, or a companion whose owner disabled expeditions,
 * never escalates.
 */
public final class SearchEscalation {
    private SearchEscalation() {}

    /**
     * @param currentExpedition whether the acquisition is already on an expedition budget
     * @param localSearchFailed a local surface search came back without confirmed evidence at least once
     * @param owner the caller is the companion's owner (only an owner may send it on an expedition)
     * @param expeditionsAllowed the server setting permits expeditions
     * @param chunkLoadingEnabled the companion can keep the wider trip's chunks loaded
     */
    public static boolean shouldEscalate(
            boolean currentExpedition,
            boolean localSearchFailed,
            boolean owner,
            boolean expeditionsAllowed,
            boolean chunkLoadingEnabled) {
        if (currentExpedition) return false;
        if (!localSearchFailed) return false;
        return owner && expeditionsAllowed && chunkLoadingEnabled;
    }

    /**
     * The scope token the next plan should use: {@code expedition} when escalation applies, otherwise the current one
     * unchanged. The task keeps the widened scope for the rest of the acquisition once it escalates.
     */
    public static String nextScope(
            String currentScope,
            boolean localSearchFailed,
            boolean owner,
            boolean expeditionsAllowed,
            boolean chunkLoadingEnabled) {
        boolean expedition = SearchScope.EXPEDITION.equalsIgnoreCase(currentScope == null ? "" : currentScope.strip());
        return shouldEscalate(expedition, localSearchFailed, owner, expeditionsAllowed, chunkLoadingEnabled)
                ? SearchScope.EXPEDITION
                : (currentScope == null || currentScope.isBlank() ? SearchScope.LOCAL : currentScope);
    }
}
