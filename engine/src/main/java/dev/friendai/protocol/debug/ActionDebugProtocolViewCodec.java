package dev.friendai.protocol.debug;

import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyReader;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.ArrayList;
import java.util.List;

/** Bounded action-debug view codec with fixed operation and field order. */
public final class ActionDebugProtocolViewCodec {
    public static final int OPERATION = 130;
    public static final int MAX_FRAME_BYTES = 65_536;
    private static final int MAX_TEXT_BYTES = ActionDebugView.MAX_TEXT_CHARS * 4;

    private ActionDebugProtocolViewCodec() {}

    public static byte[] encode(ActionDebugView view) {
        return encode(view, 0);
    }

    public static byte[] encode(ActionDebugView view, long requestId) {
        ActionDebugView candidate = view;
        while (true) {
            try {
                return encodeFrame(candidate, requestId);
            } catch (ProtocolDataException tooLarge) {
                if (tooLarge.reason() != DecodeResult.Reason.OVERSIZED_FRAME) throw tooLarge;
                if (candidate.companions().size() <= 1) throw tooLarge;
                candidate = new ActionDebugView(
                        candidate.companions().subList(0, candidate.companions().size() - 1));
            }
        }
    }

    private static byte[] encodeFrame(ActionDebugView view, long requestId) {
        ProtocolBodyWriter out = new ProtocolBodyWriter(MAX_FRAME_BYTES - ProtocolVersion.HEADER_BYTES);
        List<ActionDebugView.CompanionActivity> companions = prefix(view.companions(), ActionDebugView.MAX_COMPANIONS);
        out.writeUnsignedByte(companions.size());
        for (ActionDebugView.CompanionActivity activity : companions) {
            out.writeInt(activity.companionId());
            out.writeBoolean(activity.thinking());
            writeText(out, activity.turnPhase());
            writeText(out, activity.playerText());
            writeText(out, activity.task());
            writeText(out, activity.taskStatus());
            out.writeInt(activity.waitingTicks());
            out.writeInt(activity.waitingLimitTicks());
            writeText(out, activity.holdReason());
            writeText(out, activity.intent());
            writeText(out, activity.navState());
            out.writeInt(activity.failedPlans());
            writeText(out, activity.navGoal());
            writeText(out, activity.navDetail());
            out.writeInt(activity.routeStep());
            out.writeInt(activity.routeTotal());
            List<String> upcoming = prefix(activity.upcomingSteps(), ActionDebugView.MAX_UPCOMING_STEPS);
            out.writeUnsignedByte(upcoming.size());
            for (String step : upcoming) writeText(out, step);
            writeText(out, activity.freeTimeState());
            writeText(out, activity.freeTimeText());
            writeText(out, activity.goal());
            writeText(out, activity.combatAction());
            writeText(out, activity.combatReason());
            writeText(out, activity.targetAction());
            writeText(out, activity.targetDetail());
            writeText(out, activity.error());
        }
        return ProtocolViewBodies.encode(ProtocolFamily.DEBUG, OPERATION, requestId, out.toByteArray());
    }

    public static DecodeResult<ProtocolView<ActionDebugView>> decode(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.DEBUG, OPERATION, ActionDebugProtocolViewCodec::decodeBody);
    }

    private static ActionDebugView decodeBody(ProtocolBodyReader in) {
        int count = in.readUnsignedByte();
        if (count > ActionDebugView.MAX_COMPANIONS) {
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        }
        List<ActionDebugView.CompanionActivity> companions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int companionId = in.readInt();
            boolean thinking = in.readBoolean();
            String turnPhase = readText(in);
            String playerText = readText(in);
            String task = readText(in);
            String taskStatus = readText(in);
            int waitingTicks = in.readInt();
            int waitingLimitTicks = in.readInt();
            String holdReason = readText(in);
            String intent = readText(in);
            String navState = readText(in);
            int failedPlans = in.readInt();
            String navGoal = readText(in);
            String navDetail = readText(in);
            int routeStep = in.readInt();
            int routeTotal = in.readInt();
            int stepCount = in.readUnsignedByte();
            if (stepCount > ActionDebugView.MAX_UPCOMING_STEPS) {
                throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            }
            List<String> upcoming = new ArrayList<>(stepCount);
            for (int step = 0; step < stepCount; step++) upcoming.add(readText(in));
            String freeTimeState = readText(in);
            String freeTimeText = readText(in);
            String goal = readText(in);
            String combatAction = readText(in);
            String combatReason = readText(in);
            String targetAction = readText(in);
            String targetDetail = readText(in);
            String error = readText(in);
            companions.add(new ActionDebugView.CompanionActivity(
                    companionId,
                    thinking,
                    turnPhase,
                    playerText,
                    task,
                    taskStatus,
                    waitingTicks,
                    waitingLimitTicks,
                    holdReason,
                    intent,
                    navState,
                    failedPlans,
                    navGoal,
                    navDetail,
                    routeStep,
                    routeTotal,
                    upcoming,
                    freeTimeState,
                    freeTimeText,
                    goal,
                    combatAction,
                    combatReason,
                    targetAction,
                    targetDetail,
                    error));
        }
        return new ActionDebugView(companions);
    }

    private static void writeText(ProtocolBodyWriter out, String value) {
        out.writeString(clip(value), MAX_TEXT_BYTES);
    }

    private static String readText(ProtocolBodyReader in) {
        String value = in.readString(MAX_TEXT_BYTES);
        if (value.length() > ActionDebugView.MAX_TEXT_CHARS) {
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        }
        return value;
    }

    private static String clip(String value) {
        if (value == null) return "";
        if (value.length() <= ActionDebugView.MAX_TEXT_CHARS) return value;
        int end = ActionDebugView.MAX_TEXT_CHARS;
        if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end);
    }

    private static <T> List<T> prefix(List<T> values, int max) {
        return values.subList(0, Math.min(values.size(), max));
    }
}
