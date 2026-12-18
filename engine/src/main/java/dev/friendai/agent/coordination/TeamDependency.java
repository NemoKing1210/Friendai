package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Cross-body prerequisite graph between team assignments or ordinary jobs. A node is identified by its stable
 * assignment/plan identity rather than a body-local job number, so identical local numbers on two companions can never
 * be confused. Edges are bounded and cycle-free; a dependent becomes ready only when every prerequisite has verified
 * delivery evidence, and a failed prerequisite blocks the remainder with its causal reason.
 */
public final class TeamDependency {
    public static final int MAX_NODES = 128;
    public static final int MAX_EDGES = 256;

    public enum State {
        WAITING,
        READY,
        RUNNING,
        VERIFIED,
        BLOCKED,
        CANCELLED
    }

    public record Node(UUID id, UUID owner, String label, State state, String blocker, Set<UUID> dependsOn) {
        public Node {
            if (id == null || owner == null) throw new IllegalArgumentException("node id and owner are required");
            label = label == null ? "" : label;
            state = state == null ? State.WAITING : state;
            blocker = blocker == null ? "" : blocker;
            dependsOn = dependsOn == null ? Set.of() : Set.copyOf(dependsOn);
        }

        public boolean terminal() {
            return state == State.VERIFIED || state == State.BLOCKED || state == State.CANCELLED;
        }
    }

    private final Map<UUID, Node> nodes = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> dependents = new HashMap<>();
    private int edges;

    public synchronized Node add(UUID id, UUID owner, String label) {
        if (nodes.containsKey(id)) return nodes.get(id);
        if (nodes.size() >= MAX_NODES) throw new IllegalStateException("dependency graph is full");
        Node node = new Node(id, owner, label, State.WAITING, "", Set.of());
        nodes.put(id, node);
        return node;
    }

    /** Adds a prerequisite edge, refusing an unknown node, another owner, a duplicate, or a cycle. */
    public synchronized void require(UUID dependentId, UUID prerequisiteId) {
        Node dependent = requireNode(dependentId);
        Node prerequisite = requireNode(prerequisiteId);
        if (!dependent.owner().equals(prerequisite.owner())) {
            throw new IllegalArgumentException("a team dependency must stay within one owner");
        }
        if (dependentId.equals(prerequisiteId) || dependent.dependsOn().contains(prerequisiteId)) return;
        if (edges >= MAX_EDGES) throw new IllegalStateException("dependency graph has too many edges");
        if (reaches(prerequisiteId, dependentId)) throw new IllegalArgumentException("cyclic dependency");
        Set<UUID> depends = new HashSet<>(dependent.dependsOn());
        depends.add(prerequisiteId);
        Node next = new Node(
                dependent.id(), dependent.owner(), dependent.label(), dependent.state(), dependent.blocker(), depends);
        nodes.put(dependentId, next);
        dependents.computeIfAbsent(prerequisiteId, ignored -> new HashSet<>()).add(dependentId);
        edges++;
        refresh(dependentId);
    }

    public synchronized Node markRunning(UUID id) {
        return advance(id, State.RUNNING, "");
    }

    /** Verified evidence releases each dependent once; a blocked or cancelled node keeps its dependents blocked. */
    public synchronized void markVerified(UUID id) {
        Node node = advance(id, State.VERIFIED, "");
        if (node.state() != State.VERIFIED) return;
        for (UUID dependent : dependents.getOrDefault(id, Set.of())) refresh(dependent);
    }

    public synchronized void markBlocked(UUID id, String reason) {
        Node node = advance(id, State.BLOCKED, reason == null || reason.isBlank() ? "prerequisite failed" : reason);
        propagateBlocked(node);
    }

    public synchronized void cancel(UUID id) {
        Node node = advance(id, State.CANCELLED, "cancelled");
        propagateBlocked(node);
    }

    public synchronized State state(UUID id) {
        return requireNode(id).state();
    }

    public synchronized boolean ready(UUID id) {
        return requireNode(id).state() == State.READY;
    }

    public synchronized List<Node> readyNodes() {
        return nodes.values().stream()
                .filter(node -> node.state() == State.READY)
                .toList();
    }

    public synchronized List<Node> nodes() {
        return List.copyOf(nodes.values());
    }

    private void refresh(UUID id) {
        Node node = requireNode(id);
        if (node.terminal() || node.state() == State.RUNNING) return;
        for (UUID prerequisiteId : node.dependsOn()) {
            Node prerequisite = nodes.get(prerequisiteId);
            if (prerequisite.state() == State.BLOCKED || prerequisite.state() == State.CANCELLED) {
                nodes.put(
                        id,
                        new Node(
                                node.id(),
                                node.owner(),
                                node.label(),
                                State.BLOCKED,
                                "prerequisite " + prerequisite.label() + " blocked: " + prerequisite.blocker(),
                                node.dependsOn()));
                return;
            }
            if (prerequisite.state() != State.VERIFIED) {
                nodes.put(id, new Node(node.id(), node.owner(), node.label(), State.WAITING, "", node.dependsOn()));
                return;
            }
        }
        nodes.put(id, new Node(node.id(), node.owner(), node.label(), State.READY, "", node.dependsOn()));
    }

    private void propagateBlocked(Node source) {
        for (UUID dependent : dependents.getOrDefault(source.id(), Set.of())) {
            Node node = nodes.get(dependent);
            if (node == null || node.terminal()) continue;
            nodes.put(
                    dependent,
                    new Node(
                            node.id(),
                            node.owner(),
                            node.label(),
                            State.BLOCKED,
                            "prerequisite " + source.label() + " blocked: " + source.blocker(),
                            node.dependsOn()));
            propagateBlocked(nodes.get(dependent));
        }
    }

    private Node advance(UUID id, State state, String blocker) {
        Node node = requireNode(id);
        if (node.state() == State.BLOCKED || node.state() == State.CANCELLED) return node;
        Node next = new Node(node.id(), node.owner(), node.label(), state, blocker, node.dependsOn());
        nodes.put(id, next);
        return next;
    }

    private Node requireNode(UUID id) {
        Node node = id == null ? null : nodes.get(id);
        if (node == null) throw new IllegalArgumentException("unknown dependency node");
        return node;
    }

    private boolean reaches(UUID from, UUID target) {
        Set<UUID> seen = new HashSet<>();
        List<UUID> stack = new ArrayList<>();
        stack.add(from);
        while (!stack.isEmpty()) {
            UUID current = stack.removeLast();
            if (!seen.add(current)) continue;
            if (current.equals(target)) return true;
            Node node = nodes.get(current);
            if (node != null) stack.addAll(node.dependsOn());
        }
        return false;
    }
}
