package org.misqzy.flectonesocial.bukkit.integration;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.service.FPlayerService;
import org.misqzy.flectonesocial.addon.FlectoneSocialAddon;
import org.misqzy.flectonesocial.addon.bridge.VoiceBridge;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.log.PluginLog;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Optional Simple Voice Chat integration allowing party and custom channel members to join
 * dedicated Simple Voice Chat groups (with configurable group type, hidden visibility, and
 * optional auto-join for parties).
 */
public final class SimpleVoiceChatHook implements VoicechatPlugin, VoiceBridge {

    private static final String PLUGIN_ID = "flectonesocial";
    static final int MAX_SVC_GROUP_NAME_LENGTH = 24;

    private record ManagedGroup(
            UUID id,
            boolean party,
            String displayName,
            String normalizedChannelName,
            Group.Type type,
            boolean hidden
    ) {}

    private final Supplier<FlectoneSocialAddon> addonSupplier;
    private final Logger logger;
    private final Map<UUID, ManagedGroup> managedGroups = new ConcurrentHashMap<>();
    private final Map<String, UUID> channelIdByNormalizedName = new ConcurrentHashMap<>();
    private final Set<UUID> knownConnectedMembers = ConcurrentHashMap.newKeySet();
    private final Object groupLock = new Object();

    private volatile VoicechatServerApi serverApi;
    private volatile boolean active = true;

    public SimpleVoiceChatHook(Supplier<FlectoneSocialAddon> addonSupplier, Logger logger) {
        this.addonSupplier = addonSupplier;
        this.logger = logger;
    }

    public void register(BukkitVoicechatService service) {
        service.registerPlugin(this);
    }

    public void shutdown() {
        active = false;
        cleanupAllManagedGroups();
        serverApi = null;
    }

    @Override
    public String getPluginId() {
        return PLUGIN_ID;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, this::onServerStarted);
        registration.registerEvent(VoicechatServerStoppedEvent.class, this::onServerStopped);
        registration.registerEvent(PlayerConnectedEvent.class, this::onPlayerConnected);
        registration.registerEvent(JoinGroupEvent.class, this::onJoinGroup);
    }

    // Visible for tests
    void onServerStarted(VoicechatServerStartedEvent event) {
        this.serverApi = event.getVoicechat();
    }

    void onServerStopped(VoicechatServerStoppedEvent event) {
        this.serverApi = null;
        synchronized (groupLock) {
            managedGroups.clear();
            channelIdByNormalizedName.clear();
            knownConnectedMembers.clear();
        }
    }

    void onPlayerConnected(PlayerConnectedEvent event) {
        if (!isAvailable()) return;
        SocialAddonConfig.Voice voiceCfg = voiceConfig();
        if (!voiceCfg.autoJoinParty()) return;

        VoicechatConnection conn = event.getConnection();
        if (conn == null || conn.getGroup() != null) return;
        UUID playerUuid = conn.getPlayer().getUuid();

        SocialCore core = currentCore();
        if (core == null) return;
        Optional<Party> partyOpt = core.parties().getPartyOf(playerUuid);
        if (partyOpt.isPresent()) {
            connectToPartyGroup(conn, partyOpt.get(), voiceCfg);
            return;
        }
        // Fallback when SVC handshake completes before PlayerJoinEvent finished syncing party from SQL
        core.platform().scheduler().runAsync(() -> {
            if (!isAvailable() || !voiceConfig().autoJoinParty()) return;
            core.parties().syncPlayerPartyFromStorage(playerUuid);
            core.parties().getPartyOf(playerUuid).ifPresent(party -> {
                VoicechatServerApi api = this.serverApi;
                if (api == null) return;
                VoicechatConnection latest = api.getConnectionOf(playerUuid);
                if (latest != null && latest.getGroup() == null) {
                    connectToPartyGroup(latest, party, voiceConfig());
                }
            });
        });
    }

    void onJoinGroup(JoinGroupEvent event) {
        if (!active) return;
        Group group = event.getGroup();
        VoicechatConnection conn = event.getConnection();
        if (group == null || conn == null) return;

        ManagedGroup managed = managedGroups.get(group.getId());
        if (managed == null) return;

        SocialCore core = currentCore();
        if (core == null) {
            event.cancel();
            return;
        }
        UUID playerUuid = conn.getPlayer().getUuid();
        boolean allowed;
        if (managed.party()) {
            allowed = core.parties().getPartyById(managed.id())
                    .map(p -> p.isMember(playerUuid))
                    .orElse(false);
        } else {
            allowed = core.channels().getChannel(managed.normalizedChannelName())
                    .flatMap(ch -> ch.member(playerUuid))
                    .map(m -> !m.muted())
                    .orElse(false);
        }
        if (!allowed) {
            event.cancel();
        } else {
            knownConnectedMembers.add(playerUuid);
        }
    }

    @Override
    public boolean isAvailable() {
        if (!active || serverApi == null) return false;
        FlectoneSocialAddon addon = addonSupplier.get();
        if (addon == null || addon.core() == null) return false;
        return voiceConfig().enable();
    }

    @Override
    public VoiceStatus togglePartyVoice(UUID playerUuid, Party party) {
        if (playerUuid == null || party == null) return VoiceStatus.UNAVAILABLE;
        if (!isAvailable()) return VoiceStatus.UNAVAILABLE;

        VoicechatServerApi api = this.serverApi;
        if (api == null) return VoiceStatus.UNAVAILABLE;
        VoicechatConnection conn = api.getConnectionOf(playerUuid);
        if (conn == null || !conn.isConnected()) return VoiceStatus.PLAYER_NOT_CONNECTED;

        if (conn.getGroup() != null && party.id().equals(conn.getGroup().getId())) {
            conn.setGroup(null);
            removeGroupIfEmpty(api, party.id());
            return VoiceStatus.DISCONNECTED;
        }

        Group group = getOrCreateGroup(api, party.id(), true, party.name(), null, voiceConfig());
        if (group == null) return VoiceStatus.UNAVAILABLE;
        conn.setGroup(group);
        knownConnectedMembers.add(playerUuid);
        return VoiceStatus.CONNECTED;
    }

    @Override
    public VoiceStatus toggleChannelVoice(UUID playerUuid, CustomChannel channel) {
        if (playerUuid == null || channel == null) return VoiceStatus.UNAVAILABLE;
        if (!isAvailable()) return VoiceStatus.UNAVAILABLE;

        VoicechatServerApi api = this.serverApi;
        if (api == null) return VoiceStatus.UNAVAILABLE;
        VoicechatConnection conn = api.getConnectionOf(playerUuid);
        if (conn == null || !conn.isConnected()) return VoiceStatus.PLAYER_NOT_CONNECTED;

        if (conn.getGroup() != null && channel.id().equals(conn.getGroup().getId())) {
            conn.setGroup(null);
            removeGroupIfEmpty(api, channel.id());
            return VoiceStatus.DISCONNECTED;
        }

        Group group = getOrCreateGroup(api, channel.id(), false, channel.name(), channel.normalizedName(), voiceConfig());
        if (group == null) return VoiceStatus.UNAVAILABLE;
        conn.setGroup(group);
        knownConnectedMembers.add(playerUuid);
        return VoiceStatus.CONNECTED;
    }

    @Override
    public void onPartyJoined(UUID playerUuid, Party party) {
        if (playerUuid == null || party == null || !isAvailable()) return;
        SocialAddonConfig.Voice voiceCfg = voiceConfig();
        if (!voiceCfg.autoJoinParty()) return;

        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        VoicechatConnection conn = api.getConnectionOf(playerUuid);
        if (conn == null || !conn.isConnected()) return;

        // Avoid pulling a player out of an unrelated manual SVC group
        Group current = conn.getGroup();
        if (current != null && !managedGroups.containsKey(current.getId())) return;
        if (current != null && party.id().equals(current.getId())) return;

        connectToPartyGroup(conn, party, voiceCfg);
    }

    @Override
    public void onPartyMemberLeft(UUID playerUuid, UUID partyId) {
        disconnectFromGroup(playerUuid, partyId);
    }

    @Override
    public void onPartyDisbanded(UUID partyId) {
        removeManagedGroup(partyId);
    }

    @Override
    public void onPartyRenamed(Party party) {
        if (party == null || !isAvailable()) return;
        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        if (!managedGroups.containsKey(party.id())) return;
        rebuildGroupIfChanged(api, party.id(), true, party.name(), null, voiceConfig());
    }

    @Override
    public void onChannelMemberRemoved(UUID playerUuid, UUID channelId) {
        disconnectFromGroup(playerUuid, channelId);
    }

    @Override
    public void onChannelDeleted(UUID channelId) {
        removeManagedGroup(channelId);
    }

    @Override
    public void onChannelRenamed(CustomChannel channel) {
        if (channel == null || !isAvailable()) return;
        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        ManagedGroup previous = managedGroups.get(channel.id());
        if (previous == null) return;
        synchronized (groupLock) {
            if (previous.normalizedChannelName() != null) {
                channelIdByNormalizedName.remove(previous.normalizedChannelName(), channel.id());
            }
            channelIdByNormalizedName.put(channel.normalizedName(), channel.id());
        }
        rebuildGroupIfChanged(api, channel.id(), false, channel.name(), channel.normalizedName(), voiceConfig());
    }

    @Override
    public void onChannelInvalidated(String normalizedChannelName, boolean deleted) {
        if (normalizedChannelName == null || normalizedChannelName.isBlank()) return;
        String key = normalizedChannelName.trim().toLowerCase(Locale.ROOT);
        UUID channelId = channelIdByNormalizedName.get(key);
        if (channelId == null) return;
        if (deleted) {
            removeManagedGroup(channelId);
            return;
        }
        VoicechatServerApi api = this.serverApi;
        SocialCore core = currentCore();
        if (api == null || core == null) return;

        Optional<CustomChannel> chOpt = core.channels().getChannel(key);
        if (chOpt.isEmpty()) {
            removeManagedGroup(channelId);
            return;
        }
        CustomChannel ch = chOpt.get();
        for (UUID playerUuid : collectLocalCandidates()) {
            VoicechatConnection conn = api.getConnectionOf(playerUuid);
            if (conn == null || conn.getGroup() == null || !channelId.equals(conn.getGroup().getId())) continue;
            ChannelMember member = ch.member(playerUuid).orElse(null);
            if (member == null || member.muted()) {
                conn.setGroup(null);
            }
        }
        removeGroupIfEmpty(api, channelId);
    }

    @Override
    public void onConfigReloaded() {
        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        SocialAddonConfig.Voice cfg = voiceConfig();
        if (!cfg.enable()) {
            cleanupAllManagedGroups();
            return;
        }
        for (ManagedGroup mg : new ArrayList<>(managedGroups.values())) {
            rebuildGroupIfChanged(api, mg.id(), mg.party(), mg.displayName(), mg.normalizedChannelName(), cfg);
        }
    }

    private void connectToPartyGroup(VoicechatConnection conn, Party party, SocialAddonConfig.Voice cfg) {
        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        Group group = getOrCreateGroup(api, party.id(), true, party.name(), null, cfg);
        if (group != null) {
            conn.setGroup(group);
            knownConnectedMembers.add(conn.getPlayer().getUuid());
        }
    }

    private Group getOrCreateGroup(VoicechatServerApi api, UUID id, boolean isParty,
                                   String rawName, String normalizedChannelName,
                                   SocialAddonConfig.Voice cfg) {
        String safeName = sanitizeGroupName(rawName, isParty ? "Party" : "Channel");
        Group.Type targetType = resolveGroupType(cfg);
        boolean hidden = cfg.hiddenGroups();

        synchronized (groupLock) {
            Group existing = api.getGroup(id);
            ManagedGroup tracked = managedGroups.get(id);
            if (existing != null && tracked != null
                    && tracked.displayName().equals(safeName)
                    && tracked.type() == targetType
                    && tracked.hidden() == hidden) {
                return existing;
            }
            if (existing != null) {
                return rebuildGroupLocked(api, id, isParty, safeName, normalizedChannelName, targetType, hidden);
            }
            return buildGroupLocked(api, id, isParty, safeName, normalizedChannelName, targetType, hidden);
        }
    }

    private void rebuildGroupIfChanged(VoicechatServerApi api, UUID id, boolean isParty,
                                       String rawName, String normalizedChannelName,
                                       SocialAddonConfig.Voice cfg) {
        String safeName = sanitizeGroupName(rawName, isParty ? "Party" : "Channel");
        Group.Type targetType = resolveGroupType(cfg);
        boolean hidden = cfg.hiddenGroups();
        synchronized (groupLock) {
            ManagedGroup tracked = managedGroups.get(id);
            if (tracked == null) return;
            if (tracked.displayName().equals(safeName)
                    && tracked.type() == targetType
                    && tracked.hidden() == hidden
                    && api.getGroup(id) != null) {
                return;
            }
            rebuildGroupLocked(api, id, isParty, safeName, normalizedChannelName, targetType, hidden);
        }
    }

    private Group rebuildGroupLocked(VoicechatServerApi api, UUID id, boolean isParty,
                                     String safeName, String normalizedChannelName,
                                     Group.Type targetType, boolean hidden) {
        List<VoicechatConnection> currentMembers = findConnectionsInGroup(api, id);
        for (VoicechatConnection conn : currentMembers) {
            conn.setGroup(null);
        }
        api.removeGroup(id);
        Group rebuilt = buildGroupLocked(api, id, isParty, safeName, normalizedChannelName, targetType, hidden);
        if (rebuilt != null) {
            for (VoicechatConnection conn : currentMembers) {
                if (conn.isConnected()) {
                    conn.setGroup(rebuilt);
                }
            }
        }
        return rebuilt;
    }

    private Group buildGroupLocked(VoicechatServerApi api, UUID id, boolean isParty,
                                   String safeName, String normalizedChannelName,
                                   Group.Type targetType, boolean hidden) {
        try {
            Group group = api.groupBuilder()
                    .setId(id)
                    .setName(safeName)
                    .setPersistent(true)
                    .setHidden(hidden)
                    .setType(targetType)
                    .build();
            managedGroups.put(id, new ManagedGroup(id, isParty, safeName, normalizedChannelName, targetType, hidden));
            if (!isParty && normalizedChannelName != null) {
                channelIdByNormalizedName.put(normalizedChannelName, id);
            }
            return group;
        } catch (RuntimeException e) {
            PluginLog.warn(logger, "creating Simple Voice Chat group '" + safeName + "'", e);
            return null;
        }
    }

    private void disconnectFromGroup(UUID playerUuid, UUID groupId) {
        if (playerUuid == null || groupId == null) return;
        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        VoicechatConnection conn = api.getConnectionOf(playerUuid);
        if (conn != null && conn.getGroup() != null && groupId.equals(conn.getGroup().getId())) {
            conn.setGroup(null);
        }
        removeGroupIfEmpty(api, groupId);
    }

    private void removeManagedGroup(UUID groupId) {
        if (groupId == null) return;
        VoicechatServerApi api = this.serverApi;
        synchronized (groupLock) {
            ManagedGroup removed = managedGroups.remove(groupId);
            if (removed != null && removed.normalizedChannelName() != null) {
                channelIdByNormalizedName.remove(removed.normalizedChannelName(), groupId);
            }
            if (api == null) return;
            for (VoicechatConnection conn : findConnectionsInGroup(api, groupId)) {
                conn.setGroup(null);
            }
            api.removeGroup(groupId);
        }
    }

    private void removeGroupIfEmpty(VoicechatServerApi api, UUID groupId) {
        if (api == null || groupId == null) return;
        synchronized (groupLock) {
            if (!managedGroups.containsKey(groupId)) return;
            if (!findConnectionsInGroup(api, groupId).isEmpty()) return;
            ManagedGroup removed = managedGroups.remove(groupId);
            if (removed != null && removed.normalizedChannelName() != null) {
                channelIdByNormalizedName.remove(removed.normalizedChannelName(), groupId);
            }
            api.removeGroup(groupId);
        }
    }

    private void cleanupAllManagedGroups() {
        VoicechatServerApi api = this.serverApi;
        synchronized (groupLock) {
            for (UUID groupId : new ArrayList<>(managedGroups.keySet())) {
                if (api != null) {
                    for (VoicechatConnection conn : findConnectionsInGroup(api, groupId)) {
                        conn.setGroup(null);
                    }
                    api.removeGroup(groupId);
                }
            }
            managedGroups.clear();
            channelIdByNormalizedName.clear();
            knownConnectedMembers.clear();
        }
    }

    private List<VoicechatConnection> findConnectionsInGroup(VoicechatServerApi api, UUID groupId) {
        List<VoicechatConnection> matches = new ArrayList<>();
        for (UUID uuid : collectLocalCandidates()) {
            VoicechatConnection conn = api.getConnectionOf(uuid);
            if (conn != null && conn.getGroup() != null && groupId.equals(conn.getGroup().getId())) {
                matches.add(conn);
            }
        }
        return matches;
    }

    private Set<UUID> collectLocalCandidates() {
        Set<UUID> candidates = new LinkedHashSet<>(knownConnectedMembers);
        FlectoneSocialAddon addon = addonSupplier.get();
        FPlayerService players = addon != null ? addon.fPlayerService() : null;
        if (players != null) {
            for (FPlayer fp : players.getPlatformFPlayers()) {
                if (fp != null && !fp.isUnknown() && !fp.isConsole()) {
                    candidates.add(fp.uuid());
                }
            }
        }
        return candidates;
    }

    private SocialCore currentCore() {
        FlectoneSocialAddon addon = addonSupplier.get();
        return addon != null ? addon.core() : null;
    }

    private SocialAddonConfig.Voice voiceConfig() {
        FlectoneSocialAddon addon = addonSupplier.get();
        SocialAddonConfig cfg = addon != null ? addon.addonConfig() : null;
        return cfg != null ? cfg.safeVoice() : new SocialAddonConfig.Voice(true, false, "OPEN", true);
    }

    static Group.Type resolveGroupType(SocialAddonConfig.Voice cfg) {
        return switch (cfg.safeGroupType()) {
            case "NORMAL" -> Group.Type.NORMAL;
            case "ISOLATED" -> Group.Type.ISOLATED;
            default -> Group.Type.OPEN;
        };
    }

    static String sanitizeGroupName(String raw, String fallback) {
        String name = (raw == null || raw.isBlank()) ? fallback : raw.trim();
        if (name.length() > MAX_SVC_GROUP_NAME_LENGTH) {
            name = name.substring(0, MAX_SVC_GROUP_NAME_LENGTH).trim();
        }
        return name.isEmpty() ? fallback : name;
    }
}
