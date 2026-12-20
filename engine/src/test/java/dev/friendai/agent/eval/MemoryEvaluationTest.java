package dev.friendai.agent.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.GsonBuilder;
import dev.friendai.features.memory.retrieval.LexicalEmbedder;
import dev.friendai.features.memory.retrieval.MemoryRetriever;
import dev.friendai.features.memory.retrieval.MemoryRetriever.Candidate;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Fixed labeled facts measure retrieval quality independently of a model's phrasing. */
class MemoryEvaluationTest {
    record Query(String id, String text, Set<Integer> relevant) {}

    record Row(
            String id,
            Set<Integer> expected,
            Set<Integer> selected,
            int truePositives,
            int falsePositives,
            int falseNegatives) {}

    @Test
    void labeledQueriesGeneratePrecisionRecallAndVisibilityEvidence() throws IOException {
        List<Candidate> facts = List.of(
                new Candidate(1, "oak timber in the north chest", true),
                new Candidate(2, "iron ingots in the workshop", true),
                new Candidate(3, "дуб хранится в сундуке", true),
                new Candidate(4, "oak timber hidden in the private chest", false));
        List<Query> queries = List.of(
                new Query("exact-en", "oak timber", Set.of(1)),
                new Query("exact-ru", "дуб", Set.of(3)),
                new Query("paraphrase", "where is the lumber", Set.of(1)),
                new Query("unrelated", "astronomy", Set.of()));
        List<Row> rows = new ArrayList<>();
        for (Query query : queries) {
            Set<Integer> selected =
                    MemoryRetriever.select(facts, query.text(), new LexicalEmbedder(), 4, 500, null).stream()
                            .map(Candidate::id)
                            .collect(Collectors.toCollection(java.util.TreeSet::new));
            assertFalse(selected.contains(4), "private memory must never be selected");
            int tp = (int) selected.stream().filter(query.relevant()::contains).count();
            rows.add(new Row(
                    query.id(),
                    query.relevant(),
                    selected,
                    tp,
                    selected.size() - tp,
                    query.relevant().size() - tp));
        }
        assertTrue(rows.get(0).selected().contains(1));
        assertTrue(rows.get(1).selected().contains(3));
        assertTrue(rows.get(3).selected().isEmpty());
        int tp = rows.stream().mapToInt(Row::truePositives).sum();
        int fp = rows.stream().mapToInt(Row::falsePositives).sum();
        int fn = rows.stream().mapToInt(Row::falseNegatives).sum();
        Path out = Path.of("build", "eval-memory-baseline.json");
        Files.createDirectories(out.getParent());
        Files.writeString(
                out,
                new GsonBuilder()
                        .setPrettyPrinting()
                        .create()
                        .toJson(Map.of(
                                "format",
                                EvaluationMetrics.FORMAT,
                                "fixture",
                                "lexical-labeled-v1",
                                "rows",
                                rows,
                                "precision",
                                (double) tp / (tp + fp),
                                "recall",
                                (double) tp / (tp + fn))));
    }
}
