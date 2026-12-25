package org.misqzy.flectonesocial.addon;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.constant.SettingText;
import net.flectone.pulse.dispatcher.MessageDispatcher;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.Tag;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.library.cloud.cloud.Command;
import net.flectone.pulse.library.cloud.cloud.CommandManager;
import net.flectone.pulse.library.cloud.cloud.execution.ExecutionCoordinator;
import net.flectone.pulse.library.cloud.cloud.internal.CommandRegistrationHandler;
import net.flectone.pulse.library.cloud.cloud.parser.standard.StringParser;
import net.flectone.pulse.library.cloud.cloud.suggestion.Suggestion;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.EventMetadata;
import net.flectone.pulse.parser.string.MessageParser;
import net.flectone.pulse.parser.string.SingleMessageParser;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.registry.CommandRegistry;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.bridge.VoiceBridge;
import org.misqzy.flectonesocial.addon.command.SocialCommands;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.config.YamlConfigView;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.platform.Scheduler;
import org.misqzy.flectonesocial.common.service.LimitResolver;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end command execution suite exercising every single /friend, /party, /channel,
 * and /flectonesocial subcommand, error path, localization template, and tab-completion
 * against a live H2-backed {@link SocialCore} and Cloud {@link CommandManager}.
 */
class AllCommandsEndToEndTest {

    @TempDir
    Path tempDir;

    private SocialCore core;
    private CommandManager<FPlayer> manager;
    private SocialChatDispatcher chatDispatcher;
    private SocialLocalization enLoc;

    private UUID aliceId, bobId, charlieId, staffId;
    private FPlayer alice, bob, charlie, staff;
    private final Map<UUID, FPlayer> playersById = new ConcurrentHashMap<>();
    private final Map<String, FPlayer> playersByName = new ConcurrentHashMap<>();
    private final Map<UUID, String> pulseChatSettings = new ConcurrentHashMap<>();
    private final Map<UUID, List<String>> inbox = new ConcurrentHashMap<>();
    private final Set<UUID> vanishedPlayers = ConcurrentHashMap.newKeySet();
    private final Set<String> ignoredPairs = ConcurrentHashMap.newKeySet();
    private final Set<UUID> adminPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> voiceGroupByPlayer = new ConcurrentHashMap<>();
    private final AtomicInteger reloadCount = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        enLoc = loadLocalization("localizations/en_us.yml");
        SocialLocalization ruLoc = loadLocalization("localizations/ru_ru.yml");
        assertAllLocalizationFieldsNonNull(enLoc, "en_us.yml");
        assertAllLocalizationFieldsNonNull(ruLoc, "ru_ru.yml");

        Platform platform = new Platform() {
            @Override public File dataFolder() { return tempDir.toFile(); }
            @Override public Logger logger() { return Logger.getLogger("AllCommandsE2E"); }
            @Override public String serverId() { return "srv-test"; }
            @Override public Scheduler scheduler() {
                return new Scheduler() {
                    private ScheduledTask noop() {
                        return new ScheduledTask() {
                            @Override public void cancel() {}
                            @Override public boolean isCancelled() { return false; }
                        };
                    }
                    @Override public ScheduledTask runAsync(Runnable task) { task.run(); return noop(); }
                    @Override public ScheduledTask runSync(Runnable task) { task.run(); return noop(); }
                    @Override public ScheduledTask runAsyncTimer(Runnable task, long d, long p) { return noop(); }
                };
            }
        };

        core = SocialCore.bootstrap(platform, NetworkMessenger.DISABLED,
                StorageConfig.defaultH2(), SocialFeatureConfig.defaults());

        aliceId = UUID.randomUUID();
        bobId = UUID.randomUUID();
        charlieId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        alice = registerPlayer(aliceId, "Alice");
        bob = registerPlayer(bobId, "Bob");
        charlie = registerPlayer(charlieId, "Charlie");
        staff = registerPlayer(staffId, "Staff");
        adminPlayers.add(staffId);

        core.friends().loadPlayer(aliceId, "Alice");
        core.friends().loadPlayer(bobId, "Bob");
        core.friends().loadPlayer(charlieId, "Charlie");
        core.friends().loadPlayer(staffId, "Staff");

        FPlayerService fPlayerService = proxy(FPlayerService.class, (m, args) -> switch (m.getName()) {
            case "getFPlayer" -> {
                if (args[0] instanceof UUID u) yield playersById.getOrDefault(u, FPlayer.UNKNOWN);
                if (args[0] instanceof String s) yield playersByName.getOrDefault(s.toLowerCase(), FPlayer.UNKNOWN);
                yield FPlayer.UNKNOWN;
            }
            case "getOnlineFPlayers", "getPlatformFPlayers" -> new ArrayList<>(playersById.values());
            default -> null;
        });

        SocialService pulseSocial = proxy(SocialService.class, (m, args) -> switch (m.getName()) {
            case "getSetting" -> {
                FPlayer fp = (FPlayer) args[0];
                if (args[1] == SettingText.CHAT_NAME) yield pulseChatSettings.get(fp.uuid());
                yield null;
            }
            case "saveSetting" -> {
                FPlayer fp = (FPlayer) args[0];
                if (args[1] == SettingText.CHAT_NAME) {
                    if (args[2] == null) pulseChatSettings.remove(fp.uuid());
                    else pulseChatSettings.put(fp.uuid(), (String) args[2]);
                }
                yield null;
            }
            case "isVanished" -> args[0] instanceof FPlayer fp && vanishedPlayers.contains(fp.uuid());
            case "canSeeVanished" -> {
                FPlayer target = (FPlayer) args[0];
                FPlayer viewer = (FPlayer) args[1];
                yield !vanishedPlayers.contains(target.uuid())
                        || viewer.uuid().equals(target.uuid())
                        || adminPlayers.contains(viewer.uuid());
            }
            case "isIgnored" -> {
                FPlayer target = (FPlayer) args[0];
                FPlayer sender = (FPlayer) args[1];
                yield ignoredPairs.contains(target.uuid() + ":" + sender.uuid());
            }
            default -> null;
        });

        ProxyRegistry proxyRegistry = proxy(ProxyRegistry.class, (m, args) -> false);
        PermissionChecker permissionChecker = proxy(PermissionChecker.class, (m, args) -> {
            if ("check".equals(m.getName()) && args.length >= 2 && args[0] instanceof FPlayer fp) {
                String perm = String.valueOf(args[1]);
                if (perm.contains("admin")) return adminPlayers.contains(fp.uuid());
                return true;
            }
            return false;
        });

        MessageDispatcher dispatcher = proxy(MessageDispatcher.class, (m, args) -> {
            if ("dispatch".equals(m.getName()) && args[0] instanceof EventMetadata meta) {
                if (args.length >= 2 && args[1] instanceof Collection<?> targets) {
                    for (Object o : targets) {
                        if (o instanceof FPlayer target) {
                            String msg = meta.resolveMessageContext(target).message();
                            inbox.computeIfAbsent(target.uuid(), ignored -> new ArrayList<>()).add(msg);
                        }
                    }
                } else {
                    for (FPlayer fp : playersById.values()) {
                        if (meta.filter() == null || meta.filter().test(fp)) {
                            String msg = meta.resolveMessageContext(fp).message();
                            inbox.computeIfAbsent(fp.uuid(), ignored -> new ArrayList<>()).add(msg);
                        }
                    }
                }
            }
            return null;
        });

        MessagePipeline pipeline = proxy(MessagePipeline.class, (m, args) -> TagResolver.empty());

        AddonConfig<SocialAddonConfig> addonCfg = fakeAddonConfig(new SocialAddonConfig(true, true, null, null, null, null, null, null));
        AddonConfig<SocialMessageConfig> msgCfg = fakeAddonConfig(new SocialMessageConfig(true, null, null, null));
        AddonConfig<SocialCommandConfig> cmdCfg = fakeAddonConfig(new SocialCommandConfig(true, null, null, null, null));
        AddonConfig<SocialPermissionConfig> permCfg = fakeAddonConfig(new SocialPermissionConfig(null, null, null, null, null));
        @SuppressWarnings("unchecked")
        AddonLocalization<SocialLocalization> loc = proxy(AddonLocalization.class, (m, args) -> enLoc);

        PulseMessageSender messageSender = new PulseMessageSender(msgCfg, cmdCfg, loc);
        messageSender.attach(dispatcher, pipeline, null);
        chatDispatcher = new SocialChatDispatcher(core, messageSender);
        chatDispatcher.attach(fPlayerService, pulseSocial, null, null);
        chatDispatcher.setVoiceBridge(new VoiceBridge() {
            @Override public boolean isAvailable() { return true; }
            @Override public VoiceStatus togglePartyVoice(UUID playerUuid, Party party) {
                if (party.id().equals(voiceGroupByPlayer.get(playerUuid))) {
                    voiceGroupByPlayer.remove(playerUuid);
                    return VoiceStatus.DISCONNECTED;
                }
                voiceGroupByPlayer.put(playerUuid, party.id());
                return VoiceStatus.CONNECTED;
            }
            @Override public VoiceStatus toggleChannelVoice(UUID playerUuid, CustomChannel ch) {
                if (ch.id().equals(voiceGroupByPlayer.get(playerUuid))) {
                    voiceGroupByPlayer.remove(playerUuid);
                    return VoiceStatus.DISCONNECTED;
                }
                voiceGroupByPlayer.put(playerUuid, ch.id());
                return VoiceStatus.CONNECTED;
            }
            @Override public boolean isPlayerInVoiceGroup(UUID playerUuid, UUID groupId) {
                return groupId.equals(voiceGroupByPlayer.get(playerUuid));
            }
            @Override public boolean isPlayerInAnyVoiceGroup(UUID playerUuid) {
                return voiceGroupByPlayer.containsKey(playerUuid);
            }
        });

        StringParser<FPlayer> cloudSingle = new StringParser<>(StringParser.StringMode.SINGLE);
        StringParser<FPlayer> cloudGreedy = new StringParser<>(StringParser.StringMode.GREEDY);
        SingleMessageParser singleParser = cloudSingle::parse;
        MessageParser greedyParser = cloudGreedy::parse;

        manager = new CommandManager<>(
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
                core, messageSender, chatDispatcher, fPlayerService, pulseSocial, proxyRegistry,
                permissionChecker, pipeline, null, null, singleParser, greedyParser,
                addonCfg, cmdCfg, permCfg, reloadCount::incrementAndGet);
        commands.registerAll(registry);
    }

    @AfterEach
    void tearDown() {
        if (core != null) core.shutdown();
    }

    @Test
    void allFriendCommandsWorkEndToEnd() {
        // /friend list (empty) & /friend requests (empty)
        exec(alice, "friend list");
        assertLastContains(aliceId, "don't have any friends");
        exec(alice, "friend requests");
        assertLastContains(aliceId, "No pending friend requests");

        // /friend add self -> self_error
        exec(alice, "friend add Alice");
        assertLastContains(aliceId, "cannot target yourself");

        // /friend add Bob -> sent, then /friend requests shows outgoing with [Cancel]
        exec(alice, "friend add Bob");
        assertLastContains(aliceId, "Friend request sent to");
        assertLastContains(bobId, "wants to be your friend");

        exec(alice, "friend requests");
        assertLastContains(aliceId, "(outgoing)");
        assertLastContains(aliceId, "/friend cancel Bob");

        // /friend cancel Bob -> cancelled
        exec(alice, "friend cancel Bob");
        assertLastContains(aliceId, "Cancelled outgoing friend request");
        assertTrue(core.friends().getOutgoingRequests(aliceId).isEmpty());

        // /friend add -> /friend deny
        exec(alice, "friend add Bob");
        exec(bob, "friend deny Alice");
        assertLastContains(bobId, "Denied friend request");
        assertTrue(core.friends().getIncomingRequests(bobId).isEmpty());

        // /friend toggle requests + reverse auto-accept
        exec(bob, "friend toggle requests");
        assertLastContains(bobId, "friend requests");
        exec(alice, "friend add Bob");
        assertLastContains(aliceId, "disabled incoming friend requests");
        // Bob invites Alice while Bob has requests disabled -> Alice runs /friend add Bob -> AUTO_ACCEPTED!
        exec(bob, "friend add Alice");
        exec(alice, "friend add Bob");
        assertTrue(core.friends().areFriends(aliceId, bobId));
        assertLastContains(aliceId, "now friends");

        // /friend list respects vanish
        vanishedPlayers.add(bobId);
        exec(alice, "friend list");
        assertLastContains(aliceId, "Friends: 0/1");
        vanishedPlayers.remove(bobId);
        exec(alice, "friend 1");
        assertLastContains(aliceId, "Friends: 1/1");

        // /friend toggle notify | party | voice | unknown
        exec(alice, "friend toggle notify");
        assertLastContains(aliceId, "join/quit notifications");
        exec(alice, "friend toggle party");
        assertLastContains(aliceId, "party invites");
        exec(alice, "friend toggle voice");
        assertLastContains(aliceId, "auto-join party voice");
        exec(alice, "friend toggle bogus");
        assertLastContains(aliceId, "Usage");

        // /friend chat <msg> and /friend chat toggle on/off
        exec(alice, "friend chat hello friends!");
        assertLastContains(bobId, "[Friends]");
        exec(alice, "friend chat");
        assertEquals(PulseChatRegistrar.CHAT_FRIENDS, pulseChatSettings.get(aliceId));
        exec(alice, "friend chat");
        assertNull(pulseChatSettings.get(aliceId));

        // /friend remove Bob & remove again
        exec(alice, "friend remove Bob");
        assertLastContains(aliceId, "Removed");
        assertFalse(core.friends().areFriends(aliceId, bobId));
        exec(alice, "friend remove Bob");
        assertLastContains(aliceId, "not in your friends list");

        // /ignore blocks /friend add
        ignoredPairs.add(charlieId + ":" + aliceId);
        exec(alice, "friend add Charlie");
        assertLastContains(aliceId, "is ignoring you");
    }

    @Test
    void allPartyCommandsWorkEndToEnd() {
        // /party chat toggle without party must fail cleanly
        exec(alice, "party chat");
        assertLastContains(aliceId, "not in a party");
        assertNull(pulseChatSettings.get(aliceId));

        // /party create with Cyrillic & spaces
        exec(alice, "party create Отряд Героев");
        assertLastContains(aliceId, "Created party");
        assertEquals("Отряд Героев", core.parties().getPartyOf(aliceId).orElseThrow().name());

        // /party rename
        exec(alice, "party rename Raid Team");
        assertLastContains(aliceId, "Party renamed to");
        assertEquals("Raid Team", core.parties().getPartyOf(aliceId).orElseThrow().name());

        // /party invite + /party accept <typo> must NOT accept Alice's invite!
        exec(alice, "party invite Bob");
        assertLastContains(aliceId, "Invited");
        exec(bob, "party accept TypoPlayer");
        assertLastContains(bobId, "No active party invite found");
        assertTrue(core.parties().getPartyOf(bobId).isEmpty());

        // /party accept Alice -> succeeds
        exec(bob, "party accept Alice");
        assertTrue(core.parties().areInSameParty(aliceId, bobId));
        assertLastContains(aliceId, "joined the party");

        // /party open + /party join
        exec(alice, "party open");
        assertLastContains(aliceId, "open");
        exec(charlie, "party join Alice");
        assertTrue(core.parties().areInSameParty(aliceId, charlieId));
        exec(alice, "party open");
        assertLastContains(aliceId, "invite-only");

        // /party promote / demote / transfer
        exec(alice, "party promote Bob");
        assertEquals(PartyRole.MODERATOR, core.parties().getPartyOf(aliceId).orElseThrow().member(bobId).orElseThrow().role());
        exec(alice, "party demote Bob");
        assertEquals(PartyRole.MEMBER, core.parties().getPartyOf(aliceId).orElseThrow().member(bobId).orElseThrow().role());
        exec(alice, "party transfer Alice");
        assertLastContains(aliceId, "cannot target yourself");
        exec(alice, "party transfer Bob");
        assertEquals(bobId, core.parties().getPartyOf(aliceId).orElseThrow().leaderUuid());

        // /party list respects vanish (vanished Staff/Charlie hidden from Alice)
        vanishedPlayers.add(charlieId);
        exec(alice, "party list");
        assertLastContains(aliceId, "Offline");
        vanishedPlayers.remove(charlieId);

        // /party voice on & off
        exec(bob, "party voice");
        assertLastContains(bobId, "Connected to voice group");
        assertTrue(voiceGroupByPlayer.containsKey(bobId));
        exec(bob, "party voice");
        assertLastContains(bobId, "Disconnected from party voice");
        assertFalse(voiceGroupByPlayer.containsKey(bobId));

        // /party chat <msg> & toggle on/off
        exec(bob, "party chat rush B");
        assertLastContains(aliceId, "[Party]");
        exec(bob, "party chat");
        assertEquals(PulseChatRegistrar.CHAT_PARTY, pulseChatSettings.get(bobId));
        exec(bob, "party chat");
        assertNull(pulseChatSettings.get(bobId));

        // /party kick + /party leave + /party disband
        exec(bob, "party kick Charlie");
        assertFalse(core.parties().areInSameParty(bobId, charlieId));
        assertLastContains(charlieId, "was kicked");

        exec(alice, "party leave");
        assertTrue(core.parties().getPartyOf(aliceId).isEmpty());

        exec(bob, "party disband");
        assertTrue(core.parties().getPartyOf(bobId).isEmpty());
        assertLastContains(bobId, "Party disbanded");
    }

    @Test
    void allChannelCommandsAndTabCompleteGuardsWorkEndToEnd() {
        // /channel create + /channel list + /channel info
        exec(alice, "channel create SecretVault SV secret123");
        assertLastContains(aliceId, "Created channel");
        exec(alice, "channel list");
        assertLastContains(aliceId, "SecretVault");
        exec(alice, "channel info SecretVault");
        assertLastContains(aliceId, "SecretVault");

        // While public + password-protected: wrong password is rejected
        exec(bob, "channel join SecretVault wrongpass");
        assertLastContains(bobId, "Incorrect password");

        // /channel visibility -> private
        exec(alice, "channel visibility SecretVault");
        assertLastContains(aliceId, "is now private");
        assertFalse(core.channels().getChannel("SecretVault").orElseThrow().isPublic());

        // Outsider Charlie cannot see private channel info or members via TAB-complete!
        exec(charlie, "channel info SecretVault");
        assertLastContains(charlieId, "is private");
        List<String> kickSuggestions = suggest(charlie, "channel kick SecretVault ");
        assertTrue(kickSuggestions.isEmpty(), "Outsider must NOT see private channel members in tab-complete");

        // /channel join without invite rejected even with right password; with invite succeeds
        exec(bob, "channel join SecretVault secret123");
        assertLastContains(bobId, "is private");
        exec(alice, "channel invite SecretVault Bob");
        assertLastContains(bobId, "invited you to channel");
        exec(bob, "channel join SecretVault");
        assertLastContains(bobId, "Joined channel");
        assertTrue(core.channels().getChannel("SecretVault").orElseThrow().isMember(bobId));

        // Owner CAN see Bob in /channel kick|promote tab-complete
        assertTrue(suggest(alice, "channel kick SecretVault ").contains("SecretVault Bob"));
        assertTrue(suggest(alice, "channel promote SecretVault ").contains("SecretVault Bob"));

        // /channel password update + clear (omitting password removes it) + /channel rename
        exec(alice, "channel password SecretVault newpass");
        assertTrue(core.channels().getChannel("SecretVault").orElseThrow().hasPassword());
        exec(alice, "channel password SecretVault");
        assertFalse(core.channels().getChannel("SecretVault").orElseThrow().hasPassword());
        exec(alice, "channel rename SecretVault GuildHall GH");
        assertLastContains(aliceId, "renamed");
        assertTrue(core.channels().getChannel("GuildHall").isPresent());

        // /channel promote / demote / mute / unmute
        exec(alice, "channel promote GuildHall Bob");
        assertEquals(ChannelRole.MODERATOR, core.channels().getChannel("GuildHall").orElseThrow().member(bobId).orElseThrow().role());
        exec(alice, "channel demote GuildHall Bob");
        assertEquals(ChannelRole.MEMBER, core.channels().getChannel("GuildHall").orElseThrow().member(bobId).orElseThrow().role());

        exec(alice, "channel mute GuildHall Bob");
        assertTrue(core.channels().getChannel("GuildHall").orElseThrow().member(bobId).orElseThrow().muted());
        exec(bob, "channel chat GuildHall can i speak");
        assertLastContains(bobId, "muted");
        exec(bob, "channel voice GuildHall");
        assertLastContains(bobId, "muted");
        exec(alice, "channel mute GuildHall Bob");
        assertFalse(core.channels().getChannel("GuildHall").orElseThrow().member(bobId).orElseThrow().muted());

        // /channel chat <ch> <msg>, /channel chat <ch> toggle off (was auto-set on join + migrated on rename) and back on
        exec(bob, "channel chat GuildHall hello guild");
        assertLastContains(aliceId, "[GH]");
        assertEquals(ChatMode.CHANNEL, core.friends().getSettings(bobId, "Bob").chatMode());
        assertEquals("GuildHall", core.friends().getSettings(bobId, "Bob").activeChannelName());
        exec(bob, "channel chat GuildHall");
        assertEquals(ChatMode.DEFAULT, core.friends().getSettings(bobId, "Bob").chatMode());
        exec(bob, "channel chat GuildHall");
        assertEquals(ChatMode.CHANNEL, core.friends().getSettings(bobId, "Bob").chatMode());
        exec(bob, "channel voice GuildHall");
        assertLastContains(bobId, "Connected to voice channel GuildHall");
        exec(bob, "channel voice GuildHall");
        assertLastContains(bobId, "Disconnected from voice channel GuildHall");

        // /channel transfer enforces MAX_CHANNELS_OWNED with visible error message (not silence!)
        core.setLimitResolver(new LimitResolver() {
            @Override public int maxFriends(UUID u, int d) { return d; }
            @Override public int maxPartySize(UUID u, int d) { return d; }
            @Override public int maxChannelsOwned(UUID u, int d) { return u.equals(bobId) ? 1 : d; }
        });
        exec(bob, "channel create BobOwn BO");
        inbox.get(aliceId).clear();
        exec(alice, "channel transfer GuildHall Bob");
        assertLastContains(aliceId, "limit reached");
        assertEquals(aliceId, core.channels().getChannel("GuildHall").orElseThrow().ownerUuid());

        // /channel kick + /channel leave (owner vs member) + /channel delete
        exec(alice, "channel kick GuildHall Bob");
        assertFalse(core.channels().getChannel("GuildHall").orElseThrow().isMember(bobId));
        exec(alice, "channel leave GuildHall");
        assertLastContains(aliceId, "Owner cannot leave");
        exec(alice, "channel delete GuildHall");
        assertLastContains(aliceId, "Deleted channel");
        assertTrue(core.channels().getChannel("GuildHall").isEmpty());
    }

    @Test
    void allAdminCommandsWorkEndToEnd() {
        exec(staff, "flectonesocial status");
        assertLastContains(staffId, "Storage:");
        assertLastContains(staffId, "H2");
        assertLastContains(staffId, "Proxy:");

        exec(staff, "flectonesocial reload");
        assertEquals(1, reloadCount.get());
        assertLastContains(staffId, "reloaded");

        exec(staff, "flectonesocial unknown");
        assertLastContains(staffId, "Usage");
    }

    private void exec(FPlayer actor, String command) {
        manager.commandExecutor().executeCommand(actor, command).join();
    }

    private List<String> suggest(FPlayer actor, String input) {
        return manager.suggestionFactory().suggest(actor, input).join()
                .list().stream().map(Suggestion::suggestion).toList();
    }

    private void assertLastContains(UUID playerUuid, String expectedSubstring) {
        List<String> msgs = inbox.getOrDefault(playerUuid, List.of());
        assertFalse(msgs.isEmpty(), "Expected message containing '" + expectedSubstring + "' but inbox was empty");
        String last = msgs.getLast();
        String plain = last.replaceAll("<[^>]+>", "");
        assertTrue(last.contains(expectedSubstring) || plain.contains(expectedSubstring),
                "Expected last message to contain '" + expectedSubstring + "' but got raw: " + last + " | plain: " + plain);
    }

    private FPlayer registerPlayer(UUID id, String name) {
        FPlayer fp = FPlayer.builder().id(Math.abs(id.hashCode()) + 1).uuid(id).name(name).online(true).build();
        playersById.put(id, fp);
        playersByName.put(name.toLowerCase(), fp);
        return fp;
    }

    private SocialLocalization loadLocalization(String resourcePath) throws Exception {
        Path file = tempDir.resolve(resourcePath.replace('/', '_'));
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resourcePath)) {
            assertNotNull(in, "Missing resource: " + resourcePath);
            Files.copy(in, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        YamlConfigView y = YamlConfigView.load(file);
        return new SocialLocalization(
                y.getString("prefix", ""),
                y.getString("no_permission", null),
                y.getString("player_not_found", null),
                y.getString("target_ignoring", null),
                y.getString("feature_disabled", null),
                y.getString("storage_error", null),
                y.getString("reloaded", null),
                y.getString("chat_mode_set", null),
                y.getString("setting_updated", null),
                y.getString("usage", null),
                y.getString("null_page", null),
                y.getString("status_format", null),
                y.getString("voice_unavailable", null),
                y.getString("voice_not_connected", null),
                new SocialLocalization.Labels(
                        y.getString("labels.enabled", null),
                        y.getString("labels.disabled", null),
                        y.getString("labels.status_ok", null),
                        y.getString("labels.status_error", null),
                        y.getString("labels.proxy_enabled", null),
                        y.getString("labels.proxy_local", null),
                        y.getString("labels.chat_default", null),
                        y.getString("labels.chat_friends", null),
                        y.getString("labels.chat_party", null),
                        y.getString("labels.chat_channel", null),
                        y.getString("labels.setting_requests", null),
                        y.getString("labels.setting_notify", null),
                        y.getString("labels.setting_party", null),
                        y.getString("labels.setting_voice", null),
                        y.getString("labels.visibility_public", null),
                        y.getString("labels.visibility_private", null),
                        y.getString("labels.visibility_password", null),
                        y.getString("labels.party_open_tag", null),
                        y.getString("labels.muted_tag", null),
                        y.getString("labels.voice_tag", null),
                        y.getString("labels.online_symbol", null),
                        y.getString("labels.offline_symbol", null)
                ),
                new SocialLocalization.Roles(
                        new SocialLocalization.PartyRoles(
                                y.getString("roles.party.leader", null),
                                y.getString("roles.party.moderator", null),
                                y.getString("roles.party.member", null)
                        ),
                        new SocialLocalization.ChannelRoles(
                                y.getString("roles.channel.owner", null),
                                y.getString("roles.channel.moderator", null),
                                y.getString("roles.channel.member", null)
                        )
                ),
                new SocialLocalization.FriendMessages(
                        y.getString("friend.request_sent", null),
                        y.getString("friend.request_received", null),
                        y.getString("friend.request_accepted", null),
                        y.getString("friend.request_denied", null),
                        y.getString("friend.request_cancelled", null),
                        y.getString("friend.removed", null),
                        y.getString("friend.already_friends", null),
                        y.getString("friend.already_requested", null),
                        y.getString("friend.not_friends", null),
                        y.getString("friend.request_not_found", null),
                        y.getString("friend.requests_disabled", null),
                        y.getString("friend.max_reached", null),
                        y.getString("friend.self_error", null),
                        y.getString("friend.list_header", null),
                        y.getString("friend.list_line_online", null),
                        y.getString("friend.list_line_offline", null),
                        y.getString("friend.list_footer", null),
                        y.getString("friend.list_empty", null),
                        y.getString("friend.requests_empty", null),
                        y.getString("friend.requests_header", null),
                        y.getString("friend.requests_line_incoming", null),
                        y.getString("friend.requests_line_outgoing", null),
                        y.getString("friend.requests_footer", null),
                        y.getString("friend.join_notify", null),
                        y.getString("friend.quit_notify", null)
                ),
                new SocialLocalization.PartyMessages(
                        y.getString("party.default_name", null),
                        y.getString("party.created", null),
                        y.getString("party.invited", null),
                        y.getString("party.invite_received", null),
                        y.getString("party.joined", null),
                        y.getString("party.left", null),
                        y.getString("party.kicked", null),
                        y.getString("party.disbanded", null),
                        y.getString("party.leader_transferred", null),
                        y.getString("party.not_in_party", null),
                        y.getString("party.already_in_party", null),
                        y.getString("party.target_in_party", null),
                        y.getString("party.party_full", null),
                        y.getString("party.invite_not_found", null),
                        y.getString("party.invites_disabled", null),
                        y.getString("party.list_header", null),
                        y.getString("party.list_line", null),
                        y.getString("party.list_line_leader_promote", null),
                        y.getString("party.list_line_leader_demote", null),
                        y.getString("party.list_footer", null),
                        y.getString("party.opened", null),
                        y.getString("party.closed", null),
                        y.getString("party.not_open", null),
                        y.getString("party.promoted", null),
                        y.getString("party.demoted", null),
                        y.getString("party.invalid_role_change", null),
                        y.getString("party.renamed", null),
                        y.getString("party.voice_joined", null),
                        y.getString("party.voice_left", null)
                ),
                new SocialLocalization.ChannelMessages(
                        y.getString("channel.created", null),
                        y.getString("channel.joined", null),
                        y.getString("channel.left", null),
                        y.getString("channel.deleted", null),
                        y.getString("channel.password_updated", null),
                        y.getString("channel.already_exists", null),
                        y.getString("channel.not_found", null),
                        y.getString("channel.invalid_name", null),
                        y.getString("channel.wrong_password", null),
                        y.getString("channel.private_channel", null),
                        y.getString("channel.not_member", null),
                        y.getString("channel.already_member", null),
                        y.getString("channel.owner_cannot_leave", null),
                        y.getString("channel.limit_reached", null),
                        y.getString("channel.list_header", null),
                        y.getString("channel.list_line_join", null),
                        y.getString("channel.list_line_password", null),
                        y.getString("channel.list_line_joined", null),
                        y.getString("channel.list_footer", null),
                        y.getString("channel.list_empty", null),
                        y.getString("channel.invited", null),
                        y.getString("channel.invite_received", null),
                        y.getString("channel.kicked", null),
                        y.getString("channel.muted", null),
                        y.getString("channel.unmuted", null),
                        y.getString("channel.you_are_muted", null),
                        y.getString("channel.visibility_public", null),
                        y.getString("channel.visibility_private", null),
                        y.getString("channel.promoted", null),
                        y.getString("channel.demoted", null),
                        y.getString("channel.owner_transferred", null),
                        y.getString("channel.info_format", null),
                        y.getString("channel.renamed", null),
                        y.getString("channel.voice_joined", null),
                        y.getString("channel.voice_left", null)
                )
        );
    }

    private static void assertAllLocalizationFieldsNonNull(Object recordObj, String source) throws Exception {
        for (var c : recordObj.getClass().getRecordComponents()) {
            Object val = c.getAccessor().invoke(recordObj);
            assertNotNull(val, "Missing localization field " + c.getName() + " in " + source);
            if (val.getClass().isRecord()) {
                assertAllLocalizationFieldsNonNull(val, source + "." + c.getName());
            }
        }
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
