package dev.friendai.client.ui;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The port the roster tab reads and writes, so the page itself never reaches the network or the server.
 *
 * <p>An adapter outside this package fills the entries from the server's paged roster response and sends the
 * per-companion requests; the tab only renders what the adapter holds and asks it for the next page. Until that
 * adapter exists, {@link #unsupported()} keeps the tab off the rail, and every call on it is a no-op.
 */
public interface RosterSource {
    /**
     * One companion as the tab shows it.
     *
     * @param id the stable identity, used for selection and requests
     * @param name the display name; the tab truncates it and keeps the full text in a tooltip
     * @param present whether the companion's body is currently loaded in the world
     * @param status a short status text, either a translation key or plain text; may be empty
     * @param leader whether the owner chose this companion as the crew's leader
     */
    record RosterEntry(String id, String name, boolean present, String status, boolean leader) {
        /** An entry from before the leader role existed; it is simply not the leader. */
        public RosterEntry(String id, String name, boolean present, String status) {
            this(id, name, present, status, false);
        }

        public RosterEntry {
            Objects.requireNonNull(id, "id");
            name = name == null ? "" : name;
            status = status == null ? "" : status;
        }
    }

    /** Whether the connection can serve a roster; when false the tab stays hidden. */
    boolean supported();

    /** Asks for the page after {@code afterIdOrNull}, or the first page when it is null. */
    void requestPage(String afterIdOrNull);

    /** The entries received so far, in server order. */
    List<RosterEntry> entries();

    /** The selected entry's id, or null when nothing is selected. */
    String selectedId();

    /** Selects one entry by id; an adapter ignores an unknown id. */
    void select(String id);

    /** True while a page is in flight. */
    boolean loading();

    /** Whether the last page said more companions exist past the ones loaded. */
    boolean hasMore();

    /** A translation key describing the last failure, or empty. */
    Optional<String> errorKey();

    /** Asks the server to bring one companion to the owner. */
    void call(String id);

    /** Asks the server to move one companion to the owner's position. */
    void teleport(String id);

    /** Asks the server to dismiss one companion; the tab asks for confirmation first. */
    void dismiss(String id);

    /** Whether another companion fits the owner's quota, from the last page. */
    boolean canCreate();

    /** The owner's counted slots and quota as {counted, limit}; a limit of 0 is unlimited. */
    int[] occupancy();

    /** Asks the server to create a companion; an empty name lets the server pick the next free one. */
    void create(String name);

    /** True when a continuation revealed a changed roster, so pagination must restart from the first page. */
    boolean restartRequired();

    /** Marks the restart served after the first page was applied again. */
    void restartServed();

    /** A source for a connection without a roster: the tab is hidden and every request is ignored. */
    static RosterSource unsupported() {
        return new RosterSource() {
            @Override
            public boolean supported() {
                return false;
            }

            @Override
            public void requestPage(String afterIdOrNull) {}

            @Override
            public List<RosterEntry> entries() {
                return List.of();
            }

            @Override
            public String selectedId() {
                return null;
            }

            @Override
            public void select(String id) {}

            @Override
            public boolean loading() {
                return false;
            }

            @Override
            public boolean hasMore() {
                return false;
            }

            @Override
            public Optional<String> errorKey() {
                return Optional.empty();
            }

            @Override
            public void call(String id) {}

            @Override
            public void teleport(String id) {}

            @Override
            public void dismiss(String id) {}

            @Override
            public boolean canCreate() {
                return false;
            }

            @Override
            public int[] occupancy() {
                return new int[] {0, 0};
            }

            @Override
            public void create(String name) {}

            @Override
            public boolean restartRequired() {
                return false;
            }

            @Override
            public void restartServed() {}
        };
    }
}
