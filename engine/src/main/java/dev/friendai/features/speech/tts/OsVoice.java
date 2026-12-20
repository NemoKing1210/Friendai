package dev.friendai.features.speech.tts;

import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Zero-download operating-system speech: Windows PowerShell/SAPI and macOS {@code /usr/bin/say}. Commands use a fixed
 * executable and fixed arguments, the text is passed only on stdin (never through a shell), markup and control
 * characters are neutralized, the length is capped, the process has a strict timeout and the temp output is deleted
 * after reading. Voice selection matches only the configured/game language and never substitutes another language.
 */
public final class OsVoice {
    public static final int MAX_TEXT_CHARS = 500;
    public static final int DEFAULT_TIMEOUT_SECONDS = 20;
    public static final Duration DEFAULT_LIST_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_LIST_OUTPUT_BYTES = 64 * 1024;

    public enum Platform {
        WINDOWS,
        MAC,
        NONE
    }

    public record Voice(String name, String locale) {
        public Voice {
            name = name == null ? "" : name.strip();
            locale = normalizeLocale(locale);
            if (name.isEmpty() || locale.isEmpty())
                throw new IllegalArgumentException("voice name and locale required");
        }
    }

    public record Command(String executable, List<String> arguments, String stdin) {
        public Command {
            arguments = List.copyOf(arguments);
            stdin = stdin == null ? "" : stdin;
        }
    }

    /** A testable process seam: runs the fixed command with text on stdin and returns the generated output bytes. */
    @FunctionalInterface
    public interface ProcessRunner {
        byte[] run(Command command, Path outputFile, Duration timeout) throws Exception;

        static ProcessRunner system() {
            return (command, outputFile, timeout) -> {
                Process process = new ProcessBuilder(processArguments(command))
                        .redirectErrorStream(true)
                        .start();
                try {
                    try (OutputStream stdin = process.getOutputStream()) {
                        stdin.write(command.stdin().getBytes(StandardCharsets.UTF_8));
                    }
                    if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly();
                        throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
                    }
                    if (process.exitValue() != 0 || !Files.isRegularFile(outputFile)) {
                        throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
                    }
                    return Files.readAllBytes(outputFile);
                } catch (InterruptedException interrupted) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                    throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
                } finally {
                    try {
                        Files.deleteIfExists(outputFile);
                    } catch (IOException ignored) {
                        // A leftover temp file must never hide the synthesis result or failure.
                    }
                }
            };
        }
    }

    /** A testable process seam for listing installed voices: runs the fixed command and returns its text output. */
    @FunctionalInterface
    public interface OutputRunner {
        String run(Command command, Duration timeout) throws Exception;

        static OutputRunner system() {
            return (command, timeout) -> {
                Path output = Files.createTempFile("friendai-os-voices-", ".txt");
                try {
                    Process process = new ProcessBuilder(processArguments(command))
                            .redirectErrorStream(true)
                            .redirectOutput(output.toFile())
                            .start();
                    try (OutputStream stdin = process.getOutputStream()) {
                        stdin.write(command.stdin().getBytes(StandardCharsets.UTF_8));
                    }
                    if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly();
                        throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
                    }
                    if (process.exitValue() != 0
                            || !Files.isRegularFile(output)
                            || Files.size(output) > MAX_LIST_OUTPUT_BYTES) {
                        throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
                    }
                    return Files.readString(output, StandardCharsets.UTF_8);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
                } finally {
                    try {
                        Files.deleteIfExists(output);
                    } catch (IOException ignored) {
                        // Best effort: a leftover temp file must never mask the outcome.
                    }
                }
            };
        }
    }

    private OsVoice() {}

    public static Platform detect() {
        return detect(System.getProperty("os.name", ""));
    }

    public static Platform detect(String osName) {
        String name = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (name.contains("win")) return Platform.WINDOWS;
        if (name.contains("mac") || name.contains("darwin")) return Platform.MAC;
        return Platform.NONE;
    }

    /** Picks the first installed voice whose locale matches the requested language exactly by language prefix. */
    public static Optional<Voice> selectVoice(String configuredLanguage, String gameLanguage, List<Voice> available) {
        if (available == null || available.isEmpty()) return Optional.empty();
        String language = normalizeLanguage(configuredLanguage);
        if (language.isEmpty() || language.equals("auto")) {
            language = normalizeLanguage(gameLanguage);
        }
        if (language.isEmpty()) return Optional.empty();
        String wanted = language.replace('_', '-');
        if (wanted.length() > 2 && wanted.charAt(2) == '-') {
            wanted = wanted.substring(0, 2);
        }
        for (Voice voice : available) {
            if (voice == null) continue;
            String locale = voice.locale().replace('_', '-');
            String primary = locale.length() > 2 ? locale.substring(0, 2) : locale;
            if (primary.equalsIgnoreCase(wanted) || locale.equalsIgnoreCase(language)) return Optional.of(voice);
        }
        return Optional.empty();
    }

    /** Neutralizes prompt markup, control characters and extra spacing; caps length for a bounded request. */
    public static String sanitize(String text) {
        if (text == null) return "";
        String clean = text.replaceAll("\\[\\[.*?\\]\\]", " ");
        StringBuilder out = new StringBuilder(Math.min(clean.length(), MAX_TEXT_CHARS));
        boolean space = false;
        for (int i = 0; i < clean.length() && out.length() < MAX_TEXT_CHARS; i++) {
            char c = clean.charAt(i);
            if (Character.isISOControl(c)) {
                c = ' ';
            }
            if (Character.isWhitespace(c)) {
                if (!space && out.length() > 0) out.append(' ');
                space = true;
            } else {
                out.append(c);
                space = false;
            }
        }
        return out.toString().strip();
    }

    /** Builds the fixed executable, arguments and stdin input for one voice; text is never interpolated into args. */
    public static Command command(Platform platform, Voice voice, Path outputFile, String text) {
        if (platform == null || platform == Platform.NONE) throw new IllegalArgumentException("unsupported platform");
        if (voice == null || outputFile == null) throw new IllegalArgumentException("voice and output are required");
        String clean = sanitize(text);
        if (clean.isEmpty()) throw new IllegalArgumentException("text is required");
        String path = escapeSingleQuotes(outputFile.toAbsolutePath().toString());
        String name = escapeSingleQuotes(voice.name());
        if (platform == Platform.WINDOWS) {
            String script = "$s=New-Object System.Speech.Synthesis.SpeechSynthesizer;"
                    + "$s.SelectVoice('" + name + "');"
                    + "$s.SetOutputToWaveFile('" + path + "');"
                    + "$s.Speak([Console]::In.ReadToEnd());$s.Dispose()";
            return new Command(
                    "powershell.exe", List.of("-NoLogo", "-NoProfile", "-NonInteractive", "-Command", script), clean);
        }
        return new Command(
                "/usr/bin/say",
                List.of(
                        "-v",
                        voice.name(),
                        "-o",
                        outputFile.toAbsolutePath().toString(),
                        "--file-format=WAVE",
                        "--data-format=LEI16@22050",
                        "-f",
                        "-"),
                clean);
    }

    /** The fixed executable and arguments that list installed voices on one platform; no text is interpolated. */
    public static Command listCommand(Platform platform) {
        if (platform == Platform.WINDOWS) {
            String script = "$s=New-Object System.Speech.Synthesis.SpeechSynthesizer;"
                    + "$s.GetInstalledVoices() | ForEach-Object { $i=$_.VoiceInfo; "
                    + "[Console]::WriteLine($i.Name + '|' + $i.Culture.Name) };"
                    + "$s.Dispose()";
            return new Command(
                    "powershell.exe", List.of("-NoLogo", "-NoProfile", "-NonInteractive", "-Command", script), "");
        }
        if (platform == Platform.MAC) {
            return new Command("/usr/bin/say", List.of("-v", "?"), "");
        }
        throw new IllegalArgumentException("unsupported platform");
    }

    /** Parses the fixed listing output of {@code powershell.exe} (name|locale) or {@code say -v ?} (name locale). */
    public static List<Voice> parseVoices(Platform platform, String output) {
        if (platform == null || platform == Platform.NONE || output == null || output.isEmpty()) return List.of();
        List<Voice> voices = new ArrayList<>();
        for (String line : output.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) continue;
            if (platform == Platform.WINDOWS) {
                int bar = trimmed.lastIndexOf('|');
                if (bar <= 0 || bar == trimmed.length() - 1) continue;
                addVoice(
                        voices,
                        trimmed.substring(0, bar).strip(),
                        trimmed.substring(bar + 1).strip());
            } else {
                int comment = trimmed.indexOf('#');
                if (comment >= 0) trimmed = trimmed.substring(0, comment).strip();
                if (trimmed.isEmpty()) continue;
                String[] tokens = trimmed.split("\\s+");
                int localeAt = -1;
                for (int i = tokens.length - 1; i >= 1; i--) {
                    if (looksLikeLocale(tokens[i])) {
                        localeAt = i;
                        break;
                    }
                }
                if (localeAt < 1) continue;
                StringBuilder name = new StringBuilder();
                for (int i = 0; i < localeAt; i++) {
                    if (name.length() > 0) name.append(' ');
                    name.append(tokens[i]);
                }
                addVoice(voices, name.toString(), tokens[localeAt]);
            }
        }
        return List.copyOf(voices);
    }

    /** Lists installed voices once; a missing platform, bad runner or timeout yields an empty list, never a failure. */
    public static List<Voice> listVoices(Platform platform, Duration timeout, OutputRunner runner) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (runner == null) throw new IllegalArgumentException("runner required");
        if (platform == null || platform == Platform.NONE) return List.of();
        try {
            return parseVoices(platform, runner.run(listCommand(platform), timeout));
        } catch (Exception unavailable) {
            return List.of();
        }
    }

    public static List<Voice> listVoices(Platform platform) {
        return listVoices(platform, DEFAULT_LIST_TIMEOUT, OutputRunner.system());
    }

    /** The exact process command line: the fixed executable followed by the fixed arguments, never a shell. */
    static List<String> processArguments(Command command) {
        List<String> line = new ArrayList<>(command.arguments().size() + 1);
        line.add(command.executable());
        line.addAll(command.arguments());
        return List.copyOf(line);
    }

    /** Synthesizes one clip through the default process runner with a temp file deleted in a finally block. */
    public static byte[] synthesize(Platform platform, Voice voice, String text, Duration timeout) {
        return synthesize(platform, voice, text, timeout, ProcessRunner.system());
    }

    public static byte[] synthesize(
            Platform platform, Voice voice, String text, Duration timeout, ProcessRunner runner) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        Path output;
        try {
            output = Files.createTempFile("friendai-os-voice-", ".wav");
        } catch (IOException e) {
            throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
        }
        try {
            Command command = command(platform, voice, output, text);
            return runner.run(command, output, timeout);
        } catch (UserFacingException e) {
            throw e;
        } catch (Exception e) {
            throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
        } finally {
            try {
                Files.deleteIfExists(output);
            } catch (IOException ignored) {
                // Best effort: a leftover temp file must never mask the outcome.
            }
        }
    }

    private static void addVoice(List<Voice> voices, String name, String locale) {
        if (name == null || name.isBlank() || locale == null || !looksLikeLocale(locale)) {
            return;
        }
        Voice voice = new Voice(name, locale);
        if (!voices.contains(voice)) voices.add(voice);
    }

    private static boolean looksLikeLocale(String token) {
        if (token == null || token.length() < 2 || token.length() > 32) return false;
        int separator = -1;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '-' || c == '_') {
                if (separator >= 0) return false;
                separator = i;
            } else if (!Character.isLetterOrDigit(c)) {
                return false;
            }
        }
        if (separator < 2 || separator > 3) return false;
        int tail = token.length() - separator - 1;
        return tail >= 2 && tail <= 8;
    }

    private static String normalizeLanguage(String raw) {
        return raw == null ? "" : raw.strip().replace('_', '-').toLowerCase(Locale.ROOT);
    }

    private static String normalizeLocale(String raw) {
        return raw == null ? "" : raw.strip().replace('_', '-');
    }

    private static String escapeSingleQuotes(String value) {
        return value.replace("'", "''");
    }
}
