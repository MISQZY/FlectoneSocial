package org.misqzy.flectonesocial.addon;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.dispatcher.MessageDispatcher;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.Tag;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.EventMetadata;
import net.flectone.pulse.model.event.message.MessageFormattingEvent;
import net.flectone.pulse.model.event.message.MessagePrepareEvent;
import net.flectone.pulse.model.event.message.ProxyMessageEvent;
import net.flectone.pulse.model.event.message.context.MessageContext;
import net.flectone.pulse.model.event.player.PlayerJoinEvent;
import net.flectone.pulse.model.event.player.PlayerQuitEvent;
import net.flectone.pulse.module.command.spy.SpyModule;
import net.flectone.pulse.module.message.chat.model.Chat;
import net.flectone.pulse.module.message.chat.model.ChatMessageContext;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.platform.sender.ProxySender;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.PlayerSwitchService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.addon.bridge.PulseLimitResolver;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.PulseProxyMessenger;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;
import org.misqzy.flectonesocial.addon.listener.PulseSocialListener;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.network.SyncMessageCodec;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.platform.Scheduler;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class PulseAddonIntegrationTest {

    @TempDir
    Path tempDir;

    private SocialCore core;

    @BeforeEach
    void setUp() {
        Platform platform = new Platform() {
            @Override public File dataFolder() { return tempDir.toFile(); }
            @Override public Logger logger() { return Logger.getLogger("AddonIntegrationTest"); }
            @Override public String serverId() { return "srv-a"; }
            @Override public Scheduler scheduler() {
                return new Scheduler() {
                    private ScheduledTask done() {
                        return new ScheduledTask() {
                            private boolean cancelled;
                            @Override public void cancel() { cancelled = true; }
                            @Override public boolean isCancelled() { return cancelled; }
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
    }

    @AfterEach
    void tearDown() {
        if (core != null) core.shutdown();
    }

    @Test
    void pulseLimitResolverOverridesDefaultDownwardUpwardAndUnlimited() {
        UUID lowUser = UUID.randomUUID();
        UUID highUser = UUID.randomUUID();
        UUID unlimitedUser = UUID.randomUUID();
        UUID plainUser = UUID.randomUUID();

        Map<UUID, FPlayer> players = Map.of(
                lowUser, fakePlayer(lowUser, "Low", true),
                highUser, fakePlayer(highUser, "High", true),
                unlimitedUser, fakePlayer(unlimitedUser, "VIP", true),
                plainUser, fakePlayer(plainUser, "Plain", true)
        );
        FPlayerService fPlayerService = proxy(FPlayerService.class, (m, args) -> {
            if ("getFPlayer".equals(m.getName()) && args[0] instanceof UUID u) {
                return players.getOrDefault(u, FPlayer.UNKNOWN);
            }
            return null;
        });

        Map<UUID, Set<String>> grants = Map.of(
                lowUser, Set.of("flectonesocial.friends.limit.10"),
                highUser, Set.of("flectonesocial.friends.limit.25", "flectonesocial.friends.limit.150"),
                unlimitedUser, Set.of("flectonesocial.friends.limit.unlimited"),
                plainUser, Set.of()
        );
        PermissionChecker checker = proxy(PermissionChecker.class, (m, args) -> {
            if ("check".equals(m.getName()) && args[0] instanceof FPlayer fp && args[1] instanceof String perm) {
                return grants.getOrDefault(fp.uuid(), Set.of()).contains(perm);
            }
            return false;
        });

        SocialAddonConfig cfg = new SocialAddonConfig(
                true, true, null,
                new SocialAddonConfig.Limits(List.of(10, 25, 50, 150), List.of(4, 8), List.of(1, 3)),
                null, null, null);
        PulseLimitResolver resolver = new PulseLimitResolver(() -> fPlayerService, () -> checker, () -> cfg);

        assertEquals(10, resolver.maxFriends(lowUser, 50));      // overrides default downward
        assertEquals(150, resolver.maxFriends(highUser, 50));    // highest tier wins
        assertEquals(0, resolver.maxFriends(unlimitedUser, 50)); // unlimited
        assertEquals(50, resolver.maxFriends(plainUser, 50));    // fallback default
        assertEquals(0, resolver.maxFriends(plainUser, 0));      // default unlimited preserved
    }

    @Test
    void pulseProxyMessengerDecodesForeignServerAndIgnoresOwnOrForeignAddon() throws Exception {
        PulseProxyMessenger messenger = new PulseProxyMessenger(Logger.getLogger("ProxyTest"));
        ProxyRegistry registry = proxy(ProxyRegistry.class, (m, args) -> "hasEnabledProxy".equals(m.getName()));
        ProxySender sender = proxy(ProxySender.class, (m, args) -> null);
        FPlayerService players = proxy(FPlayerService.class, (m, args) -> FPlayer.UNKNOWN);
        messenger.attach(registry, sender, players);

        AtomicReference<SyncMessage> received = new AtomicReference<>();
        messenger.setIncomingHandler(received::set);

        SyncMessage remote = new SyncMessage.FriendChat("srv-b", UUID.randomUUID(), "RemoteUser", "hello");
        byte[] payload = SyncMessageCodec.encode(remote);

        // Remote packet -> processed & delivered
        ProxyMessageEvent event = new ProxyMessageEvent(false, false, false, "srv-b",
                ModuleName.ADDON, FPlayer.UNKNOWN, UUID.randomUUID(), payload);
        ProxyMessageEvent result = (ProxyMessageEvent) messenger.onProxyMessage(event);
        assertTrue(result.processed());
        assertEquals(remote, received.get());

        // Foreign addon payload -> ignored (processed remains false)
        received.set(null);
        ProxyMessageEvent foreign = new ProxyMessageEvent(false, false, false, "srv-b",
                ModuleName.ADDON, FPlayer.UNKNOWN, UUID.randomUUID(), new byte[]{0, 3, 'X', 'Y', 'Z'});
        ProxyMessageEvent foreignResult = (ProxyMessageEvent) messenger.onProxyMessage(foreign);
        assertFalse(foreignResult.processed());
        assertNull(received.get());

        // Own server echo -> ignored
        ProxyMessageEvent echo = new ProxyMessageEvent(false, false, true, "srv-a",
                ModuleName.ADDON, FPlayer.UNKNOWN, UUID.randomUUID(), payload);
        ProxyMessageEvent echoResult = (ProxyMessageEvent) messenger.onProxyMessage(echo);
        assertFalse(echoResult.processed());
        assertNull(received.get());
    }

    @Test
    void listenerDoesNotHijackGlobalChatAndReportsSpyOnNativePartyChat() {
        UUID aliceId = UUID.randomUUID();
        FPlayer alice = fakePlayer(aliceId, "Alice", true);
        core.friends().loadPlayer(aliceId, "Alice");
        core.friends().setChatMode(aliceId, "Alice", ChatMode.PARTY, null);
        core.parties().createParty(aliceId, "Alice", "Squad");

        FPlayerService players = proxy(FPlayerService.class, (m, args) -> {
            if ("getFPlayer".equals(m.getName()) && aliceId.equals(args[0])) return alice;
            return FPlayer.UNKNOWN;
        });

        AtomicBoolean spyCalled = new AtomicBoolean();
        SpyModule spyModule = proxy(SpyModule.class, (m, args) -> {
            if ("checkChat".equals(m.getName())) spyCalled.set(true);
            return null;
        });

        AtomicReference<MessageContext> dispatchedContext = new AtomicReference<>();
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> {
            if ("dispatch".equals(m.getName()) && args.length >= 1 && args[0] instanceof EventMetadata meta) {
                dispatchedContext.set(meta.resolveMessageContext(alice));
            }
            return null;
        });

        AtomicReference<String> resolvedDisplayName = new AtomicReference<>();
        MessagePipeline pipeline = proxy(MessagePipeline.class, (m, args) -> {
            if ("messageTag".equals(m.getName())) return TagResolver.empty();
            if ("resolver".equals(m.getName()) && args.length == 2 && "display_name".equals(args[0])) {
                resolvedDisplayName.set(((Component) args[1]).toString());
                return TagResolver.empty();
            }
            if ("resolver".equals(m.getName())) return TagResolver.empty();
            return null;
        });

        SocialMessageConfig msgCfg = new SocialMessageConfig(true, null, null,
                new SocialMessageConfig.Placeholders(
                        new SocialMessageConfig.SameParty(true, true, "<fcolor:2>[P] ", ""),
                        new SocialMessageConfig.SameFriend(true, "<fcolor:2>♥ ", "")
                ));
        AddonConfig<SocialMessageConfig> msgAddonCfg = fakeAddonConfig(msgCfg);
        AddonConfig<SocialCommandConfig> cmdAddonCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgAddonCfg, cmdAddonCfg, loc);
        messageSender.attach(dispatcher, pipeline, null);

        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, null, null, spyModule);

        PulseSocialListener listener = new PulseSocialListener(
                core, chatDispatcher, players, null, pipeline, () -> msgCfg);

        // 1. Speaking in native "global" chat MUST NOT be hijacked even though ChatMode was PARTY
        ChatMessageContext globalCtx = fakeChatContext(alice, "global", "hello everyone");
        MessagePrepareEvent globalEvent = new MessagePrepareEvent(
                ModuleName.MESSAGE_CHAT, null, globalCtx, null);
        MessagePrepareEvent globalRes = (MessagePrepareEvent) listener.onMessagePrepare(globalEvent);
        assertFalse(globalRes.cancelled());
        assertFalse(spyCalled.get());
        // Stale ChatMode.PARTY should be synced back to DEFAULT
        assertEquals(ChatMode.DEFAULT, core.friends().getCachedSettings(aliceId).orElseThrow().chatMode());

        // 2. Speaking in native "party" chat cancels event AND reports to SpyModule
        ChatMessageContext partyCtx = fakeChatContext(alice, "party", "rush B");
        MessagePrepareEvent partyEvent = new MessagePrepareEvent(
                ModuleName.MESSAGE_CHAT, null, partyCtx, null);
        MessagePrepareEvent partyRes = (MessagePrepareEvent) listener.onMessagePrepare(partyEvent);
        assertTrue(partyRes.cancelled());
        assertTrue(spyCalled.get());

        // 3. Cross-server message from unknown sender binds <display_name> to remote senderName
        messageSender.sendChat(null, "RemoteAlice", List.of(alice), "party", Map.of("sender", "RemoteAlice"), "hi from lobby");
        assertNotNull(resolvedDisplayName.get());
        assertTrue(resolvedDisplayName.get().contains("RemoteAlice"));
        assertNotNull(dispatchedContext.get());

        // 4. Relational <same_party> tag expands in MessageFormattingEvent
        MessageContext fmtCtx = MessageContext.builder()
                .module(ModuleName.MESSAGE_CHAT)
                .sender(alice)
                .receiver(alice)
                .message("<same_party><display_name>: hi")
                .build();
        MessageFormattingEvent fmtRes = (MessageFormattingEvent) listener.onMessageFormatting(new MessageFormattingEvent(fmtCtx));
        assertEquals("<fcolor:2>[P] <display_name>: hi", fmtRes.context().message());
    }

    @Test
    void proxyServerSwitchSuppressesFalseJoinAndQuitNotifications() {
        UUID aliceId = UUID.randomUUID();
        UUID bobId = UUID.randomUUID();
        FPlayer alice = fakePlayer(aliceId, "Alice", true);
        FPlayer bob = fakePlayer(bobId, "Bob", true);

        core.friends().loadPlayer(aliceId, "Alice");
        core.friends().loadPlayer(bobId, "Bob");
        core.friends().sendRequest(aliceId, "Alice", bobId, "Bob");
        core.friends().acceptRequest(bobId, "Bob", aliceId);

        Map<UUID, FPlayer> playersMap = Map.of(aliceId, alice, bobId, bob);
        FPlayerService players = proxy(FPlayerService.class, (m, args) -> {
            if ("getFPlayer".equals(m.getName()) && args[0] instanceof UUID u) {
                return playersMap.getOrDefault(u, FPlayer.UNKNOWN);
            }
            return FPlayer.UNKNOWN;
        });

        AtomicBoolean switching = new AtomicBoolean(true);
        PlayerSwitchService switchService = proxy(PlayerSwitchService.class, (m, args) ->
                "isSwitching".equals(m.getName()) ? switching.get() : null);
        ProxyRegistry proxyRegistry = proxy(ProxyRegistry.class, (m, args) ->
                "hasEnabledProxy".equals(m.getName()));

        AtomicInteger dispatches = new AtomicInteger();
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> {
            if ("dispatch".equals(m.getName())) dispatches.incrementAndGet();
            return null;
        });

        SocialMessageConfig msgCfg = new SocialMessageConfig(true, null, null, null);
        AddonConfig<SocialMessageConfig> msgAddonCfg = fakeAddonConfig(msgCfg);
        AddonConfig<SocialCommandConfig> cmdAddonCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgAddonCfg, cmdAddonCfg, loc);
        messageSender.attach(dispatcher, null, null);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, null, null, null);

        PulseSocialListener listener = new PulseSocialListener(
                core, chatDispatcher, players, null, switchService, proxyRegistry, null, () -> msgCfg);

        // 1. Server switch quit (isSwitching=true) must NOT notify friends offline
        listener.onPlayerQuit(new PlayerQuitEvent(alice));
        assertEquals(0, dispatches.get());

        // 2. Server switch join on target server must NOT notify friends online
        listener.onPlayerJoin(new PlayerJoinEvent(alice));
        assertEquals(0, dispatches.get());

        // 3. PLAYER_CONNECTED with firstTime=false (server switch) must NOT notify
        ProxyMessageEvent switchConnect = new ProxyMessageEvent(
                false, false, true, "", ModuleName.PLAYER_CONNECTED, alice, UUID.randomUUID(), new byte[]{0});
        listener.onProxyPlayerState(switchConnect);
        assertEquals(0, dispatches.get());

        // 4. PLAYER_CONNECTED with firstTime=true (initial proxy login) MUST notify Bob
        ProxyMessageEvent initialConnect = new ProxyMessageEvent(
                false, false, true, "", ModuleName.PLAYER_CONNECTED, alice, UUID.randomUUID(), new byte[]{1});
        listener.onProxyPlayerState(initialConnect);
        assertEquals(1, dispatches.get());

        // 5. Real proxy disconnect (isSwitching=false) MUST notify Bob
        switching.set(false);
        listener.onPlayerQuit(new PlayerQuitEvent(alice));
        assertEquals(2, dispatches.get());
    }

    private static FPlayer fakePlayer(UUID uuid, String name, boolean online) {
        return FPlayer.builder()
                .id(Math.abs(uuid.hashCode()) + 1)
                .uuid(uuid)
                .name(name)
                .online(online)
                .build();
    }

    private static ChatMessageContext fakeChatContext(FPlayer sender, String chatName, String body) {
        Chat chat = new Chat(chatName, null, null);
        return proxy(ChatMessageContext.class, (m, args) -> switch (m.getName()) {
            case "chat" -> chat;
            case "sender" -> sender;
            case "receiver" -> sender;
            case "string", "message" -> body;
            default -> null;
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> AddonConfig<T> fakeAddonConfig(T value) {
        return proxy(AddonConfig.class, (m, args) -> "get".equals(m.getName()) ? value : null);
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
                    if (rt == Tag.class) return Tag.selfClosingInserting(Component.empty());
                    if (Set.class.isAssignableFrom(rt)) return Set.of();
                    if (Collection.class.isAssignableFrom(rt)) return List.of();
                    return null;
                });
    }
}
