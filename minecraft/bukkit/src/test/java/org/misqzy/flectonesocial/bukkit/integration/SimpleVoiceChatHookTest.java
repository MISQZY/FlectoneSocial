package org.misqzy.flectonesocial.bukkit.integration;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.LeaveGroupEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.addon.FlectoneSocialAddon;
import org.misqzy.flectonesocial.addon.bridge.VoiceBridge;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.platform.Scheduler;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SimpleVoiceChatHookTest {

    @TempDir
    Path tempDir;

    private SocialCore core;
    private FlectoneSocialAddon addon;
    private Map<UUID, Group> svcGroups;
    private Map<UUID, FakeConnection> svcConnections;
    private VoicechatServerApi fakeApi;

    private static final class FakeConnection {
        final UUID playerUuid;
        volatile boolean connected = true;
        volatile Group group;
        final VoicechatConnection proxy;

        FakeConnection(UUID playerUuid) {
            this.playerUuid = playerUuid;
            ServerPlayer sp = proxy(ServerPlayer.class, (m, args) -> "getUuid".equals(m.getName()) ? playerUuid : null);
            this.proxy = proxy(VoicechatConnection.class, (m, args) -> switch (m.getName()) {
                case "getPlayer" -> sp;
                case "isConnected" -> this.connected;
                case "getGroup" -> this.group;
                case "isInGroup" -> this.group != null;
                case "setGroup" -> {
                    this.group = (Group) args[0];
                    yield null;
                }
                default -> null;
            });
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        Platform platform = new Platform() {
            @Override public File dataFolder() { return tempDir.toFile(); }
            @Override public Logger logger() { return Logger.getLogger("VoiceHookTest"); }
            @Override public String serverId() { return "srv-a"; }
            @Override public Scheduler scheduler() {
                return new Scheduler() {
                    private ScheduledTask done() {
                        return new ScheduledTask() {
                            @Override public void cancel() {}
                            @Override public boolean isCancelled() { return false; }
                        };
                    }
                    @Override public ScheduledTask runAsync(Runnable task) { task.run(); return done(); }
                    @Override public ScheduledTask runSync(Runnable task) { task.run(); return done(); }
                    @Override public ScheduledTask runAsyncTimer(Runnable task, long d, long p) { return done(); }
                };
            }
        };
        core = SocialCore.bootstrap(platform, NetworkMessenger.DISABLED,
                StorageConfig.defaultH2(), SocialFeatureConfig.defaults());
        addon = new FlectoneSocialAddon();
        Field coreField = FlectoneSocialAddon.class.getDeclaredField("core");
        coreField.setAccessible(true);
        coreField.set(addon, core);

        svcGroups = new ConcurrentHashMap<>();
        svcConnections = new ConcurrentHashMap<>();
        fakeApi = proxy(VoicechatServerApi.class, (m, args) -> switch (m.getName()) {
            case "getConnectionOf" -> {
                FakeConnection fc = svcConnections.get(args[0]);
                yield fc != null ? fc.proxy : null;
            }
            case "getGroup" -> svcGroups.get(args[0]);
            case "removeGroup" -> svcGroups.remove(args[0]) != null;
            case "groupBuilder" -> fakeGroupBuilder();
            default -> null;
        });
    }

    @AfterEach
    void tearDown() {
        if (core != null) core.shutdown();
    }

    @Test
    void partyVoiceToggleRenameDisbandAndAccessGuardWork() {
        UUID alice = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        FakeConnection aliceConn = new FakeConnection(alice);
        FakeConnection outsiderConn = new FakeConnection(outsider);
        svcConnections.put(alice, aliceConn);
        svcConnections.put(outsider, outsiderConn);

        Party party = core.parties().createParty(alice, "Alice", "Отряд").party();

        SimpleVoiceChatHook hook = new SimpleVoiceChatHook(() -> addon, Logger.getLogger("VoiceTest"));
        startServer(hook);

        assertTrue(hook.isAvailable());
        assertEquals(VoiceBridge.VoiceStatus.CONNECTED, hook.togglePartyVoice(alice, party));
        assertNotNull(aliceConn.group);
        assertEquals(party.id(), aliceConn.group.getId());
        assertEquals("Отряд", aliceConn.group.getName());
        assertEquals(Group.Type.OPEN, aliceConn.group.getType());
        assertTrue(aliceConn.group.isHidden());

        // Outsider trying to join managed party group is cancelled
        AtomicBoolean cancelled = new AtomicBoolean();
        JoinGroupEvent joinAttempt = proxy(JoinGroupEvent.class, (m, args) -> switch (m.getName()) {
            case "getGroup" -> aliceConn.group;
            case "getConnection" -> outsiderConn.proxy;
            case "cancel" -> { cancelled.set(true); yield true; }
            default -> null;
        });
        hook.onJoinGroup(joinAttempt);
        assertTrue(cancelled.get());

        // Party rename rebuilds SVC group and re-attaches Alice
        Party renamed = core.parties().renameParty(alice, "Очень Длинное Название Новой Группы Игроков").party();
        hook.onPartyRenamed(renamed);
        assertNotNull(aliceConn.group);
        assertEquals(party.id(), aliceConn.group.getId());
        assertTrue(aliceConn.group.getName().length() <= SimpleVoiceChatHook.MAX_SVC_GROUP_NAME_LENGTH);

        // Toggle off disconnects Alice and removes empty group
        assertEquals(VoiceBridge.VoiceStatus.DISCONNECTED, hook.togglePartyVoice(alice, renamed));
        assertNull(aliceConn.group);
        assertNull(svcGroups.get(party.id()));

        // Reconnect and disband -> disconnects Alice & deletes group
        assertEquals(VoiceBridge.VoiceStatus.CONNECTED, hook.togglePartyVoice(alice, renamed));
        assertNotNull(aliceConn.group);
        hook.onPartyDisbanded(party.id());
        assertNull(aliceConn.group);
        assertNull(svcGroups.get(party.id()));
    }

    @Test
    void channelVoiceToggleAndMuteDisconnectWork() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        FakeConnection bobConn = new FakeConnection(bob);
        svcConnections.put(bob, bobConn);

        CustomChannel ch = core.channels().createChannel(alice, "Alice", "Trade", "TRD", null, true).channel();
        core.channels().joinChannel(bob, "Bob", "Trade", null, false);
        ch = core.channels().getChannel("Trade").orElseThrow();

        SimpleVoiceChatHook hook = new SimpleVoiceChatHook(() -> addon, Logger.getLogger("VoiceTest"));
        startServer(hook);

        assertEquals(VoiceBridge.VoiceStatus.CONNECTED, hook.toggleChannelVoice(bob, ch));
        assertNotNull(bobConn.group);
        assertEquals(ch.id(), bobConn.group.getId());

        // Muting Bob in channel removes him from channel voice on invalidation/removal
        core.channels().toggleMuteMember(alice, "Trade", bob);
        hook.onChannelInvalidated("trade", false);
        assertNull(bobConn.group);
    }

    @Test
    void groupTypeResolutionAndNameSanitizationHandleEdgeCases() {
        assertEquals(Group.Type.OPEN, SimpleVoiceChatHook.resolveGroupType(new SocialAddonConfig.Voice(true, false, "OPEN", true)));
        assertEquals(Group.Type.NORMAL, SimpleVoiceChatHook.resolveGroupType(new SocialAddonConfig.Voice(true, false, "normal", true)));
        assertEquals(Group.Type.ISOLATED, SimpleVoiceChatHook.resolveGroupType(new SocialAddonConfig.Voice(true, false, "ISOLATED", true)));
        assertEquals(Group.Type.OPEN, SimpleVoiceChatHook.resolveGroupType(new SocialAddonConfig.Voice(true, false, "invalid", true)));
        assertEquals("Party", SimpleVoiceChatHook.sanitizeGroupName("   ", "Party"));
        assertEquals(24, SimpleVoiceChatHook.sanitizeGroupName("123456789012345678901234567890", "Party").length());
    }

    @Test
    void autoJoinPartyConnectsOnPlayerConnectedWhenEnabled() throws Exception {
        UUID alice = UUID.randomUUID();
        FakeConnection aliceConn = new FakeConnection(alice);
        svcConnections.put(alice, aliceConn);

        // Configure addonConfig with autoJoinParty = true
        SocialAddonConfig cfg = new SocialAddonConfig(
                true, true, null, null, null, null, null,
                new SocialAddonConfig.Voice(true, true, "ISOLATED", false));
        Field addonCfgField = FlectoneSocialAddon.class.getDeclaredField("addonConfig");
        addonCfgField.setAccessible(true);
        @SuppressWarnings("unchecked")
        net.flectone.pulse.config.AddonConfig<SocialAddonConfig> fakeAddonCfg =
                proxy(net.flectone.pulse.config.AddonConfig.class, (m, args) -> "get".equals(m.getName()) ? cfg : null);
        addonCfgField.set(addon, fakeAddonCfg);

        Party party = core.parties().createParty(alice, "Alice", "AutoGroup").party();

        SimpleVoiceChatHook hook = new SimpleVoiceChatHook(() -> addon, Logger.getLogger("VoiceTest"));
        startServer(hook);

        PlayerConnectedEvent connectedEvent = proxy(PlayerConnectedEvent.class, (m, args) ->
                "getConnection".equals(m.getName()) ? aliceConn.proxy : null);
        hook.onPlayerConnected(connectedEvent);

        assertNotNull(aliceConn.group);
        assertEquals(party.id(), aliceConn.group.getId());
        assertEquals(Group.Type.ISOLATED, aliceConn.group.getType());
        assertFalse(aliceConn.group.isHidden());
    }

    @Test
    void playerDisconnectAndLeaveGroupUntrackMembersAndRemoveEmptyGroups() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        FakeConnection aliceConn = new FakeConnection(alice);
        FakeConnection bobConn = new FakeConnection(bob);
        svcConnections.put(alice, aliceConn);
        svcConnections.put(bob, bobConn);

        Party party = core.parties().createParty(alice, "Alice", "Cleanup").party();
        SimpleVoiceChatHook hook = new SimpleVoiceChatHook(() -> addon, Logger.getLogger("VoiceTest"));
        startServer(hook);

        assertEquals(VoiceBridge.VoiceStatus.CONNECTED, hook.togglePartyVoice(alice, party));
        assertEquals(VoiceBridge.VoiceStatus.CONNECTED, hook.togglePartyVoice(bob, party));
        assertEquals(2, hook.trackedMemberCount());

        // Alice leaves the SVC group manually -> tracked count drops to 1, group stays alive for Bob
        Group managedGroup = aliceConn.group;
        aliceConn.group = null;
        LeaveGroupEvent leaveEvent = proxy(LeaveGroupEvent.class, (m, args) -> switch (m.getName()) {
            case "getGroup" -> managedGroup;
            case "getConnection" -> aliceConn.proxy;
            default -> null;
        });
        hook.onLeaveGroup(leaveEvent);
        assertEquals(1, hook.trackedMemberCount());
        assertNotNull(svcGroups.get(party.id()));

        // Bob disconnects from SVC -> tracked count drops to 0 (no memory leak) and empty group is removed
        bobConn.group = null;
        bobConn.connected = false;
        PlayerDisconnectedEvent disconnectEvent = proxy(PlayerDisconnectedEvent.class, (m, args) ->
                "getPlayerUuid".equals(m.getName()) ? bob : null);
        hook.onPlayerDisconnected(disconnectEvent);
        assertEquals(0, hook.trackedMemberCount());
        assertNull(svcGroups.get(party.id()));
    }

    @Test
    void perPlayerVoiceToggleAndVoiceIndicatorsWork() throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        FakeConnection aliceConn = new FakeConnection(alice);
        FakeConnection bobConn = new FakeConnection(bob);
        svcConnections.put(alice, aliceConn);
        svcConnections.put(bob, bobConn);

        // Server default autoJoinParty = false, Alice opts IN via /friend toggle voice
        SocialAddonConfig cfg = new SocialAddonConfig(
                true, true, null, null, null, null, null,
                new SocialAddonConfig.Voice(true, false, "OPEN", true));
        Field addonCfgField = FlectoneSocialAddon.class.getDeclaredField("addonConfig");
        addonCfgField.setAccessible(true);
        @SuppressWarnings("unchecked")
        net.flectone.pulse.config.AddonConfig<SocialAddonConfig> fakeAddonCfg =
                proxy(net.flectone.pulse.config.AddonConfig.class, (m, args) -> "get".equals(m.getName()) ? cfg : null);
        addonCfgField.set(addon, fakeAddonCfg);

        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");
        core.friends().updateSettings(core.friends().getSettings(alice, "Alice").withAutoJoinVoice(true));

        Party party = core.parties().createParty(alice, "Alice", "VoiceSquad").party();
        core.parties().invite(alice, "Alice", bob, "Bob");
        party = core.parties().acceptInvite(bob, "Bob", alice).party();

        SimpleVoiceChatHook hook = new SimpleVoiceChatHook(() -> addon, Logger.getLogger("VoiceTest"));
        startServer(hook);

        hook.onPartyJoined(alice, party);
        hook.onPartyJoined(bob, party);

        assertTrue(hook.isPlayerInVoiceGroup(alice, party.id()));
        assertTrue(hook.isPlayerInAnyVoiceGroup(alice));
        assertFalse(hook.isPlayerInVoiceGroup(bob, party.id()));
        assertFalse(hook.isPlayerInAnyVoiceGroup(bob));
    }

    @Test
    void crossServerVoiceContinuityRestoresPartyAndChannelVoiceWhenAutoJoinDisabled() throws Exception {
        UUID alice = UUID.randomUUID();
        FakeConnection aliceConn = new FakeConnection(alice);
        svcConnections.put(alice, aliceConn);

        // Server has autoJoinParty = false
        SocialAddonConfig cfg = new SocialAddonConfig(
                true, true, null, null, null, null, null,
                new SocialAddonConfig.Voice(true, false, "OPEN", true));
        Field addonCfgField = FlectoneSocialAddon.class.getDeclaredField("addonConfig");
        addonCfgField.setAccessible(true);
        @SuppressWarnings("unchecked")
        net.flectone.pulse.config.AddonConfig<SocialAddonConfig> fakeAddonCfg =
                proxy(net.flectone.pulse.config.AddonConfig.class, (m, args) -> "get".equals(m.getName()) ? cfg : null);
        addonCfgField.set(addon, fakeAddonCfg);

        Party party = core.parties().createParty(alice, "Alice", "CrossServer").party();
        SimpleVoiceChatHook hook = new SimpleVoiceChatHook(() -> addon, Logger.getLogger("VoiceTest"));
        startServer(hook);

        // Remote server reported Alice was in party voice before switching servers
        hook.onRemoteVoiceState(alice, party.id(), true, true);
        PlayerConnectedEvent connectedEvent = proxy(PlayerConnectedEvent.class, (m, args) ->
                "getConnection".equals(m.getName()) ? aliceConn.proxy : null);
        hook.onPlayerConnected(connectedEvent);

        assertNotNull(aliceConn.group);
        assertEquals(party.id(), aliceConn.group.getId());
        assertTrue(hook.isPlayerInVoiceGroup(alice, party.id()));

        // Reset connection, test channel voice continuity and explicit active=false cancellation
        aliceConn.group = null;
        CustomChannel ch = core.channels().createChannel(alice, "Alice", "Radio", "RAD", null, true).channel();
        hook.onRemoteVoiceState(alice, ch.id(), false, true);
        hook.onRemoteVoiceState(alice, ch.id(), false, false); // cancelled before switch
        hook.onPlayerConnected(connectedEvent);
        assertNull(aliceConn.group);

        hook.onRemoteVoiceState(alice, ch.id(), false, true);
        hook.onPlayerConnected(connectedEvent);
        assertNotNull(aliceConn.group);
        assertEquals(ch.id(), aliceConn.group.getId());
    }

    private void startServer(SimpleVoiceChatHook hook) {
        VoicechatServerStartedEvent started = proxy(VoicechatServerStartedEvent.class, (m, args) ->
                "getVoicechat".equals(m.getName()) ? fakeApi : null);
        hook.onServerStarted(started);
    }

    private Group.Builder fakeGroupBuilder() {
        AtomicReference<UUID> id = new AtomicReference<>(UUID.randomUUID());
        AtomicReference<String> name = new AtomicReference<>("Group");
        AtomicBoolean persistent = new AtomicBoolean();
        AtomicBoolean hidden = new AtomicBoolean();
        AtomicReference<Group.Type> type = new AtomicReference<>(Group.Type.NORMAL);
        AtomicReference<Group.Builder> selfRef = new AtomicReference<>();
        Group.Builder builder = proxy(Group.Builder.class, (m, args) -> switch (m.getName()) {
            case "setId" -> { id.set((UUID) args[0]); yield selfRef.get(); }
            case "setName" -> { name.set((String) args[0]); yield selfRef.get(); }
            case "setPassword" -> selfRef.get();
            case "setPersistent" -> { persistent.set((Boolean) args[0]); yield selfRef.get(); }
            case "setHidden" -> { hidden.set((Boolean) args[0]); yield selfRef.get(); }
            case "setType" -> { type.set((Group.Type) args[0]); yield selfRef.get(); }
            case "build" -> {
                UUID gId = id.get();
                String gName = name.get();
                boolean gPers = persistent.get();
                boolean gHidden = hidden.get();
                Group.Type gType = type.get();
                Group created = proxy(Group.class, (gm, gargs) -> switch (gm.getName()) {
                    case "getId" -> gId;
                    case "getName" -> gName;
                    case "isPersistent" -> gPers;
                    case "isHidden" -> gHidden;
                    case "getType" -> gType;
                    case "hasPassword" -> false;
                    default -> null;
                });
                svcGroups.put(gId, created);
                yield created;
            }
            default -> selfRef.get();
        });
        selfRef.set(builder);
        return builder;
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> iface, java.util.function.BiFunction<java.lang.reflect.Method, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[]{iface},
                (p, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> iface.getSimpleName() + "Proxy";
                            case "hashCode" -> System.identityHashCode(p);
                            case "equals" -> p == args[0];
                            default -> null;
                        };
                    }
                    Object res = handler.apply(method, args == null ? new Object[0] : args);
                    if (res != null) return res;
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    return null;
                });
    }
}
