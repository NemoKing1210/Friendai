package dev.friendai.features.speech;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Maps the game's language to what a speech provider expects. */
public final class VoiceLanguages {
    private static final Set<String> YANDEX_TAGS =
            Set.of("ru-RU", "en-US", "tr-TR", "de-DE", "es-ES", "fr-FR", "it-IT", "uz-UZ", "kk-KK");

    private static final Map<String, String> YANDEX_ISO = Map.of(
            "ru", "ru-RU", "en", "en-US", "tr", "tr-TR", "de", "de-DE", "es", "es-ES", "fr", "fr-FR", "it", "it-IT",
            "uz", "uz-UZ", "kk", "kk-KK");

    /** Default Google Cloud TTS region per ISO 639-1 code when only the language is configured. */
    private static final Map<String, String> GOOGLE_ISO = Map.ofEntries(
            Map.entry("ar", "ar-XA"),
            Map.entry("bg", "bg-BG"),
            Map.entry("bn", "bn-IN"),
            Map.entry("cs", "cs-CZ"),
            Map.entry("da", "da-DK"),
            Map.entry("de", "de-DE"),
            Map.entry("el", "el-GR"),
            Map.entry("en", "en-US"),
            Map.entry("es", "es-ES"),
            Map.entry("fi", "fi-FI"),
            Map.entry("fr", "fr-FR"),
            Map.entry("gu", "gu-IN"),
            Map.entry("he", "he-IL"),
            Map.entry("hi", "hi-IN"),
            Map.entry("hu", "hu-HU"),
            Map.entry("id", "id-ID"),
            Map.entry("it", "it-IT"),
            Map.entry("ja", "ja-JP"),
            Map.entry("kn", "kn-IN"),
            Map.entry("ko", "ko-KR"),
            Map.entry("ml", "ml-IN"),
            Map.entry("mr", "mr-IN"),
            Map.entry("ms", "ms-MY"),
            Map.entry("nb", "nb-NO"),
            Map.entry("nl", "nl-NL"),
            Map.entry("nn", "nn-NO"),
            Map.entry("no", "nb-NO"),
            Map.entry("pa", "pa-IN"),
            Map.entry("pl", "pl-PL"),
            Map.entry("pt", "pt-BR"),
            Map.entry("ro", "ro-RO"),
            Map.entry("ru", "ru-RU"),
            Map.entry("sk", "sk-SK"),
            Map.entry("sv", "sv-SE"),
            Map.entry("ta", "ta-IN"),
            Map.entry("te", "te-IN"),
            Map.entry("th", "th-TH"),
            Map.entry("tr", "tr-TR"),
            Map.entry("uk", "uk-UA"),
            Map.entry("ur", "ur-IN"),
            Map.entry("vi", "vi-VN"),
            Map.entry("zh", "zh-CN"));

    private VoiceLanguages() {}

    /** @return the two-letter code, English when the game language is unknown */
    public static String iso639(String gameLanguage) {
        if (gameLanguage == null || gameLanguage.length() < 2) {
            return "en";
        }
        return gameLanguage.substring(0, 2).toLowerCase(Locale.ROOT);
    }

    /** Accepts either a full tag ("ru-RU") or an ISO 639-1 code ("ru"); unsupported values give "". */
    public static String yandexTag(String tag) {
        if (tag == null) {
            return "";
        }
        String value = tag.strip();
        String mapped = YANDEX_ISO.get(value.toLowerCase(Locale.ROOT));
        if (mapped != null) {
            return mapped;
        }
        return YANDEX_TAGS.contains(value) ? value : "";
    }

    /**
     * The language a recognition request should carry. OpenAI-compatible providers detect the
     * language themselves, so {@code auto} becomes an empty string for them; Yandex needs a tag.
     */
    public static String sttLanguage(String providerId, String configured, String gameLanguage) {
        boolean auto = isAuto(configured);
        boolean yandex = "yandex".equals(providerId);
        if (!auto) {
            return yandex ? yandexTag(configured.strip()) : configured.strip();
        }
        if (yandex) {
            return "ru".equals(iso639(gameLanguage)) ? "ru-RU" : "en-US";
        }
        return "";
    }

    /**
     * The language a synthesis request should carry. Yandex needs its tag, Google accepts a BCP-47 language code
     * picked from the configured language or the game language, and the other providers detect it from the voice or
     * ignore it, so they always get an empty string.
     */
    public static String ttsLanguage(String providerId, String configured, String gameLanguage) {
        if ("google".equals(providerId)) {
            return googleLanguage(configured, gameLanguage);
        }
        if (!"yandex".equals(providerId)) {
            return "";
        }
        return sttLanguage(providerId, configured, gameLanguage);
    }

    /** Google's languageCode: the explicit configured tag wins; otherwise the game language; otherwise en-US. */
    private static String googleLanguage(String configured, String gameLanguage) {
        if (!isAuto(configured)) {
            String tag = googleTag(configured);
            if (!tag.isEmpty()) {
                return tag;
            }
        }
        String game = googleTag(gameLanguage);
        return game.isEmpty() ? "en-US" : game;
    }

    /** Normalizes an ISO code or BCP-47 tag ("de", "de_de", "en-GB") into Google's "ll-CC" spelling. */
    private static String googleTag(String tag) {
        if (tag == null) {
            return "";
        }
        String value = tag.strip().replace('_', '-');
        if (value.isEmpty()) {
            return "";
        }
        String[] parts = value.split("-");
        String language = parts[0].toLowerCase(Locale.ROOT);
        if (!letters(language) || language.length() < 2 || language.length() > 3) {
            return "";
        }
        if (parts.length == 1) {
            return GOOGLE_ISO.getOrDefault(language, "");
        }
        StringBuilder out = new StringBuilder(language);
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty() || !alnum(part) || part.length() < 2 || part.length() > 4) {
                return "";
            }
            if (part.length() == 4 && letters(part)) {
                out.append('-')
                        .append(Character.toUpperCase(part.charAt(0)))
                        .append(part.substring(1).toLowerCase(Locale.ROOT));
            } else if (part.length() == 2 && letters(part)) {
                out.append('-').append(part.toUpperCase(Locale.ROOT));
            } else {
                out.append('-').append(part);
            }
        }
        return out.toString();
    }

    private static boolean letters(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isLetter(value.charAt(i))) {
                return false;
            }
        }
        return !value.isEmpty();
    }

    private static boolean alnum(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                return false;
            }
        }
        return !value.isEmpty();
    }

    private static boolean isAuto(String configured) {
        return configured == null || configured.isBlank() || configured.equalsIgnoreCase("auto");
    }
}
