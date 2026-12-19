package dev.friendai.agent.perception;

import dev.friendai.features.combat.Threat;
import dev.friendai.features.knowledge.Landmark;
import dev.friendai.features.mining.tree.TreeSummary;
import dev.friendai.features.mining.tree.TreeText;
import dev.friendai.foundation.body.HungerModel;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** What the companion knows about its surroundings, with no Minecraft types. Text is English, LLM-facing. */
public record PerceptionSnapshot(
        String position,
        String dimension,
        float health,
        float maxHealth,
        int food,
        String timeOfDay,
        String biome,
        String weather,
        Double ownerDistance,
        Map<String, Integer> nearbyBlocks,
        Map<String, Integer> nearbyEntities,
        Map<String, Integer> inventory,
        String equipment,
        String currentTask,
        OwnerFocus ownerFocus,
        SelfStatus self,
        List<Threat> threats,
        List<Landmark> landmarks,
        List<TreeSummary> trees,
        int experienceLevel,
        boolean creativeMode,
        List<TeammateView> teammates,
        float saturation,
        boolean naturalRegeneration,
        List<NearbyDrops.Drop> drops,
        List<NearbyPlayers.Player> nearbyPlayers,
        String sinceLastLook,
        String structure) {

    /** Constructor retained for snapshots created before the structure hint field was added. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees,
            int experienceLevel,
            boolean creativeMode,
            List<TeammateView> teammates,
            float saturation,
            boolean naturalRegeneration,
            List<NearbyDrops.Drop> drops,
            List<NearbyPlayers.Player> nearbyPlayers,
            String sinceLastLook) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                creativeMode,
                teammates,
                saturation,
                naturalRegeneration,
                drops,
                nearbyPlayers,
                sinceLastLook,
                "");
    }

    /** Constructor retained for snapshots created before the change-since-last-look field was added. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees,
            int experienceLevel,
            boolean creativeMode,
            List<TeammateView> teammates,
            float saturation,
            boolean naturalRegeneration,
            List<NearbyDrops.Drop> drops,
            List<NearbyPlayers.Player> nearbyPlayers) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                creativeMode,
                teammates,
                saturation,
                naturalRegeneration,
                drops,
                nearbyPlayers,
                "");
    }

    /** The same snapshot with the change-since-last-look prompt line attached. */
    public PerceptionSnapshot withSinceLastLook(String line) {
        return new PerceptionSnapshot(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                creativeMode,
                teammates,
                saturation,
                naturalRegeneration,
                drops,
                nearbyPlayers,
                line == null ? "" : line,
                structure);
    }

    /** Constructor retained for snapshots created before the nearby players field was added. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees,
            int experienceLevel,
            boolean creativeMode,
            List<TeammateView> teammates,
            float saturation,
            boolean naturalRegeneration,
            List<NearbyDrops.Drop> drops) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                creativeMode,
                teammates,
                saturation,
                naturalRegeneration,
                drops,
                List.of());
    }

    /** Constructor retained for snapshots created before the nearby drops field was added. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees,
            int experienceLevel,
            boolean creativeMode,
            List<TeammateView> teammates,
            float saturation,
            boolean naturalRegeneration) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                creativeMode,
                teammates,
                saturation,
                naturalRegeneration,
                List.of());
    }

    /** Constructor retained for snapshots created before the saturation and regeneration fields were added. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees,
            int experienceLevel,
            boolean creativeMode,
            List<TeammateView> teammates) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                creativeMode,
                teammates,
                0.0F,
                true);
    }

    /** Constructor retained for snapshots created before the mode field was added. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees,
            int experienceLevel) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                false,
                List.of());
    }

    /** A snapshot of a companion with no experience levels. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                0,
                false,
                List.of());
    }

    /** Constructor retained for snapshots created before the mode and teammate fields were added. */
    public PerceptionSnapshot(
            String position,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String timeOfDay,
            String biome,
            String weather,
            Double ownerDistance,
            Map<String, Integer> nearbyBlocks,
            Map<String, Integer> nearbyEntities,
            Map<String, Integer> inventory,
            String equipment,
            String currentTask,
            OwnerFocus ownerFocus,
            SelfStatus self,
            List<Threat> threats,
            List<Landmark> landmarks,
            List<TreeSummary> trees,
            int experienceLevel,
            boolean creativeMode) {
        this(
                position,
                dimension,
                health,
                maxHealth,
                food,
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                nearbyBlocks,
                nearbyEntities,
                inventory,
                equipment,
                currentTask,
                ownerFocus,
                self,
                threats,
                landmarks,
                trees,
                experienceLevel,
                creativeMode,
                List.of());
    }

    public String toPromptText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Position: ").append(position).append(" (").append(dimension).append(")\n");
        if (creativeMode) {
            sb.append(
                    "Mode: creative. Ordinary damage and hunger are disabled; flight, free materials, item creation and command execution require the online owner's live permissions.\n");
        } else {
            sb.append("Mode: survival. Normal damage, hunger, material use and ground movement apply.\n");
        }
        if (sinceLastLook != null && !sinceLastLook.isBlank()) {
            sb.append(sinceLastLook).append('\n');
        }
        if (self != null) {
            sb.append(self.toPromptText()).append('\n');
        }
        sb.append("Health: ")
                .append(number(health))
                .append('/')
                .append(number(maxHealth))
                .append('\n');
        sb.append("Hunger: ")
                .append(food)
                .append('/')
                .append(HungerModel.MAX_FOOD)
                .append(", saturation ")
                .append(number(saturation))
                .append(", ")
                .append(HungerStatus.state(food, saturation, health, maxHealth, naturalRegeneration))
                .append('\n');
        sb.append("Experience level: ").append(experienceLevel).append('\n');
        sb.append("Time: ")
                .append(timeOfDay)
                .append(", weather: ")
                .append(weather)
                .append(", biome: ")
                .append(biome)
                .append('\n');
        if (structure != null && !structure.isBlank()) {
            sb.append(structure).append('\n');
        }
        if (ownerFocus != null) {
            sb.append(ownerFocus.toPromptText()).append('\n');
        } else {
            sb.append("Owner: ")
                    .append(
                            ownerDistance == null
                                    ? "not nearby"
                                    : String.format(Locale.ROOT, "%.1f blocks away", ownerDistance))
                    .append('\n');
        }
        if (teammates != null && !teammates.isEmpty()) {
            sb.append("Teammates: ")
                    .append(teammates.stream().map(TeammateView::toPromptText).collect(Collectors.joining("; ")))
                    .append('\n');
        }
        if (threats != null) {
            sb.append("Threats: ")
                    .append(
                            threats.isEmpty()
                                    ? "none"
                                    : threats.stream().map(Threat::toPromptText).collect(Collectors.joining("; ")))
                    .append('\n');
        }
        if (landmarks != null) {
            sb.append("Landmarks: ")
                    .append(
                            landmarks.isEmpty()
                                    ? "none nearby"
                                    : landmarks.stream()
                                            .map(Landmark::toPromptText)
                                            .collect(Collectors.joining("; ")))
                    .append('\n');
        }
        if (trees != null && !trees.isEmpty()) {
            sb.append(TreeText.perceptionLine(trees)).append('\n');
        }
        sb.append("Nearby blocks: ").append(counts(nearbyBlocks, "none")).append('\n');
        sb.append("Nearby entities: ").append(counts(nearbyEntities, "none")).append('\n');
        String dropsLine = NearbyDrops.promptLine(drops);
        if (!dropsLine.isEmpty()) {
            sb.append(dropsLine).append('\n');
        }
        String playersLine = NearbyPlayers.promptLine(nearbyPlayers);
        if (!playersLine.isEmpty()) {
            sb.append(playersLine).append('\n');
        }
        sb.append("Inventory: ").append(counts(inventory, "empty")).append('\n');
        sb.append(equipment).append('\n');
        if (currentTask != null && currentTask.startsWith("Task queue:")) {
            sb.append(currentTask);
        } else {
            sb.append("Current task: ").append(currentTask);
        }
        return sb.toString();
    }

    /** The current-task prompt line; a running task is not a finished one. */
    public static String runningTask(String describe) {
        return describe == null || describe.isBlank() ? "none" : describe + " (running; no result yet)";
    }

    /** A whole number without a decimal point, otherwise one decimal, as the prompts want it. */
    public static String number(float value) {
        return value == Math.rint(value) ? String.valueOf((int) value) : String.format(Locale.ROOT, "%.1f", value);
    }

    /** "name×count, …" in map order, or {@code empty} when the map has no entries. */
    public static String counts(Map<String, Integer> map, String empty) {
        if (map.isEmpty()) {
            return empty;
        }
        return map.entrySet().stream().map(e -> e.getKey() + "×" + e.getValue()).collect(Collectors.joining(", "));
    }
}
