package dev.friendai.foundation.diagnostics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.TreeMap;

/**
 * A stable, redacted identity for the effective conditions captured in a diagnostic bundle. Only the supplied
 * already-sanitized facts are hashed; keys are ordered so two captures with identical conditions compare equal and
 * any changed limit, version, provider or workload changes the fingerprint.
 */
public final class DiagnosticFingerprint {
    private DiagnosticFingerprint() {}

    /** Canonical sorted facts joined with newlines, then the SHA-256 hex digest prefixed with {@code sha256:}. */
    public static String compute(Map<String, String> facts) {
        TreeMap<String, String> sorted = new TreeMap<>();
        if (facts != null) {
            facts.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null) sorted.put(key, value);
            });
        }
        StringBuilder text = new StringBuilder();
        sorted.forEach((key, value) -> text.append(key.replace("\n", " "))
                .append('=')
                .append(value.replace("\n", " "))
                .append('\n'));
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("sha256:").append(digest.length * 2);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >> 4) & 0xf, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            return "unavailable";
        }
    }

    /** The canonical key/value ordering used for display beside the digest. */
    public static Map<String, String> canonical(Map<String, String> facts) {
        TreeMap<String, String> sorted = new TreeMap<>();
        if (facts != null) {
            facts.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null) sorted.put(key, value);
            });
        }
        return java.util.Collections.unmodifiableMap(sorted);
    }
}
