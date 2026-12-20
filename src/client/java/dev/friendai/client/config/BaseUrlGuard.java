package dev.friendai.client.config;

import dev.friendai.features.settings.SettingsTransferPolicy;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.ServerConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The screen-side inputs for {@link SettingsTransferPolicy}: whether the active profile has a key for Quick Start,
 * and which base-URL changes need the confirmation naming only the new host. Pure over the config records, so the
 * save path and the unit tests make the same decision.
 */
final class BaseUrlGuard {
    private BaseUrlGuard() {}

    /** Whether the active dialogue profile has a non-blank stored key (an environment reference counts). */
    static boolean quickStartKeyPresent(ServerConfig server) {
        ServerConfig.ProfileConfig profile = activeProfile(server);
        return profile != null && profile.apiKey != null && !profile.apiKey.isBlank();
    }

    static String activeProvider(ServerConfig server) {
        ServerConfig.ProfileConfig profile = activeProfile(server);
        return profile == null || profile.provider == null ? "" : profile.provider;
    }

    /**
     * New hosts whose stored key would start receiving requests after Save: a changed dialogue profile base URL, or
     * a changed voice cloud base URL, each only when that entry holds a non-blank key. Only hosts are returned;
     * no key, path or query is ever included.
     */
    static List<String> changedHosts(
            ServerConfig oldServer, ServerConfig newServer, ClientConfig oldClient, ClientConfig newClient) {
        List<String> hosts = new ArrayList<>();
        if (newServer != null && newServer.profiles != null) {
            ServerConfig.ProfileConfig next = newServer.profiles.get(newServer.activeProfile);
            ServerConfig.ProfileConfig previous = oldServer == null || oldServer.profiles == null
                    ? null
                    : oldServer.profiles.get(newServer.activeProfile);
            if (next != null) {
                boolean storedKey = next.apiKey != null && !next.apiKey.isBlank();
                addHost(
                        hosts,
                        SettingsTransferPolicy.confirmBaseUrlChange(
                                previous == null ? null : previous.baseUrl, next.baseUrl, storedKey));
            }
        }
        if (newClient != null && newClient.voice != null) {
            if (newClient.voice.stt != null) {
                addCloudHosts(
                        hosts,
                        oldClient == null || oldClient.voice == null || oldClient.voice.stt == null
                                ? null
                                : oldClient.voice.stt.cloud,
                        newClient.voice.stt.cloud);
            }
            if (newClient.voice.tts != null) {
                addCloudHosts(
                        hosts,
                        oldClient == null || oldClient.voice == null || oldClient.voice.tts == null
                                ? null
                                : oldClient.voice.tts.cloud,
                        newClient.voice.tts.cloud);
            }
        }
        return List.copyOf(hosts);
    }

    private static ServerConfig.ProfileConfig activeProfile(ServerConfig server) {
        if (server == null || server.profiles == null || server.activeProfile == null) return null;
        return server.profiles.get(server.activeProfile);
    }

    private static void addCloudHosts(
            List<String> hosts,
            Map<String, ClientConfig.CloudSettings> previous,
            Map<String, ClientConfig.CloudSettings> next) {
        if (next == null) return;
        for (Map.Entry<String, ClientConfig.CloudSettings> entry : next.entrySet()) {
            ClientConfig.CloudSettings after = entry.getValue();
            if (after == null) continue;
            ClientConfig.CloudSettings before = previous == null ? null : previous.get(entry.getKey());
            boolean storedKey = after.apiKey != null && !after.apiKey.isBlank();
            addHost(
                    hosts,
                    SettingsTransferPolicy.confirmBaseUrlChange(
                            before == null ? null : before.baseUrl, after.baseUrl, storedKey));
        }
    }

    private static void addHost(List<String> hosts, SettingsTransferPolicy.HostChangeConfirmation change) {
        if (!change.requiresConfirmation()) return;
        String host = change.newHost();
        if (host == null) return;
        if (!hosts.contains(host)) hosts.add(host);
    }
}
