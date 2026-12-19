package dev.friendai.execution.queue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;

/**
 * A short deterministic token for the queue outside one target plan. A proposal prepared while the target plan ran
 * must be dropped when an owner order, another plan or an edit changed anything else in the queue; the target plan's
 * own progress and archive do not change the token, so the proposal stays usable until its boundary.
 */
public final class QueueEpoch {
    public static final int LENGTH = 16;

    private QueueEpoch() {}

    public static String of(JobQueue queue, long excludePlanId) {
        if (queue == null) throw new IllegalArgumentException("queue");
        StringBuilder text = new StringBuilder();
        queue.plans().stream()
                .filter(plan -> plan.id() != excludePlanId)
                .sorted(Comparator.comparingLong(PlanRecord::id))
                .forEach(plan -> text.append('P')
                        .append(plan.id())
                        .append('|')
                        .append(plan.goal())
                        .append('|')
                        .append(plan.priority())
                        .append('|')
                        .append(plan.addedTick())
                        .append('|')
                        .append(plan.deadlineTick())
                        .append('|')
                        .append(plan.onFailure())
                        .append('|')
                        .append(plan.definition())
                        .append('|')
                        .append(plan.cursor())
                        .append('|')
                        .append(plan.autoRepair())
                        .append('\n'));
        queue.jobs().stream()
                .filter(job -> job.planId() != excludePlanId)
                .sorted(Comparator.comparingLong(Job::id))
                .forEach(job -> text.append('J')
                        .append(job.id())
                        .append('|')
                        .append(job.planId())
                        .append('|')
                        .append(job.tool())
                        .append('|')
                        .append(job.args())
                        .append('|')
                        .append(job.state())
                        .append('|')
                        .append(job.order())
                        .append('|')
                        .append(job.priority())
                        .append('|')
                        .append(job.principal())
                        .append('|')
                        .append(job.after())
                        .append('|')
                        .append(job.team())
                        .append('\n'));
        queue.holds().entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().toString()))
                .forEach(entry -> text.append('H')
                        .append(entry.getKey())
                        .append('|')
                        .append(entry.getValue())
                        .append('\n'));
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, LENGTH);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
