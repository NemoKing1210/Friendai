package dev.friendai.foundation.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class LangFilesTest {
    private static final List<Path> LANG_DIRS = List.of(
            Path.of("engine/src/main/resources/assets/friendai/lang"),
            Path.of("src/main/resources/assets/friendai/lang"));
    private static final List<Path> SOURCE_ROOTS =
            List.of(Path.of("engine/src/main/java"), Path.of("src/main/java"), Path.of("src/client/java"));
    private static final Pattern PLACEHOLDER = Pattern.compile("%[sd%]");
    /** The complete shipped locale set; deleting a non-English catalog must fail the gate, not shrink it. */
    private static final Set<String> EXPECTED_LOCALES =
            new TreeSet<>(Set.of("de_de", "en_us", "es_es", "fr_fr", "pt_br", "ru_ru", "uk_ua", "zh_cn"));

    private static JsonObject read(Path p) throws IOException {
        rejectDuplicateKeys(p);
        return JsonParser.parseString(Files.readString(p)).getAsJsonObject();
    }

    /**
     * Reads the top-level member names sequentially, before Gson's object map collapses repeated keys. Returns the
     * repeated key or null when the document has none.
     */
    static String duplicateKeyProblem(Path p) throws IOException {
        try (Reader reader = Files.newBufferedReader(p, StandardCharsets.UTF_8);
                JsonReader json = new JsonReader(reader)) {
            json.beginObject();
            Set<String> seen = new TreeSet<>();
            while (json.hasNext()) {
                String key = json.nextName();
                if (!seen.add(key)) {
                    return "Duplicate language key " + key + " in " + p;
                }
                json.skipValue();
            }
            json.endObject();
            return null;
        }
    }

    private static void rejectDuplicateKeys(Path p) throws IOException {
        String problem = duplicateKeyProblem(p);
        if (problem != null) throw new IOException(problem);
    }

    static Set<String> shippedLocales(List<Path> langDirs) throws IOException {
        Set<String> locales = new TreeSet<>();
        for (Path file : langFiles(langDirs)) {
            String filename = file.getFileName().toString();
            locales.add(filename.substring(0, filename.length() - ".json".length()));
        }
        return locales;
    }

    static Set<String> missingShippedLocales(List<Path> langDirs) throws IOException {
        Set<String> present = shippedLocales(langDirs);
        Set<String> missing = new TreeSet<>(EXPECTED_LOCALES);
        missing.removeAll(present);
        return missing;
    }

    private static List<Path> langFiles() throws IOException {
        return langFiles(LANG_DIRS);
    }

    private static List<Path> langFiles(List<Path> langDirs) throws IOException {
        List<Path> result = new ArrayList<>();
        for (Path langDir : langDirs) {
            if (Files.isDirectory(langDir)) {
                try (Stream<Path> files = Files.list(langDir)) {
                    result.addAll(files.filter(path -> path.toString().endsWith(".json"))
                            .toList());
                }
            }
        }
        return result.stream().sorted().toList();
    }

    private static JsonObject language(String locale) throws IOException {
        JsonObject merged = new JsonObject();
        for (Path langDir : LANG_DIRS) {
            Path file = langDir.resolve(locale + ".json");
            if (!Files.isRegularFile(file)) {
                continue;
            }
            JsonObject catalog = read(file);
            for (String key : catalog.keySet()) {
                if (merged.has(key)) {
                    throw new IOException("Duplicate language key " + key + " in " + file);
                }
                merged.add(key, catalog.get(key));
            }
        }
        return merged;
    }

    private static List<String> placeholders(String s) {
        Matcher m = PLACEHOLDER.matcher(s);
        List<String> result = new ArrayList<>();
        while (m.find()) {
            result.add(m.group());
        }
        return result;
    }

    private static Set<String> locales() throws IOException {
        Set<String> locales = new TreeSet<>();
        for (Path file : langFiles()) {
            String filename = file.getFileName().toString();
            locales.add(filename.substring(0, filename.length() - ".json".length()));
        }
        return locales;
    }

    @Test
    void everyExpectedLocaleIsPresent() throws IOException {
        assertEquals(EXPECTED_LOCALES, shippedLocales(LANG_DIRS));
        assertTrue(missingShippedLocales(LANG_DIRS).isEmpty());
    }

    @Test
    void sameKeysInAllLanguages() throws IOException {
        TreeSet<String> expected = new TreeSet<>(language("en_us").keySet());
        for (String locale : locales()) {
            assertEquals(expected, new TreeSet<>(language(locale).keySet()), locale);
        }
    }

    @Test
    void noEmptyValues() throws IOException {
        for (Path p : langFiles()) {
            read(p).asMap().forEach((k, v) -> assertFalse(v.getAsString().isBlank(), p.getFileName() + ": " + k));
        }
    }

    @Test
    void placeholdersMatchInEveryLanguageInOrder() throws IOException {
        JsonObject en = language("en_us");
        for (String locale : locales()) {
            if (locale.equals("en_us")) {
                continue;
            }
            JsonObject translated = language(locale);
            for (String key : en.keySet()) {
                assertEquals(
                        placeholders(en.get(key).getAsString()),
                        placeholders(translated.get(key).getAsString()),
                        locale + ": " + key);
            }
        }
    }

    @Test
    void everyBuiltinSkillHasATitleInEveryLanguage() throws IOException {
        List<String> missing = new ArrayList<>();
        for (String locale : locales()) {
            JsonObject catalog = language(locale);
            for (var skill : dev.friendai.features.instructions.BuiltinSkills.load(
                    getClass().getClassLoader())) {
                String key = dev.friendai.features.instructions.BuiltinSkills.titleKey(skill.id())
                        .orElseThrow();
                if (!catalog.has(key)) missing.add(locale + ": " + key);
            }
        }
        assertTrue(missing.isEmpty(), "Missing builtin skill titles: " + missing);
    }

    @Test
    void everyKeyUsedInCodeExists() throws IOException {
        JsonObject en = language("en_us");
        Pattern keyPattern = Pattern.compile(
                "\"((?:friendai|key\\.friendai|key\\.category\\.friendai|entity\\.friendai)\\.[a-z0-9_.]+)\"");
        List<String> missing = new ArrayList<>();
        for (Path dir : SOURCE_ROOTS) {
            if (!Files.exists(dir)) {
                continue;
            }
            try (Stream<Path> s = Files.walk(dir)) {
                for (Path p : s.filter(f -> f.toString().endsWith(".java")).toList()) {
                    Matcher m = keyPattern.matcher(Files.readString(p));
                    while (m.find()) {
                        if (!en.has(m.group(1))) {
                            missing.add(p + ": " + m.group(1));
                        }
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "Missing translation keys: " + missing);
    }

    @Test
    void catalogFixturesDetectMissingLocaleDuplicateKeyAndPlaceholderMismatch(
            @org.junit.jupiter.api.io.TempDir Path temp) throws IOException {
        Path dir = temp.resolve("lang");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("en_us.json"), "{\"a\":\"x %s\",\"b\":\"y\"}");
        Files.writeString(dir.resolve("ru_ru.json"), "{\"a\":\"z %s\",\"b\":\"w\"}");

        assertFalse(missingShippedLocales(List.of(dir)).contains("ru_ru"));
        assertTrue(missingShippedLocales(List.of(dir)).contains("de_de"));
        Files.delete(dir.resolve("ru_ru.json"));
        assertTrue(missingShippedLocales(List.of(dir)).contains("ru_ru"));

        Path duplicate = dir.resolve("de_de.json");
        Files.writeString(duplicate, "{\"a\":\"x\",\"a\":\"y\"}");
        assertEquals("Duplicate language key a in " + duplicate, duplicateKeyProblem(duplicate));

        JsonObject en = JsonParser.parseString("{\"a\":\"x %s\"}").getAsJsonObject();
        JsonObject changed = JsonParser.parseString("{\"a\":\"x %d\"}").getAsJsonObject();
        assertFalse(placeholders(en.get("a").getAsString())
                .equals(placeholders(changed.get("a").getAsString())));
    }
}
