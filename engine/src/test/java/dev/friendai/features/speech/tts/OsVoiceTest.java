package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OsVoiceTest {
    @Test
    void voiceSelectionMatchesOnlyTheRequestedLanguageAndNeverSubstitutes() {
        List<OsVoice.Voice> voices = List.of(
                new OsVoice.Voice("Anna", "ru-RU"),
                new OsVoice.Voice("David", "en-US"),
                new OsVoice.Voice("Haruka", "ja-JP"));
        assertEquals(
                "Anna", OsVoice.selectVoice("ru", "en_US", voices).orElseThrow().name());
        assertEquals(
                "David",
                OsVoice.selectVoice("auto", "en_US", voices).orElseThrow().name());
        assertEquals(
                "Haruka",
                OsVoice.selectVoice("ja-JP", "en_US", voices).orElseThrow().name());
        assertEquals(Optional.empty(), OsVoice.selectVoice("de-DE", "en_US", voices));
        assertEquals(Optional.empty(), OsVoice.selectVoice("", "", voices));
        assertEquals(OsVoice.Platform.WINDOWS, OsVoice.detect("Windows 11"));
        assertEquals(OsVoice.Platform.MAC, OsVoice.detect("Mac OS X"));
        assertEquals(OsVoice.Platform.NONE, OsVoice.detect("Linux"));
    }

    @Test
    void commandsUseFixedExecutablesStdinAndNeutralizedText() {
        OsVoice.Voice voice = new OsVoice.Voice("O'Voice", "en-US");
        Path output = Path.of("C:/temp/voice.wav");
        OsVoice.Command windows = OsVoice.command(
                OsVoice.Platform.WINDOWS, voice, output, "Hello [[secret]]\u0000  world " + "x".repeat(600));
        assertEquals("powershell.exe", windows.executable());
        assertTrue(windows.arguments().contains("-NoProfile"));
        assertFalse(windows.arguments().stream().anyMatch(arg -> arg.contains("Hello")));
        assertEquals(OsVoice.MAX_TEXT_CHARS, windows.stdin().length());
        assertFalse(windows.stdin().contains("[["));
        assertTrue(windows.arguments().stream().anyMatch(arg -> arg.contains("O''Voice")), "single quotes are escaped");
        assertFalse(windows.arguments().stream().anyMatch(arg -> arg.contains("[[secret]]")));
        assertTrue(windows.stdin().contains("Hello"));
        assertFalse(windows.stdin().contains("[[secret]]"));
        assertFalse(windows.stdin().contains("\u0000"));

        OsVoice.Command mac = OsVoice.command(OsVoice.Platform.MAC, voice, output, "Hola [[x]]");
        assertEquals("/usr/bin/say", mac.executable());
        assertTrue(mac.arguments().contains("-f"));
        assertFalse(mac.arguments().stream().anyMatch(arg -> arg.contains("Hola")));
        assertTrue(mac.stdin().startsWith("Hola"));
        assertThrows(IllegalArgumentException.class, () -> OsVoice.command(OsVoice.Platform.NONE, voice, output, "x"));
        assertThrows(IllegalArgumentException.class, () -> OsVoice.command(OsVoice.Platform.MAC, voice, output, "  "));
    }

    @Test
    void synthesisPassesTimeoutDeletesTempFileAndRejectsNonPositiveTimeout() {
        AtomicReference<Path> output = new AtomicReference<>();
        AtomicReference<Duration> timeout = new AtomicReference<>();
        OsVoice.Voice voice = new OsVoice.Voice("Anna", "ru-RU");
        byte[] bytes = OsVoice.synthesize(
                OsVoice.Platform.WINDOWS, voice, "Привет", Duration.ofSeconds(3), (command, file, limit) -> {
                    output.set(file);
                    timeout.set(limit);
                    assertTrue(Files.isRegularFile(file), "temp output exists before the runner");
                    Files.write(file, new byte[] {1, 2, 3});
                    return new byte[] {9, 8};
                });
        assertEquals(2, bytes.length);
        assertEquals(Duration.ofSeconds(3), timeout.get());
        assertFalse(Files.exists(output.get()), "temp file is removed after synthesis");
        assertThrows(
                IllegalArgumentException.class,
                () -> OsVoice.synthesize(OsVoice.Platform.MAC, voice, "x", Duration.ZERO, (c, f, t) -> new byte[0]));
    }

    @Test
    void processArgumentsKeepTheFixedExecutableAndAllArgumentsWithoutShellInterpolation() {
        OsVoice.Command command = OsVoice.command(
                OsVoice.Platform.WINDOWS, new OsVoice.Voice("Anna", "ru-RU"), Path.of("C:/temp/out.wav"), "Hello");
        List<String> line = OsVoice.processArguments(command);
        assertEquals("powershell.exe", line.getFirst());
        assertEquals(1 + command.arguments().size(), line.size());
        assertEquals(command.arguments(), line.subList(1, line.size()));
        assertTrue(line.contains("-NonInteractive"));
    }

    @Test
    void voiceListingUsesFixedCommandsParsesBothPlatformsAndBoundsFailures() {
        OsVoice.Command windowsList = OsVoice.listCommand(OsVoice.Platform.WINDOWS);
        assertEquals("powershell.exe", windowsList.executable());
        assertTrue(windowsList.arguments().contains("-Command"));
        assertTrue(windowsList.arguments().getLast().contains("GetInstalledVoices"));
        assertEquals(
                List.of(new OsVoice.Voice("Microsoft Anna", "ru_RU"), new OsVoice.Voice("David", "en-US")),
                OsVoice.parseVoices(
                        OsVoice.Platform.WINDOWS, "Microsoft Anna|ru_RU\r\nDavid|en-US\r\n\r\ngarbage line\r\n"));

        OsVoice.Command macList = OsVoice.listCommand(OsVoice.Platform.MAC);
        assertEquals("/usr/bin/say", macList.executable());
        assertEquals(List.of("-v", "?"), macList.arguments());
        assertEquals(
                List.of(new OsVoice.Voice("Bad News", "en-US"), new OsVoice.Voice("Anna", "ru-RU")),
                OsVoice.parseVoices(
                        OsVoice.Platform.MAC,
                        "Bad News            en_US    # hello\nAnna                ru_RU    # privet\nbroken\n"));

        assertEquals(
                List.of(new OsVoice.Voice("Anna", "ru-RU")),
                OsVoice.listVoices(OsVoice.Platform.WINDOWS, Duration.ofSeconds(2), (command, timeout) -> {
                    assertEquals(Duration.ofSeconds(2), timeout);
                    return "Anna|ru-RU\n";
                }));
        AtomicInteger calls = new AtomicInteger();
        assertTrue(OsVoice.listVoices(OsVoice.Platform.MAC, Duration.ofSeconds(2), (command, timeout) -> {
                    calls.incrementAndGet();
                    throw new IllegalStateException("say failed");
                })
                .isEmpty());
        assertEquals(1, calls.get());
        assertTrue(OsVoice.listVoices(OsVoice.Platform.NONE, Duration.ofSeconds(2), (command, timeout) -> "ignored")
                .isEmpty());
        assertEquals(List.of(), OsVoice.parseVoices(OsVoice.Platform.WINDOWS, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> OsVoice.listVoices(OsVoice.Platform.WINDOWS, Duration.ZERO, (command, timeout) -> ""));
    }
}
