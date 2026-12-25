package org.misqzy.flectonesocial.addon;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.constant.SettingText;
import net.flectone.pulse.dispatcher.MessageDispatcher;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.Tag;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.library.cloud.cloud.Command;
import net.flectone.pulse.library.cloud.cloud.CommandManager;
import net.flectone.pulse.library.cloud.cloud.execution.ExecutionCoordinator;
import net.flectone.pulse.library.cloud.cloud.internal.CommandRegistrationHandler;
import net.flectone.pulse.library.cloud.cloud.parser.ArgumentParseResult;
import net.flectone.pulse.library.cloud.cloud.parser.standard.StringParser;
import net.flectone.pulse.library.cloud.cloud.suggestion.Suggestion;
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
import net.flectone.pulse.parser.string.MessageParser;
import net.flectone.pulse.parser.string.SingleMessageParser;
import net.flectone.pulse.platform.adapter.PlatformPlayerAdapter;
import net.flectone.pulse.platform.registry.CommandRegistry;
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
import org.misqzy.flectonesocial.addon.command.SocialCommands;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;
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
                null, null, null, null);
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
        FPlayerService players = proxy(FPlayerService.class, (m, args) ->
                "getFPlayer".equals(m.getName()) ? FPlayer.UNKNOWN : null);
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
            if ("getFPlayer".equals(m.getName())) {
                return aliceId.equals(args[0]) ? alice : FPlayer.UNKNOWN;
            }
            return null;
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
        FPlayerService players = proxy(FPlayerService.class, (m, args) -> switch (m.getName()) {
            case "getFPlayer" -> args[0] instanceof UUID u
                    ? playersMap.getOrDefault(u, FPlayer.UNKNOWN)
                    : FPlayer.UNKNOWN;
            case "getPlatformFPlayers" -> List.of(alice);
            default -> null;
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
                core, chatDispatcher, players, null, switchService, proxyRegistry, null, null, () -> msgCfg);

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

    @Test
    void commandsRegisterOncePerRootAcceptCyrillicAndProvideSuggestions() {
        UUID aliceId = UUID.randomUUID();
        UUID bobId = UUID.randomUUID();
        FPlayer alice = fakePlayer(aliceId, "Alice", true);
        FPlayer bob = fakePlayer(bobId, "Bob", true);
        core.friends().loadPlayer(aliceId, "Alice");
        core.friends().loadPlayer(bobId, "Bob");

        FPlayerService players = proxy(FPlayerService.class, (m, args) -> switch (m.getName()) {
            case "getFPlayer" -> {
                if (aliceId.equals(args[0]) || "Alice".equals(args[0])) yield alice;
                if (bobId.equals(args[0]) || "Bob".equals(args[0])) yield bob;
                yield FPlayer.UNKNOWN;
            }
            case "getOnlineFPlayers" -> List.of(alice, bob);
            default -> null;
        });

        PermissionChecker checker = proxy(PermissionChecker.class, (m, args) -> "check".equals(m.getName()));
        ProxyRegistry proxyRegistry = proxy(ProxyRegistry.class, (m, args) -> false);
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> null);
        MessagePipeline pipeline = proxy(MessagePipeline.class, (m, args) -> TagResolver.empty());

        AddonConfig<SocialAddonConfig> addonCfg = fakeAddonConfig(new SocialAddonConfig(true, true, null, null, null, null, null, null));
        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        AddonConfig<SocialPermissionConfig> permCfg = fakeAddonConfig(new SocialPermissionConfig(null, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        messageSender.attach(dispatcher, pipeline, null);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, null, null, null);

        StringParser<FPlayer> cloudSingle = new StringParser<>(StringParser.StringMode.SINGLE);
        StringParser<FPlayer> cloudGreedy = new StringParser<>(StringParser.StringMode.GREEDY);
        SingleMessageParser singleParser = cloudSingle::parse;
        MessageParser greedyParser = cloudGreedy::parse;

        CommandManager<FPlayer> manager = new CommandManager<>(
                ExecutionCoordinator.simpleCoordinator(),
                CommandRegistrationHandler.nullCommandRegistrationHandler()) {
            @Override
            public boolean hasPermission(FPlayer sender, String permission) {
                return true;
            }
        };

        // Emulate FlectonePulse's CommandRegistryImpl: rejects duplicate registerCommand for the same root!
        Set<String> registeredRootNames = new java.util.HashSet<>();
        CommandRegistry registry = proxy(CommandRegistry.class, (m, args) -> {
            if ("registerCommand".equals(m.getName())) {
                @SuppressWarnings("unchecked")
                var fn = (java.util.function.Function<CommandManager<FPlayer>, Command.Builder<FPlayer>>) args[0];
                Command<FPlayer> built = fn.apply(manager).build();
                String rootName = built.rootComponent().name();
                assertTrue(registeredRootNames.add(rootName),
                        "CommandRegistryImpl ignores duplicate root registrations for: " + rootName);
                manager.command(built);
            }
            return null;
        });

        SocialCommands commands = new SocialCommands(
                core, messageSender, chatDispatcher, players, null, proxyRegistry, checker, pipeline,
                null, null, singleParser, greedyParser, addonCfg, cmdCfg, permCfg, () -> {});
        commands.registerAll(registry);

        assertEquals(Set.of("friend", "party", "channel", "flectonesocial"), registeredRootNames);

        // Execute Cyrillic multi-word party create & rename
        manager.commandExecutor().executeCommand(alice, "party create Моя крутая группа").join();
        assertTrue(core.parties().getPartyOf(aliceId).isPresent());
        assertEquals("Моя крутая группа", core.parties().getPartyOf(aliceId).orElseThrow().name());

        manager.commandExecutor().executeCommand(alice, "party rename Супер Отряд").join();
        assertEquals("Супер Отряд", core.parties().getPartyOf(aliceId).orElseThrow().name());

        // Execute Cyrillic channel create & rename
        manager.commandExecutor().executeCommand(alice, "channel create Торговля ТОРГ").join();
        assertTrue(core.channels().getChannel("Торговля").isPresent());
        assertEquals("ТОРГ", core.channels().getChannel("Торговля").orElseThrow().tag());

        manager.commandExecutor().executeCommand(alice, "channel rename Торговля Рынок РНК").join();
        assertTrue(core.channels().getChannel("Торговля").isEmpty());
        assertTrue(core.channels().getChannel("Рынок").isPresent());
        assertEquals("РНК", core.channels().getChannel("Рынок").orElseThrow().tag());

        // Verify tab-completion suggestions for subcommands and optional args
        List<String> partyActions = manager.suggestionFactory().suggestImmediately(alice, "party ").list()
                .stream().map(Suggestion::suggestion).toList();
        assertTrue(partyActions.contains("create"));
        assertTrue(partyActions.contains("rename"));
        assertTrue(partyActions.contains("invite"));
        assertTrue(partyActions.contains("voice"));

        List<String> channelActions = manager.suggestionFactory().suggestImmediately(alice, "channel ").list()
                .stream().map(Suggestion::suggestion).toList();
        assertTrue(channelActions.contains("rename"));
        assertTrue(channelActions.contains("voice"));

        AtomicInteger partyVoiceToggles = new AtomicInteger();
        AtomicInteger channelVoiceToggles = new AtomicInteger();
        chatDispatcher.setVoiceBridge(new org.misqzy.flectonesocial.addon.bridge.VoiceBridge() {
            @Override public boolean isAvailable() { return true; }
            @Override public VoiceStatus togglePartyVoice(UUID playerUuid, org.misqzy.flectonesocial.common.domain.Party party) {
                partyVoiceToggles.incrementAndGet();
                return VoiceStatus.CONNECTED;
            }
            @Override public VoiceStatus toggleChannelVoice(UUID playerUuid, org.misqzy.flectonesocial.common.domain.CustomChannel channel) {
                channelVoiceToggles.incrementAndGet();
                return VoiceStatus.CONNECTED;
            }
        });
        manager.commandExecutor().executeCommand(alice, "party voice").join();
        manager.commandExecutor().executeCommand(alice, "channel voice Рынок").join();
        assertEquals(1, partyVoiceToggles.get());
        assertEquals(1, channelVoiceToggles.get());

        List<String> partyInviteTargets = manager.suggestionFactory().suggestImmediately(alice, "party invite ").list()
                .stream().map(Suggestion::suggestion).toList();
        assertTrue(partyInviteTargets.contains("Bob"));

        List<String> friendToggles = manager.suggestionFactory().suggestImmediately(alice, "friend toggle ").list()
                .stream().map(Suggestion::suggestion).toList();
        assertEquals(List.of("requests", "notify", "party", "voice"), friendToggles);

        // /friend toggle voice flips per-player autoJoinVoice setting
        manager.commandExecutor().executeCommand(alice, "friend toggle voice").join();
        assertEquals(Boolean.TRUE, core.friends().getCachedSettings(aliceId).orElseThrow().autoJoinVoice());
        manager.commandExecutor().executeCommand(alice, "friend toggle voice").join();
        assertEquals(Boolean.FALSE, core.friends().getCachedSettings(aliceId).orElseThrow().autoJoinVoice());

        List<String> channelInviteTargets = manager.suggestionFactory().suggestImmediately(alice, "channel invite Рынок ").list()
                .stream().map(Suggestion::suggestion).toList();
        assertTrue(channelInviteTargets.contains("Рынок Bob"));

        // /friend add -> tab-complete /friend cancel -> /friend cancel clears outgoing & incoming requests
        manager.commandExecutor().executeCommand(alice, "friend add Bob").join();
        assertEquals(1, core.friends().getCachedOutgoingRequests(aliceId).size());
        List<String> cancelTargets = manager.suggestionFactory().suggestImmediately(alice, "friend cancel ").list()
                .stream().map(Suggestion::suggestion).toList();
        assertEquals(List.of("Bob"), cancelTargets);

        manager.commandExecutor().executeCommand(alice, "friend cancel Bob").join();
        assertTrue(core.friends().getCachedOutgoingRequests(aliceId).isEmpty());
        assertTrue(core.friends().getCachedIncomingRequests(bobId).isEmpty());
    }

    @Test
    void remotePartyNoticeDeliversOnlyToLocalPlayersOnThisServer() {
        UUID localId = UUID.randomUUID();
        UUID remoteId = UUID.randomUUID();
        FPlayer localPlayer = fakePlayer(localId, "LocalAlice", true);
        FPlayer remotePlayer = fakePlayer(remoteId, "RemoteBob", true); // online on another server!

        Map<UUID, FPlayer> map = Map.of(localId, localPlayer, remoteId, remotePlayer);
        FPlayerService players = proxy(FPlayerService.class, (m, args) ->
                "getFPlayer".equals(m.getName())
                        ? (args[0] instanceof UUID u ? map.getOrDefault(u, FPlayer.UNKNOWN) : FPlayer.UNKNOWN)
                        : null);

        // Only localPlayer is physically connected to this backend server
        PlatformPlayerAdapter localAdapter = proxy(PlatformPlayerAdapter.class, (m, args) ->
                "isOnline".equals(m.getName()) && localId.equals(args[0]));

        AtomicInteger deliveredCount = new AtomicInteger();
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> {
            if ("dispatch".equals(m.getName())) deliveredCount.incrementAndGet();
            return null;
        });

        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        messageSender.attach(dispatcher, null, null);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, null, null, null, localAdapter);

        // Both localId and remoteId are in recipients, but only localPlayer should receive a dispatch on this server
        chatDispatcher.handleRemoteSync(new SyncMessage.PartyNotice(
                "srv-other", UUID.randomUUID(), Set.of(localId, remoteId),
                SyncMessage.PartyNoticeKind.JOINED, "Charlie"));
        assertEquals(1, deliveredCount.get());
    }

    @Test
    void remoteFriendChatAndPresenceDeliverUsingLocalPlayersCache() {
        UUID remoteAliceId = UUID.randomUUID();
        UUID localBobId = UUID.randomUUID();
        FPlayer localBob = fakePlayer(localBobId, "Bob", true);

        // Save friendship in DB, then load ONLY localBob into this server's cache (remoteAlice is on another server!)
        core.friends().loadPlayer(remoteAliceId, "Alice");
        core.friends().loadPlayer(localBobId, "Bob");
        core.friends().sendRequest(remoteAliceId, "Alice", localBobId, "Bob");
        core.friends().acceptRequest(localBobId, "Bob", remoteAliceId);
        core.friends().unloadPlayer(remoteAliceId);
        assertTrue(core.friends().getCachedFriendUuids(remoteAliceId).isEmpty());

        FPlayerService players = proxy(FPlayerService.class, (m, args) -> switch (m.getName()) {
            case "getFPlayer" -> localBobId.equals(args[0]) ? localBob : FPlayer.UNKNOWN;
            case "getPlatformFPlayers" -> List.of(localBob);
            default -> null;
        });
        PlatformPlayerAdapter localAdapter = proxy(PlatformPlayerAdapter.class, (m, args) ->
                "isOnline".equals(m.getName()) && localBobId.equals(args[0]));

        AtomicInteger dispatches = new AtomicInteger();
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> {
            if ("dispatch".equals(m.getName())) dispatches.incrementAndGet();
            return null;
        });

        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        messageSender.attach(dispatcher, null, null);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, null, null, null, localAdapter);

        // 1. Remote FriendChat from unloaded remoteAlice MUST reach localBob
        chatDispatcher.handleRemoteSync(new SyncMessage.FriendChat("srv-other", remoteAliceId, "Alice", "hello across servers"));
        assertEquals(1, dispatches.get());

        // 2. Remote FriendPresence from unloaded remoteAlice MUST reach localBob
        chatDispatcher.handleRemoteSync(new SyncMessage.FriendPresence("srv-other", remoteAliceId, "Alice", true));
        assertEquals(2, dispatches.get());
    }

    @Test
    void remotePartyDisbandAndChannelDeleteClearStaleLocalChatMode() {
        UUID bobId = UUID.randomUUID();
        FPlayer bob = fakePlayer(bobId, "Bob", true);
        core.friends().loadPlayer(bobId, "Bob");
        core.friends().setChatMode(bobId, "Bob", ChatMode.PARTY, "Trade");

        AtomicReference<String> pulseChatSetting = new AtomicReference<>("party");
        net.flectone.pulse.service.SocialService pulseSocial = proxy(net.flectone.pulse.service.SocialService.class, (m, args) -> {
            if ("getSetting".equals(m.getName()) && args.length >= 2 && args[1] == SettingText.CHAT_NAME) {
                return pulseChatSetting.get();
            }
            if ("saveSetting".equals(m.getName()) && args.length >= 3 && args[1] == SettingText.CHAT_NAME) {
                pulseChatSetting.set((String) args[2]);
            }
            return null;
        });
        FPlayerService players = proxy(FPlayerService.class, (m, args) -> switch (m.getName()) {
            case "getFPlayer" -> bobId.equals(args[0]) ? bob : FPlayer.UNKNOWN;
            case "getPlatformFPlayers" -> List.of(bob);
            default -> null;
        });
        PlatformPlayerAdapter localAdapter = proxy(PlatformPlayerAdapter.class, (m, args) ->
                "isOnline".equals(m.getName()) && bobId.equals(args[0]));

        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, pulseSocial, null, null, localAdapter);

        // Remote party disband clears stale party chat mode
        chatDispatcher.handleRemoteSync(new SyncMessage.PartyDisbanded("srv-other", UUID.randomUUID(), UUID.randomUUID()));
        assertNull(pulseChatSetting.get());
        assertEquals(ChatMode.DEFAULT, core.friends().getCachedSettings(bobId).orElseThrow().chatMode());

        // Remote channel deletion clears stale channel chat mode & active channel
        core.friends().setChatMode(bobId, "Bob", ChatMode.CHANNEL, "Trade");
        pulseChatSetting.set("channel");
        chatDispatcher.handleRemoteSync(new SyncMessage.ChannelInvalidated("srv-other", "trade", true));
        assertNull(pulseChatSetting.get());
        assertEquals(ChatMode.DEFAULT, core.friends().getCachedSettings(bobId).orElseThrow().chatMode());
        assertNull(core.friends().getCachedSettings(bobId).orElseThrow().activeChannelName());

        // Remote PartyUpdated with no removed members must NOT trigger voiceBridge.onPartyMemberLeft for unrelated players
        AtomicInteger voiceLeftCalls = new AtomicInteger();
        chatDispatcher.setVoiceBridge(new org.misqzy.flectonesocial.addon.bridge.VoiceBridge() {
            @Override public void onPartyMemberLeft(UUID playerUuid, UUID partyId) {
                voiceLeftCalls.incrementAndGet();
            }
        });
        UUID leaderId = UUID.randomUUID();
        var party = new org.misqzy.flectonesocial.common.domain.Party(
                UUID.randomUUID(), "Other", leaderId, false, System.currentTimeMillis(),
                Map.of(leaderId, new org.misqzy.flectonesocial.common.domain.PartyMember(
                        leaderId, "Leader", org.misqzy.flectonesocial.common.domain.PartyRole.LEADER, System.currentTimeMillis())));
        chatDispatcher.handleRemoteSync(new SyncMessage.PartyUpdated("srv-other", party), Set.of());
        assertEquals(0, voiceLeftCalls.get());

        // When Bob IS in removedMembers, voiceBridge.onPartyMemberLeft is called strictly for Bob
        chatDispatcher.handleRemoteSync(new SyncMessage.PartyUpdated("srv-other", party), Set.of(bobId));
        assertEquals(1, voiceLeftCalls.get());
    }

    @Test
    void crossServerPartyInviteResolvesLivePlayerFromDatabaseAndRespectsVanish() {
        UUID aliceId = UUID.randomUUID();
        UUID remoteBobId = UUID.randomUUID();
        UUID vanishedStaffId = UUID.randomUUID();
        FPlayer alice = fakePlayer(aliceId, "Alice", true);
        FPlayer staleOfflineBob = fakePlayer(remoteBobId, "Bob", false);
        FPlayer liveOnlineBob = fakePlayer(remoteBobId, "Bob", true);
        FPlayer vanishedStaff = fakePlayer(vanishedStaffId, "Admin", true);

        core.friends().loadPlayer(aliceId, "Alice");
        core.friends().loadPlayer(remoteBobId, "Bob");
        core.friends().loadPlayer(vanishedStaffId, "Admin");

        FPlayerService players = proxy(FPlayerService.class, (m, args) -> switch (m.getName()) {
            case "getFPlayer" -> {
                if ("Alice".equals(args[0]) || aliceId.equals(args[0])) yield alice;
                if ("Bob".equals(args[0]) || remoteBobId.equals(args[0])) yield staleOfflineBob;
                if ("Admin".equals(args[0]) || vanishedStaffId.equals(args[0])) yield vanishedStaff;
                yield FPlayer.UNKNOWN;
            }
            case "getFPlayerFromDatabase" -> {
                if (remoteBobId.equals(args[0])) yield liveOnlineBob;
                if (vanishedStaffId.equals(args[0])) yield vanishedStaff;
                yield FPlayer.UNKNOWN;
            }
            default -> null;
        });

        net.flectone.pulse.service.SocialService pulseSocial = proxy(net.flectone.pulse.service.SocialService.class, (m, args) -> {
            if ("canSeeVanished".equals(m.getName()) && args.length >= 2 && args[0] instanceof FPlayer target) {
                return !vanishedStaffId.equals(target.uuid());
            }
            return null;
        });

        ProxyRegistry proxyRegistry = proxy(ProxyRegistry.class, (m, args) -> "hasEnabledProxy".equals(m.getName()));
        PermissionChecker checker = proxy(PermissionChecker.class, (m, args) -> "check".equals(m.getName()));
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> null);
        MessagePipeline pipeline = proxy(MessagePipeline.class, (m, args) -> TagResolver.empty());

        AddonConfig<SocialAddonConfig> addonCfg = fakeAddonConfig(new SocialAddonConfig(true, true, null, null, null, null, null, null));
        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        AddonConfig<SocialPermissionConfig> permCfg = fakeAddonConfig(new SocialPermissionConfig(null, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        messageSender.attach(dispatcher, pipeline, null);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, pulseSocial, null, null);

        StringParser<FPlayer> cloudSingle = new StringParser<>(StringParser.StringMode.SINGLE);
        StringParser<FPlayer> cloudGreedy = new StringParser<>(StringParser.StringMode.GREEDY);
        SingleMessageParser singleParser = cloudSingle::parse;
        MessageParser greedyParser = cloudGreedy::parse;

        CommandManager<FPlayer> manager = new CommandManager<>(
                ExecutionCoordinator.simpleCoordinator(),
                CommandRegistrationHandler.nullCommandRegistrationHandler()) {
            @Override
            public boolean hasPermission(FPlayer sender, String permission) {
                return true;
            }
        };
        CommandRegistry registry = proxy(CommandRegistry.class, (m, args) -> {
            if ("registerCommand".equals(m.getName())) {
                @SuppressWarnings("unchecked")
                var fn = (java.util.function.Function<CommandManager<FPlayer>, Command.Builder<FPlayer>>) args[0];
                manager.command(fn.apply(manager).build());
            }
            return null;
        });

        SocialCommands commands = new SocialCommands(
                core, messageSender, chatDispatcher, players, pulseSocial, proxyRegistry, checker, pipeline,
                null, null, singleParser, greedyParser, addonCfg, cmdCfg, permCfg, () -> {});
        commands.registerAll(registry);

        // Vanished Admin must NOT receive a party invite
        manager.commandExecutor().executeCommand(alice, "party invite Admin").join();
        assertTrue(core.parties().getInvitesFor(vanishedStaffId).isEmpty());

        // Remote Bob (stale offline in local cache, online in DB) MUST receive the invite
        // AND Alice (implicitly creating the party via /party invite) must trigger onPartyJoined for voice auto-join
        AtomicReference<UUID> voiceAutoJoinedPlayer = new AtomicReference<>();
        chatDispatcher.setVoiceBridge(new org.misqzy.flectonesocial.addon.bridge.VoiceBridge() {
            @Override public boolean isAvailable() { return true; }
            @Override public void onPartyJoined(UUID playerUuid, org.misqzy.flectonesocial.common.domain.Party party) {
                voiceAutoJoinedPlayer.set(playerUuid);
            }
        });
        manager.commandExecutor().executeCommand(alice, "party invite Bob").join();
        assertEquals(1, core.parties().getInvitesFor(remoteBobId).size());
        assertEquals(aliceId, voiceAutoJoinedPlayer.get());
    }

    @Test
    void ignoredTargetRejectsFriendRequestsPartyInvitesAndChannelInvites() {
        UUID aliceId = UUID.randomUUID();
        UUID bobId = UUID.randomUUID();
        FPlayer alice = fakePlayer(aliceId, "Alice", true);
        FPlayer bob = fakePlayer(bobId, "Bob", true);
        core.friends().loadPlayer(aliceId, "Alice");
        core.friends().loadPlayer(bobId, "Bob");
        core.channels().createChannel(aliceId, "Alice", "Trade", "TRD", null, false);

        FPlayerService players = proxy(FPlayerService.class, (m, args) -> switch (m.getName()) {
            case "getFPlayer" -> {
                if ("Alice".equals(args[0]) || aliceId.equals(args[0])) yield alice;
                if ("Bob".equals(args[0]) || bobId.equals(args[0])) yield bob;
                yield FPlayer.UNKNOWN;
            }
            default -> null;
        });
        // Bob ignores Alice in FlectonePulse /ignore
        net.flectone.pulse.service.SocialService pulseSocial = proxy(net.flectone.pulse.service.SocialService.class, (m, args) -> {
            if ("isIgnored".equals(m.getName()) && args.length >= 2
                    && args[0] instanceof FPlayer target && args[1] instanceof FPlayer sender) {
                return bobId.equals(target.uuid()) && aliceId.equals(sender.uuid());
            }
            if ("canSeeVanished".equals(m.getName())) return true;
            return null;
        });

        ProxyRegistry proxyRegistry = proxy(ProxyRegistry.class, (m, args) -> false);
        PermissionChecker checker = proxy(PermissionChecker.class, (m, args) -> "check".equals(m.getName()));
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> null);
        MessagePipeline pipeline = proxy(MessagePipeline.class, (m, args) -> TagResolver.empty());

        AddonConfig<SocialAddonConfig> addonCfg = fakeAddonConfig(new SocialAddonConfig(true, true, null, null, null, null, null, null));
        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        AddonConfig<SocialPermissionConfig> permCfg = fakeAddonConfig(new SocialPermissionConfig(null, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        messageSender.attach(dispatcher, pipeline, null);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, pulseSocial, null, null);

        StringParser<FPlayer> cloudSingle = new StringParser<>(StringParser.StringMode.SINGLE);
        StringParser<FPlayer> cloudGreedy = new StringParser<>(StringParser.StringMode.GREEDY);
        CommandManager<FPlayer> manager = new CommandManager<>(
                ExecutionCoordinator.simpleCoordinator(),
                CommandRegistrationHandler.nullCommandRegistrationHandler()) {
            @Override public boolean hasPermission(FPlayer sender, String permission) { return true; }
        };
        CommandRegistry registry = proxy(CommandRegistry.class, (m, args) -> {
            if ("registerCommand".equals(m.getName())) {
                @SuppressWarnings("unchecked")
                var fn = (java.util.function.Function<CommandManager<FPlayer>, Command.Builder<FPlayer>>) args[0];
                manager.command(fn.apply(manager).build());
            }
            return null;
        });

        SocialCommands commands = new SocialCommands(
                core, messageSender, chatDispatcher, players, pulseSocial, proxyRegistry, checker, pipeline,
                null, null, cloudSingle::parse, cloudGreedy::parse, addonCfg, cmdCfg, permCfg, () -> {});
        commands.registerAll(registry);

        manager.commandExecutor().executeCommand(alice, "friend add Bob").join();
        assertTrue(core.friends().getIncomingRequests(bobId).isEmpty());

        manager.commandExecutor().executeCommand(alice, "party invite Bob").join();
        assertTrue(core.parties().getInvitesFor(bobId).isEmpty());
        assertTrue(core.parties().getPartyOf(aliceId).isEmpty());

        manager.commandExecutor().executeCommand(alice, "channel invite Trade Bob").join();
        assertTrue(core.channels().getInvitesFor(bobId).isEmpty());
    }

    @Test
    void socialChatEnforcesNativeCooldownAndNullReceiver() {
        UUID aliceId = UUID.randomUUID();
        FPlayer alice = fakePlayer(aliceId, "Alice", true);
        core.friends().loadPlayer(aliceId, "Alice");
        core.parties().createParty(aliceId, "Alice", "Solo");

        FPlayerService players = proxy(FPlayerService.class, (m, args) ->
                "getFPlayer".equals(m.getName()) && aliceId.equals(args[0]) ? alice : FPlayer.UNKNOWN);

        var partyChatType = new net.flectone.pulse.config.Message.Chat.Type(
                true, true, net.flectone.pulse.model.value.Range.get(net.flectone.pulse.model.value.Range.Type.PROXY),
                10, "@p",
                new net.flectone.pulse.config.Message.Chat.Type.NullReceiver(true, net.flectone.pulse.model.value.Destination.EMPTY_CHAT),
                net.flectone.pulse.model.value.Destination.EMPTY_CHAT,
                new net.flectone.pulse.model.value.Cooldown(true, 10L),
                net.flectone.pulse.model.value.Sound.DEFAULT
        );
        var chatCfg = new net.flectone.pulse.config.Message.Chat(true, null, null, Map.of("party", partyChatType));
        var chatLoc = new net.flectone.pulse.config.Localization.Message.Chat("", "Nobody heard you", Map.of("party", "<message>"));
        net.flectone.pulse.module.message.chat.ChatModule chatModule = proxy(net.flectone.pulse.module.message.chat.ChatModule.class, (m, args) -> switch (m.getName()) {
            case "config" -> chatCfg;
            case "localization" -> chatLoc;
            default -> null;
        });

        List<String> dispatchedMessages = new java.util.ArrayList<>();
        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> {
            if ("dispatch".equals(m.getName()) && args.length >= 1 && args[0] instanceof EventMetadata meta) {
                dispatchedMessages.add(meta.resolveMessageContext(alice).message());
            }
            return null;
        });

        AtomicBoolean onCooldown = new AtomicBoolean(true);
        net.flectone.pulse.platform.sender.CooldownSender cooldownSender = proxy(
                net.flectone.pulse.platform.sender.CooldownSender.class,
                (m, args) -> "sendIfCooldown".equals(m.getName()) ? onCooldown.get() : null);

        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = (AddonLocalization<SocialLocalization>) proxy(AddonLocalization.class, (m, args) -> null);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        messageSender.attach(dispatcher, null, chatModule);
        SocialChatDispatcher chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(players, null, null, null, null, cooldownSender);

        // 1. Blocked by cooldown -> returns false, dispatches nothing
        assertFalse(chatDispatcher.sendPartyChat(alice, "spam"));
        assertTrue(dispatchedMessages.isEmpty());

        // 2. Cooldown passed, solo party -> delivers chat + dispatches native null_receiver notice
        onCooldown.set(false);
        assertTrue(chatDispatcher.sendPartyChat(alice, "hello echo"));
        assertEquals(2, dispatchedMessages.size());
        assertEquals("Nobody heard you", dispatchedMessages.get(1));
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
