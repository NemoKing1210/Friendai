package dev.friendai.client.ui;

import dev.friendai.presentation.companion.CompanionViewState;
import java.util.Objects;

/** Base for tabs that read the current connection's presentation state. */
abstract class StatefulMenuTab implements MenuTab {
    protected CompanionViewState state;
    /** The screen shell this tab was added to, so a page can report a roster change back to the strip. */
    private Host host;

    final void bind(CompanionViewState state) {
        this.state = Objects.requireNonNull(state, "state");
    }

    final void attach(Host host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    /** The screen's shell, which owns the strip across the top of the menu. */
    protected final Host host() {
        return Objects.requireNonNull(host, "the tab has not been added to its screen yet");
    }
}
