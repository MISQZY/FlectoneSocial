package org.misqzy.flectonesocial.bukkit.integration;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.LeaveGroupEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import org.misqzy.flectonesocial.addon.FlectoneSocialAddon;
import org.misqzy.flectonesocial.addon.bridge.VoiceBridge;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.log.PluginLog;
import org.misqzy.flectonesocial.common.network.SyncMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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
 *
 * <p>Keeps zero direct references to {@code net.flectone.pulse.*} so linkage succeeds even when
 * FlectonePulse loads after Simple Voice Chat, and tracks active members per managed group so
 * disconnects/leaves never leak memory or leave orphaned persistent groups.</p>
 */
public final class SimpleVoiceChatHook implements VoicechatPlugin, VoiceBridge {

    private static final String PLUGIN_ID = "flectonesocial";
    static final int MAX_SVC_GROUP_NAME_LENGTH = 24;
    private static final long REMOTE_VOICE_TTL_MILLIS = 5 * 60_000L;
    private static final int MAX_PENDING_REMOTE_VOICE = 512;

    private record ManagedGroup(
            UUID id,
            boolean party,
            String displayName,
            String normalizedChannelName,
            Group.Type type,
            boolean hidden
    ) {}

    private record RemoteVoiceIntent(UUID groupId, boolean party, long expiresAtMillis) {
        boolean isExpired(long nowMillis) {
            return nowMillis >= expiresAtMillis;
        }
    }

    private volatile Supplier<FlectoneSocialAddon> addonSupplier;
    private final Logger logger;
    private final Map<UUID, ManagedGroup> managedGroups = new ConcurrentHashMap<>();
    private final Map<String, UUID> channelIdByNormalizedName = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> membersByGroup = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> groupByMember = new ConcurrentHashMap<>();
    private final Map<UUID, RemoteVoiceIntent> pendingRemoteVoice = new ConcurrentHashMap<>();
    private final Object groupLock = new Object();

    private volatile VoicechatServerApi serverApi;
    private volatile boolean active = true;

    public SimpleVoiceChatHook(Supplier<FlectoneSocialAddon> addonSupplier, Logger logger) {
        this.addonSupplier = addonSupplier == null ? () -> null : addonSupplier;
        this.logger = logger;
    }

    public void register(BukkitVoicechatService service) {
        service.registerPlugin(this);
    }

    public void shutdown() {
        active = false;
        cleanupAllManagedGroups();
        pendingRemoteVoice.clear();
        serverApi = null;
        addonSupplier = () -> null;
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
        registration.registerEvent(PlayerDisconnectedEvent.class, this::onPlayerDisconnected);
        registration.registerEvent(JoinGroupEvent.class, this::onJoinGroup);
        registration.registerEvent(LeaveGroupEvent.class, this::onLeaveGroup);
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
            membersByGroup.clear();
            groupByMember.clear();
        }
        pendingRemoteVoice.clear();
    }

    void onPlayerConnected(PlayerConnectedEvent event) {
        if (!isAvailable()) return;
        VoicechatConnection conn = event.getConnection();
        if (conn == null || conn.getGroup() != null) return;
        UUID playerUuid = conn.getPlayer().getUuid();

        SocialCore core = currentCore();
        if (core == null) return;
        SocialAddonConfig.Voice voiceCfg = voiceConfig();

        // 1. Cross-server voice continuity: restore active party or channel voice across server switches
        RemoteVoiceIntent intent = pollValidRemoteIntent(playerUuid);
        if (intent != null) {
            if (tryRestoreRemoteIntent(conn, core, playerUuid, intent, voiceCfg)) {
                return;
            }
            // Party or channel may not be synced from SQL on this backend yet
            core.platform().scheduler().runAsync(() -> {
                if (!isAvailable() || core.isClosed()) return;
                if (intent.party()) {
                    core.parties().syncPlayerPartyFromStorage(playerUuid);
                } else {
                    core.channels().loadAllFromStorage();
                }
                VoicechatServerApi api = this.serverApi;
                if (api == null) return;
                VoicechatConnection latest = api.getConnectionOf(playerUuid);
                if (latest != null && latest.isConnected() && latest.getGroup() == null) {
                    tryRestoreRemoteIntent(latest, core, playerUuid, intent, voiceConfig());
                }
            });
            return;
        }

        // 2. Per-player / server-default party voice auto-join.
        // Only take the synchronous fast path when SocialSettings are already cached so a player's
        // persisted opt-out (auto_join_voice = false) is never overridden by server auto_join_party: true.
        Optional<SocialSettings> cachedSettings = core.friends().getCachedSettings(playerUuid);
        if (cachedSettings.isPresent()) {
            if (!cachedSettings.get().effectiveAutoJoinVoice(voiceCfg.autoJoinParty())) {
                return;
            }
            Optional<Party> partyOpt = core.parties().getPartyOf(playerUuid);
            if (partyOpt.isPresent()) {
                connectToPartyGroup(conn, partyOpt.get(), voiceCfg, true);
                return;
            }
        }

        // Fallback when SVC handshake completes before PlayerJoinEvent finished loading party/settings from SQL
        core.platform().scheduler().runAsync(() -> {
            if (!isAvailable() || core.isClosed()) return;
            core.parties().syncPlayerPartyFromStorage(playerUuid);
            Optional<Party> partyOpt = core.parties().getPartyOf(playerUuid);
            if (partyOpt.isEmpty()) return;

            SocialAddonConfig.Voice latestCfg = voiceConfig();
            SocialSettings loaded = core.friends().getSettings(playerUuid, "");
            if (!loaded.effectiveAutoJoinVoice(latestCfg.autoJoinParty())) {
                return;
            }
            VoicechatServerApi api = this.serverApi;
            if (api == null) return;
            VoicechatConnection latest = api.getConnectionOf(playerUuid);
            if (latest != null && latest.isConnected() && latest.getGroup() == null) {
                connectToPartyGroup(latest, partyOpt.get(), latestCfg, true);
            }
        });
    }

    void onPlayerDisconnected(PlayerDisconnectedEvent event) {
        if (!active || event == null) return;
        UUID playerUuid = event.getPlayerUuid();
        if (playerUuid == null) return;
        VoicechatServerApi api = this.serverApi;
        synchronized (groupLock) {
            UUID previousGroup = untrackMember(playerUuid);
            if (previousGroup != null) {
                removeGroupIfEmptyLocked(api, previousGroup);
            }
        }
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
            trackMember(playerUuid, managed.id());
            broadcastVoiceState(playerUuid, managed.id(), managed.party(), true);
        }
    }

    void onLeaveGroup(LeaveGroupEvent event) {
        if (!active || event == null) return;
        Group group = event.getGroup();
        VoicechatConnection conn = event.getConnection();
        if (group == null || conn == null || conn.getPlayer() == null) return;
        UUID groupId = group.getId();
        ManagedGroup managed = managedGroups.get(groupId);
        if (managed == null) return;

        UUID playerUuid = conn.getPlayer().getUuid();
        untrackMemberFromGroup(playerUuid, groupId);
        // Only cancel cross-server voice continuity on an explicit manual leave while still connected;
        // disconnecting during a proxy server switch must preserve remote voice intent.
        if (conn.isConnected()) {
            pendingRemoteVoice.remove(playerUuid);
            broadcastVoiceState(playerUuid, groupId, managed.party(), false);
        }
        removeGroupIfEmpty(this.serverApi, groupId);
    }

    @Override
    public boolean isAvailable() {
        if (!active || serverApi == null) return false;
        FlectoneSocialAddon addon = addonSupplier.get();
        if (addon == null || addon.core() == null) return false;
        return voiceConfig().enable();
    }

    @Override
    public boolean isPlayerInVoiceGroup(UUID playerUuid, UUID groupId) {
        if (playerUuid == null || groupId == null || !isAvailable()) return false;
        if (!groupId.equals(groupByMember.get(playerUuid))) return false;
        VoicechatServerApi api = this.serverApi;
        if (api == null) return false;
        VoicechatConnection conn = api.getConnectionOf(playerUuid);
        if (conn == null || !conn.isConnected() || conn.getGroup() == null
                || !groupId.equals(conn.getGroup().getId())) {
            untrackMemberFromGroup(playerUuid, groupId);
            return false;
        }
        return true;
    }

    @Override
    public boolean isPlayerInAnyVoiceGroup(UUID playerUuid) {
        if (playerUuid == null) return false;
        UUID groupId = groupByMember.get(playerUuid);
        return groupId != null && isPlayerInVoiceGroup(playerUuid, groupId);
    }

    @Override
    public void onRemoteVoiceState(UUID playerUuid, UUID groupId, boolean party, boolean activeState) {
        if (!active || playerUuid == null) return;
        if (!activeState || groupId == null) {
            pendingRemoteVoice.remove(playerUuid);
            return;
        }
        long now = System.currentTimeMillis();
        if (pendingRemoteVoice.size() >= MAX_PENDING_REMOTE_VOICE) {
            pendingRemoteVoice.values().removeIf(i -> i.isExpired(now));
        }
        pendingRemoteVoice.put(playerUuid, new RemoteVoiceIntent(groupId, party, now + REMOTE_VOICE_TTL_MILLIS));
    }

    @Override
    public VoiceStatus togglePartyVoice(UUID playerUuid, Party party) {
        if (party == null) return VoiceStatus.UNAVAILABLE;
        return toggleVoice(playerUuid, party.id(), true, party.name(), null);
    }

    @Override
    public VoiceStatus toggleChannelVoice(UUID playerUuid, CustomChannel channel) {
        if (channel == null) return VoiceStatus.UNAVAILABLE;
        return toggleVoice(playerUuid, channel.id(), false, channel.name(), channel.normalizedName());
    }

    private VoiceStatus toggleVoice(UUID playerUuid, UUID groupId, boolean isParty,
                                    String displayName, String normalizedChannelName) {
        if (playerUuid == null || groupId == null || !isAvailable()) return VoiceStatus.UNAVAILABLE;

        VoicechatServerApi api = this.serverApi;
        if (api == null) return VoiceStatus.UNAVAILABLE;
        VoicechatConnection conn = api.getConnectionOf(playerUuid);
        if (conn == null || !conn.isConnected()) return VoiceStatus.PLAYER_NOT_CONNECTED;

        SocialAddonConfig.Voice cfg = voiceConfig();
        VoiceStatus result;
        synchronized (groupLock) {
            if (!active || !conn.isConnected()) return VoiceStatus.PLAYER_NOT_CONNECTED;
            if (conn.getGroup() != null && groupId.equals(conn.getGroup().getId())) {
                conn.setGroup(null);
                untrackMemberFromGroup(playerUuid, groupId);
                pendingRemoteVoice.remove(playerUuid);
                removeGroupIfEmptyLocked(api, groupId);
                result = VoiceStatus.DISCONNECTED;
            } else {
                Group group = getOrCreateGroupLocked(api, groupId, isParty, displayName, normalizedChannelName, cfg);
                if (group == null) return VoiceStatus.UNAVAILABLE;
                UUID previousGroup = groupByMember.get(playerUuid);
                conn.setGroup(group);
                trackMember(playerUuid, groupId);
                if (previousGroup != null && !previousGroup.equals(groupId)) {
                    removeGroupIfEmptyLocked(api, previousGroup);
                }
                result = VoiceStatus.CONNECTED;
            }
        }
        broadcastVoiceState(playerUuid, groupId, isParty, result == VoiceStatus.CONNECTED);
        return result;
    }

    @Override
    public void onPartyJoined(UUID playerUuid, Party party) {
        if (playerUuid == null || party == null || !isAvailable()) return;
        SocialCore core = currentCore();
        if (core == null) return;
        SocialAddonConfig.Voice voiceCfg = voiceConfig();
        if (!shouldAutoJoinParty(core, playerUuid, voiceCfg)) return;

        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        VoicechatConnection conn = api.getConnectionOf(playerUuid);
        if (conn == null || !conn.isConnected()) return;

        // Avoid pulling a player out of any active voice group (manual SVC group or restored channel voice)
        if (conn.getGroup() != null) return;

        connectToPartyGroup(conn, party, voiceCfg, true);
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
        synchronized (groupLock) {
            ManagedGroup previous = managedGroups.get(channel.id());
            if (previous == null) return;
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
        for (UUID playerUuid : snapshotGroupMembers(channelId)) {
            VoicechatConnection conn = api.getConnectionOf(playerUuid);
            if (conn == null || conn.getGroup() == null || !channelId.equals(conn.getGroup().getId())) {
                untrackMemberFromGroup(playerUuid, channelId);
                continue;
            }
            ChannelMember member = ch.member(playerUuid).orElse(null);
            if (member == null || member.muted()) {
                conn.setGroup(null);
                untrackMemberFromGroup(playerUuid, channelId);
            }
        }
        removeGroupIfEmpty(api, channelId);
    }

    @Override
    public void onConfigReloaded() {
        VoicechatServerApi api = this.serverApi;
        if (api == null) return;
        if (!isAvailable()) {
            cleanupAllManagedGroups();
            return;
        }
        SocialAddonConfig.Voice cfg = voiceConfig();
        for (ManagedGroup mg : new ArrayList<>(managedGroups.values())) {
            rebuildGroupIfChanged(api, mg.id(), mg.party(), mg.displayName(), mg.normalizedChannelName(), cfg);
        }
    }

    // Visible for tests
    int trackedMemberCount() {
        return groupByMember.size();
    }

    private void connectToPartyGroup(VoicechatConnection conn, Party party, SocialAddonConfig.Voice cfg,
                                     boolean broadcast) {
        connectToManagedGroup(conn, party.id(), true, party.name(), null, cfg, broadcast);
    }

    private void connectToChannelGroup(VoicechatConnection conn, CustomChannel channel, SocialAddonConfig.Voice cfg,
                                       boolean broadcast) {
        connectToManagedGroup(conn, channel.id(), false, channel.name(), channel.normalizedName(), cfg, broadcast);
    }

    private void connectToManagedGroup(VoicechatConnection conn, UUID groupId, boolean isParty,
                                       String displayName, String normalizedChannelName,
                                       SocialAddonConfig.Voice cfg, boolean broadcast) {
        VoicechatServerApi api = this.serverApi;
        if (api == null || conn == null || conn.getPlayer() == null) return;
        UUID playerUuid = conn.getPlayer().getUuid();
        boolean connected = false;
        synchronized (groupLock) {
            if (!active || !conn.isConnected()) return;
            Group group = getOrCreateGroupLocked(api, groupId, isParty, displayName, normalizedChannelName, cfg);
            if (group != null) {
                UUID previousGroup = groupByMember.get(playerUuid);
                conn.setGroup(group);
                trackMember(playerUuid, groupId);
                if (previousGroup != null && !previousGroup.equals(groupId)) {
                    removeGroupIfEmptyLocked(api, previousGroup);
                }
                connected = true;
            }
        }
        if (connected && broadcast) {
            broadcastVoiceState(playerUuid, groupId, isParty, true);
        }
    }

    private boolean tryRestoreRemoteIntent(VoicechatConnection conn, SocialCore core, UUID playerUuid,
                                           RemoteVoiceIntent intent, SocialAddonConfig.Voice cfg) {
        if (intent.party()) {
            Optional<Party> partyOpt = core.parties().getPartyOf(playerUuid);
            if (partyOpt.isPresent() && partyOpt.get().id().equals(intent.groupId())) {
                // Re-broadcast so subsequent multi-hop switches (A -> B -> C) preserve voice state
                connectToPartyGroup(conn, partyOpt.get(), cfg, true);
                return true;
            }
            return false;
        }
        for (CustomChannel ch : core.channels().getChannelsOf(playerUuid)) {
            if (ch.id().equals(intent.groupId())) {
                boolean allowed = ch.member(playerUuid).map(m -> !m.muted()).orElse(false);
                if (allowed) {
                    connectToChannelGroup(conn, ch, cfg, true);
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    private RemoteVoiceIntent pollValidRemoteIntent(UUID playerUuid) {
        RemoteVoiceIntent intent = pendingRemoteVoice.remove(playerUuid);
        if (intent == null || intent.isExpired(System.currentTimeMillis())) {
            return null;
        }
        return intent;
    }

    private static boolean shouldAutoJoinParty(SocialCore core, UUID playerUuid, SocialAddonConfig.Voice cfg) {
        return core.friends().getCachedSettings(playerUuid)
                .map(s -> s.effectiveAutoJoinVoice(cfg.autoJoinParty()))
                .orElse(cfg.autoJoinParty());
    }

    private void broadcastVoiceState(UUID playerUuid, UUID groupId, boolean isParty, boolean activeState) {
        SocialCore core = currentCore();
        if (core == null || !core.featureConfig().proxySyncEnabled() || !core.messenger().isEnabled()) return;
        core.messenger().send(new SyncMessage.VoiceState(
                core.platform().serverId(), playerUuid, groupId, isParty, activeState));
    }

    private Group getOrCreateGroupLocked(VoicechatServerApi api, UUID id, boolean isParty,
                                         String rawName, String normalizedChannelName,
                                         SocialAddonConfig.Voice cfg) {
        String safeName = sanitizeGroupName(rawName, isParty ? "Party" : "Channel");
        Group.Type targetType = resolveGroupType(cfg);
        boolean hidden = cfg.hiddenGroups();

        Group existing = api.getGroup(id);
        ManagedGroup tracked = managedGroups.get(id);
        if (existing != null && tracked != null
                && tracked.displayName().equals(safeName)
                && tracked.type() == targetType
                && tracked.hidden() == hidden) {
            if (!Objects.equals(tracked.normalizedChannelName(), normalizedChannelName)) {
                managedGroups.put(id, new ManagedGroup(id, isParty, safeName, normalizedChannelName, targetType, hidden));
            }
            return existing;
        }
        if (existing != null) {
            return rebuildGroupLocked(api, id, isParty, safeName, normalizedChannelName, targetType, hidden);
        }
        return buildGroupLocked(api, id, isParty, safeName, normalizedChannelName, targetType, hidden);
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
                if (!Objects.equals(tracked.normalizedChannelName(), normalizedChannelName)) {
                    managedGroups.put(id, new ManagedGroup(id, isParty, safeName, normalizedChannelName, targetType, hidden));
                }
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
                    trackMember(conn.getPlayer().getUuid(), id);
                }
            }
        } else {
            removeManagedGroupLocked(null, id, true);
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
        untrackMemberFromGroup(playerUuid, groupId);
        pendingRemoteVoice.computeIfPresent(playerUuid, (k, v) -> groupId.equals(v.groupId()) ? null : v);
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
            removeManagedGroupLocked(api, groupId, true);
        }
    }

    private void removeManagedGroupLocked(VoicechatServerApi api, UUID groupId, boolean clearRemoteIntents) {
        ManagedGroup removed = managedGroups.remove(groupId);
        if (removed != null && removed.normalizedChannelName() != null) {
            channelIdByNormalizedName.remove(removed.normalizedChannelName(), groupId);
        }
        if (clearRemoteIntents) {
            pendingRemoteVoice.values().removeIf(i -> groupId.equals(i.groupId()));
        }
        if (api != null) {
            for (VoicechatConnection conn : findConnectionsInGroup(api, groupId)) {
                conn.setGroup(null);
            }
            api.removeGroup(groupId);
        }
        clearGroupMembers(groupId);
    }

    private void removeGroupIfEmpty(VoicechatServerApi api, UUID groupId) {
        if (api == null || groupId == null) return;
        synchronized (groupLock) {
            removeGroupIfEmptyLocked(api, groupId);
        }
    }

    private void removeGroupIfEmptyLocked(VoicechatServerApi api, UUID groupId) {
        if (api == null || groupId == null) return;
        if (!managedGroups.containsKey(groupId)) return;
        if (!findConnectionsInGroup(api, groupId).isEmpty()) return;
        // Local group is empty, but the party/channel may still be active on other servers -> preserve pendingRemoteVoice
        removeManagedGroupLocked(api, groupId, false);
    }

    private void cleanupAllManagedGroups() {
        VoicechatServerApi api = this.serverApi;
        synchronized (groupLock) {
            for (UUID groupId : new ArrayList<>(managedGroups.keySet())) {
                removeManagedGroupLocked(api, groupId, true);
            }
            managedGroups.clear();
            channelIdByNormalizedName.clear();
            membersByGroup.clear();
            groupByMember.clear();
        }
    }

    private List<VoicechatConnection> findConnectionsInGroup(VoicechatServerApi api, UUID groupId) {
        List<VoicechatConnection> matches = new ArrayList<>();
        for (UUID uuid : snapshotGroupMembers(groupId)) {
            VoicechatConnection conn = api.getConnectionOf(uuid);
            if (conn != null && conn.getGroup() != null && groupId.equals(conn.getGroup().getId())) {
                matches.add(conn);
            } else {
                untrackMemberFromGroup(uuid, groupId);
            }
        }
        return matches;
    }

    private void trackMember(UUID playerUuid, UUID groupId) {
        if (playerUuid == null || groupId == null) return;
        UUID prev = groupByMember.put(playerUuid, groupId);
        if (prev != null && !prev.equals(groupId)) {
            Set<UUID> prevSet = membersByGroup.get(prev);
            if (prevSet != null) {
                prevSet.remove(playerUuid);
                if (prevSet.isEmpty()) membersByGroup.remove(prev, prevSet);
            }
        }
        membersByGroup.computeIfAbsent(groupId, ignored -> ConcurrentHashMap.newKeySet()).add(playerUuid);
    }

    private UUID untrackMember(UUID playerUuid) {
        UUID prev = groupByMember.remove(playerUuid);
        if (prev != null) {
            Set<UUID> set = membersByGroup.get(prev);
            if (set != null) {
                set.remove(playerUuid);
                if (set.isEmpty()) membersByGroup.remove(prev, set);
            }
        }
        return prev;
    }

    private void untrackMemberFromGroup(UUID playerUuid, UUID groupId) {
        groupByMember.remove(playerUuid, groupId);
        Set<UUID> set = membersByGroup.get(groupId);
        if (set != null) {
            set.remove(playerUuid);
            if (set.isEmpty()) membersByGroup.remove(groupId, set);
        }
    }

    private void clearGroupMembers(UUID groupId) {
        Set<UUID> members = membersByGroup.remove(groupId);
        if (members != null) {
            for (UUID uuid : members) {
                groupByMember.remove(uuid, groupId);
            }
        }
    }

    private List<UUID> snapshotGroupMembers(UUID groupId) {
        Set<UUID> members = membersByGroup.get(groupId);
        return (members == null || members.isEmpty()) ? List.of() : List.copyOf(members);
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
