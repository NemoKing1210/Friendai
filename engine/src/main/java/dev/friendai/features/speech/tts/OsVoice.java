package dev.friendai.features.speech.tts;

import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
                Process process = new ProcessBuilder(command.executable())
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
