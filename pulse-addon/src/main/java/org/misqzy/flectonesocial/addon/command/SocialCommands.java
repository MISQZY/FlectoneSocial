package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.constant.SettingText;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.library.cloud.cloud.Command;
import net.flectone.pulse.library.cloud.cloud.CommandManager;
import net.flectone.pulse.library.cloud.cloud.parser.ParserDescriptor;
import net.flectone.pulse.library.cloud.cloud.suggestion.BlockingSuggestionProvider;
import net.flectone.pulse.library.cloud.cloud.suggestion.Suggestion;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.parser.string.MessageParser;
import net.flectone.pulse.parser.string.SingleMessageParser;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.registry.CommandRegistry;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.BuildVersion;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelInvite;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyInvite;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.service.FriendService;
import org.misqzy.flectonesocial.common.service.PartyService;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Registers all FlectoneSocial commands through FlectonePulse's {@link CommandRegistry}
 * using FlectonePulse's own {@link SingleMessageParser} and {@link MessageParser} so Cloud
 * Brigadier enables server-side tab-completion ({@code .cloudSuggestions()}) on Paper/Purpur
 * as well as all other supported platforms.
 *
 * <p>Note: FlectonePulse's {@code CommandRegistryImpl} and {@code PaperRegistrationHandler}
 * accept one Cloud root command per root label (matching {@code FlectonepulseModuleImpl}), so
 * each root registers its full argument signature with dynamic context-aware suggestion
 * providers and FlectonePulse-styled paginated lists.</p>
 */
public final class SocialCommands {

    private static final List<String> FRIEND_ACTIONS = List.of(
            "add", "accept", "deny", "remove", "list", "requests", "toggle", "chat"
    );
    private static final List<String> PARTY_ACTIONS = List.of(
            "create", "invite", "accept", "open", "join", "leave", "kick",
            "promote", "demote", "transfer", "disband", "list", "chat"
    );
    private static final List<String> CHANNEL_ACTIONS = List.of(
            "create", "join", "leave", "delete", "invite", "kick", "mute",
            "promote", "demote", "transfer", "visibility", "password", "info", "list", "chat"
    );
    private static final List<String> ADMIN_ACTIONS = List.of("reload", "status");

    private final SocialCore core;
    private final PulseMessageSender sender;
    private final SocialChatDispatcher chatDispatcher;
    private final FPlayerService fPlayerService;
    private final SocialService pulseSocialService;
    private final ProxyRegistry proxyRegistry;
    private final PermissionChecker permissionChecker;
    private final MessagePipeline pipeline;
    private final ParserDescriptor<FPlayer, String> singleArg;
    private final ParserDescriptor<FPlayer, String> greedyArg;
    private final AddonConfig<SocialAddonConfig> addonConfig;
    private final AddonConfig<SocialCommandConfig> commandConfig;
    private final AddonConfig<SocialPermissionConfig> permissionConfig;
    private final Runnable reloadAction;
    private final List<String> registeredRoots = new ArrayList<>();

    public SocialCommands(SocialCore core, PulseMessageSender sender, SocialChatDispatcher chatDispatcher,
                          FPlayerService fPlayerService, SocialService pulseSocialService,
                          ProxyRegistry proxyRegistry, PermissionChecker permissionChecker,
                          MessagePipeline pipeline,
                          SingleMessageParser singleMessageParser, MessageParser messageParser,
                          AddonConfig<SocialAddonConfig> addonConfig,
                          AddonConfig<SocialCommandConfig> commandConfig,
                          AddonConfig<SocialPermissionConfig> permissionConfig,
                          Runnable reloadAction) {
        this.core = core;
        this.sender = sender;
        this.chatDispatcher = chatDispatcher;
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.proxyRegistry = proxyRegistry;
        this.permissionChecker = permissionChecker;
        this.pipeline = pipeline;
        this.singleArg = ParserDescriptor.of(singleMessageParser, String.class);
        this.greedyArg = ParserDescriptor.of(messageParser, String.class);
        this.addonConfig = addonConfig;
        this.commandConfig = commandConfig;
        this.permissionConfig = permissionConfig;
        this.reloadAction = reloadAction;
    }

    public void registerAll(CommandRegistry registry) {
        registeredRoots.clear();
        SocialCommandConfig cfg = commandConfig.get();
        if (!cfg.enable()) return;

        registerFriendCommands(registry, cfg.safeFriendAliases());
        registerPartyCommands(registry, cfg.safePartyAliases());
        registerChannelCommands(registry, cfg.safeChannelAliases());
        registerAdminCommands(registry, cfg.safeAdminAliases());
    }

    public void unregisterAll(CommandRegistry registry) {
        for (String root : registeredRoots) {
            registry.unregisterCommand(root);
        }
        registeredRoots.clear();
    }

    // --- Cloud Command Builders (using FlectonePulse parsers for native Brigadier tab-complete) ---

    private void registerFriendCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeFriend().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(FRIEND_ACTIONS))
                .optional("target", singleArg, friendArg1Suggestions())
                .optional("message", greedyArg)
                .handler(ctx -> dispatchFriend(
                        ctx.sender(),
                        root,
                        ctx.getOrDefault("action", "list"),
                        ctx.getOrDefault("target", null),
                        ctx.getOrDefault("message", null)
                )));
    }

    private void registerPartyCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeParty().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(PARTY_ACTIONS))
                .optional("target", singleArg, partyArg1Suggestions())
                .optional("message", greedyArg)
                .handler(ctx -> dispatchParty(
                        ctx.sender(),
                        root,
                        ctx.getOrDefault("action", "list"),
                        ctx.getOrDefault("target", null),
                        ctx.getOrDefault("message", null)
                )));
    }

    private void registerChannelCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeChannel().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(CHANNEL_ACTIONS))
                .optional("channel", singleArg, channelArg1Suggestions())
                .optional("value", singleArg, channelArg2Suggestions())
                .optional("rest", greedyArg)
                .handler(ctx -> dispatchChannel(
                        ctx.sender(),
                        root,
                        ctx.getOrDefault("action", "list"),
                        ctx.getOrDefault("channel", null),
                        ctx.getOrDefault("value", null),
                        ctx.getOrDefault("rest", null)
                )));
    }

    private void registerAdminCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeAdmin().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(ADMIN_ACTIONS))
                .handler(ctx -> dispatchAdmin(ctx.sender(), root, ctx.getOrDefault("action", "status"))));
    }

    // --- Context-Aware Cloud Suggestion Providers ---

    private BlockingSuggestionProvider<FPlayer> actionSuggestions(List<String> actions) {
        return (ctx, input) -> {
            String prefix = prefixOf(input.lastRemainingToken());
            return actions.stream()
                    .filter(a -> matches(a, prefix))
                    .map(Suggestion::suggestion)
                    .toList();
        };
    }

    private BlockingSuggestionProvider<FPlayer> friendArg1Suggestions() {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String action = lower(ctx.getOrDefault("action", ""));
            String prefix = prefixOf(input.lastRemainingToken());
            List<String> values = switch (action) {
                case "add" -> listOnlinePlayers(actor, prefix);
                case "accept", "deny" -> core.friends().getIncomingRequests(actor.uuid()).stream()
                        .map(FriendRequest::senderName)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList();
                case "remove" -> listFriendNames(actor, prefix);
                case "toggle" -> List.of("requests", "notify", "party").stream()
                        .filter(o -> matches(o, prefix)).toList();
                case "list" -> pageSuggestions(core.friends().getFriendUuids(actor.uuid()).size(),
                        commandConfig.get().safeFriend().safePerPage(), prefix);
                case "requests" -> {
                    int total = core.friends().getIncomingRequests(actor.uuid()).size()
                            + core.friends().getOutgoingRequests(actor.uuid()).size();
                    yield pageSuggestions(total, commandConfig.get().safeFriend().safePerPage(), prefix);
                }
                default -> List.of();
            };
            return toSuggestions(values);
        };
    }

    private BlockingSuggestionProvider<FPlayer> partyArg1Suggestions() {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String action = lower(ctx.getOrDefault("action", ""));
            String prefix = prefixOf(input.lastRemainingToken());
            List<String> values = switch (action) {
                case "invite" -> listOnlinePlayers(actor, prefix);
                case "accept" -> core.parties().getInvitesFor(actor.uuid()).stream()
                        .map(PartyInvite::inviterName)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList();
                case "join" -> listOpenPartyLeaders(actor, prefix);
                case "kick", "promote", "demote", "transfer" -> listPartyMembers(actor, prefix);
                case "list" -> core.parties().getPartyOf(actor.uuid())
                        .map(p -> pageSuggestions(p.size(), commandConfig.get().safeParty().safePerPage(), prefix))
                        .orElse(List.of());
                default -> List.of();
            };
            return toSuggestions(values);
        };
    }

    private BlockingSuggestionProvider<FPlayer> channelArg1Suggestions() {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String action = lower(ctx.getOrDefault("action", ""));
            String prefix = prefixOf(input.lastRemainingToken());
            List<String> values = switch (action) {
                case "join" -> listJoinableChannels(actor, prefix);
                case "leave", "chat", "info" -> core.channels().getChannelsOf(actor.uuid()).stream()
                        .map(CustomChannel::name).filter(n -> matches(n, prefix)).toList();
                case "delete", "invite", "kick", "mute", "promote", "demote", "transfer", "visibility", "password" ->
                        listModeratedChannels(actor, prefix);
                case "list" -> pageSuggestions(core.channels().getPublicChannels().size(),
                        commandConfig.get().safeChannel().safePerPage(), prefix);
                default -> List.of();
            };
            return toSuggestions(values);
        };
    }

    private BlockingSuggestionProvider<FPlayer> channelArg2Suggestions() {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String action = lower(ctx.getOrDefault("action", ""));
            String channelName = ctx.getOrDefault("channel", null);
            String prefix = prefixOf(input.lastRemainingToken());
            List<String> values = switch (action) {
                case "invite" -> listOnlinePlayers(actor, prefix);
                case "kick", "mute", "promote", "demote", "transfer" -> {
                    if (channelName == null || channelName.isBlank()) yield List.of();
                    yield core.channels().getChannel(channelName)
                            .map(ch -> ch.members().values().stream()
                                    .filter(m -> !m.uuid().equals(actor.uuid()))
                                    .map(ChannelMember::name)
                                    .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                                    .toList())
                            .orElse(List.of());
                }
                default -> List.of();
            };
            return toSuggestions(values);
        };
    }

    private List<String> listOnlinePlayers(FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        for (FPlayer fp : fPlayerService.getOnlineFPlayers()) {
            if (fp.isUnknown() || fp.isConsole() || fp.uuid().equals(actor.uuid())) continue;
            if (!canSee(actor, fp)) continue;
            String name = fp.name();
            if (name != null && matches(name, prefix)) out.add(name);
        }
        return out;
    }

    private List<String> listFriendNames(FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        for (UUID friendId : core.friends().getFriendUuids(actor.uuid())) {
            FPlayer fp = fPlayerService.getFPlayer(friendId);
            String name = (!fp.isUnknown() && fp.name() != null) ? fp.name() : core.friends().resolveName(friendId);
            if (matches(name, prefix)) out.add(name);
        }
        return out;
    }

    private List<String> listOpenPartyLeaders(FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        for (Party party : core.parties().getOpenParties()) {
            if (party.isMember(actor.uuid())) continue;
            String leaderName = party.leader().map(PartyMember::name).orElse(null);
            if (leaderName != null && !leaderName.isBlank() && matches(leaderName, prefix)) {
                out.add(leaderName);
            }
        }
        return out;
    }

    private List<String> listPartyMembers(FPlayer actor, String prefix) {
        return core.parties().getPartyOf(actor.uuid())
                .map(party -> party.memberList().stream()
                        .filter(m -> !m.uuid().equals(actor.uuid()))
                        .map(PartyMember::name)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList())
                .orElse(List.of());
    }

    private List<String> listJoinableChannels(FPlayer actor, String prefix) {
        Set<String> names = new LinkedHashSet<>();
        for (CustomChannel ch : core.channels().getPublicChannels()) {
            if (!ch.isMember(actor.uuid()) && matches(ch.name(), prefix)) {
                names.add(ch.name());
            }
        }
        for (ChannelInvite inv : core.channels().getInvitesFor(actor.uuid())) {
            if (matches(inv.channelName(), prefix)) {
                names.add(inv.channelName());
            }
        }
        return List.copyOf(names);
    }

    private List<String> listModeratedChannels(FPlayer actor, String prefix) {
        boolean isAdmin = permissionChecker.check(actor, permissionConfig.get().safeAdmin());
        Collection<CustomChannel> source = isAdmin
                ? core.channels().getAllChannels()
                : core.channels().getModeratedChannelsOf(actor.uuid());
        return source.stream()
                .map(CustomChannel::name)
                .filter(name -> matches(name, prefix))
                .toList();
    }

    private static List<String> pageSuggestions(int total, int perPage, String prefix) {
        int pages = Math.max(1, (int) Math.ceil((double) total / Math.max(1, perPage)));
        List<String> out = new ArrayList<>(pages);
        for (int i = 1; i <= pages; i++) {
            String s = String.valueOf(i);
            if (matches(s, prefix)) out.add(s);
        }
        return out;
    }

    private static List<Suggestion> toSuggestions(List<String> values) {
        return values.stream().map(Suggestion::suggestion).toList();
    }

    // --- Subcommand Dispatchers ---

    private void dispatchFriend(FPlayer actor, String root, String rawAction, String arg1, String rest) {
        String action = lower(rawAction);
        Optional<Integer> directPage = parsePositiveInt(action);
        if (directPage.isPresent()) {
            handleFriendList(actor, root, directPage.get());
            return;
        }
        switch (action) {
            case "add" -> {
                if (arg1 == null) sendUsage(actor, root + " add", root + " add <player>");
                else handleFriendAdd(actor, arg1);
            }
            case "accept" -> {
                if (arg1 == null) sendUsage(actor, root + " accept", root + " accept <player>");
                else handleFriendAccept(actor, arg1);
            }
            case "deny" -> {
                if (arg1 == null) sendUsage(actor, root + " deny", root + " deny <player>");
                else handleFriendDeny(actor, arg1);
            }
            case "remove" -> {
                if (arg1 == null) sendUsage(actor, root + " remove", root + " remove <player>");
                else handleFriendRemove(actor, arg1);
            }
            case "list" -> handleFriendList(actor, root, parsePageOrInvalid(arg1));
            case "requests" -> handleFriendRequests(actor, root, parsePageOrInvalid(arg1));
            case "toggle" -> handleFriendToggle(actor, arg1 != null ? arg1 : "requests");
            case "chat" -> handleFriendChat(actor, joinArgs(arg1, rest));
            default -> sendUsage(actor, root, root + " <add|accept|deny|remove|list|requests|toggle|chat>");
        }
    }

    private void dispatchParty(FPlayer actor, String root, String rawAction, String arg1, String rest) {
        String action = lower(rawAction);
        Optional<Integer> directPage = parsePositiveInt(action);
        if (directPage.isPresent()) {
            handlePartyList(actor, root, directPage.get());
            return;
        }
        switch (action) {
            case "create" -> handlePartyCreate(actor, joinArgs(arg1, rest));
            case "invite" -> {
                if (arg1 == null) sendUsage(actor, root + " invite", root + " invite <player>");
                else handlePartyInvite(actor, arg1);
            }
            case "accept" -> handlePartyAccept(actor, arg1);
            case "open" -> handlePartyOpen(actor);
            case "join" -> {
                if (arg1 == null) sendUsage(actor, root + " join", root + " join <leader>");
                else handlePartyJoin(actor, arg1);
            }
            case "leave" -> handlePartyLeave(actor);
            case "kick" -> {
                if (arg1 == null) sendUsage(actor, root + " kick", root + " kick <player>");
                else handlePartyKick(actor, arg1);
            }
            case "promote" -> {
                if (arg1 == null) sendUsage(actor, root + " promote", root + " promote <player>");
                else handlePartyRole(actor, arg1, PartyRole.MODERATOR);
            }
            case "demote" -> {
                if (arg1 == null) sendUsage(actor, root + " demote", root + " demote <player>");
                else handlePartyRole(actor, arg1, PartyRole.MEMBER);
            }
            case "transfer" -> {
                if (arg1 == null) sendUsage(actor, root + " transfer", root + " transfer <player>");
                else handlePartyTransfer(actor, arg1);
            }
            case "disband" -> handlePartyDisband(actor);
            case "list" -> handlePartyList(actor, root, parsePageOrInvalid(arg1));
            case "chat" -> handlePartyChat(actor, joinArgs(arg1, rest));
            default -> sendUsage(actor, root, root + " <create|invite|accept|open|join|leave|kick|promote|demote|transfer|disband|list|chat>");
        }
    }

    private void dispatchChannel(FPlayer actor, String root, String rawAction, String arg1, String arg2, String rest) {
        String action = lower(rawAction);
        Optional<Integer> directPage = parsePositiveInt(action);
        if (directPage.isPresent()) {
            handleChannelList(actor, root, directPage.get());
            return;
        }
        switch (action) {
            case "create" -> {
                if (!permissionChecker.check(actor, permissionConfig.get().safeChannelCreate())) {
                    sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                    return;
                }
                if (arg1 == null) {
                    sendUsage(actor, root + " create", root + " create <name> [tag] [password]");
                    return;
                }
                handleChannelCreate(actor, arg1, arg2, firstToken(rest));
            }
            case "join" -> {
                if (arg1 == null) sendUsage(actor, root + " join", root + " join <channel> [password]");
                else handleChannelJoin(actor, arg1, arg2);
            }
            case "leave" -> {
                if (arg1 == null) sendUsage(actor, root + " leave", root + " leave <channel>");
                else handleChannelLeave(actor, arg1);
            }
            case "delete" -> {
                if (arg1 == null) sendUsage(actor, root + " delete", root + " delete <channel>");
                else handleChannelDelete(actor, arg1);
            }
            case "invite" -> {
                if (arg1 == null || arg2 == null) sendUsage(actor, root + " invite", root + " invite <channel> <player>");
                else handleChannelInvite(actor, arg1, arg2);
            }
            case "kick" -> {
                if (arg1 == null || arg2 == null) sendUsage(actor, root + " kick", root + " kick <channel> <player>");
                else handleChannelKick(actor, arg1, arg2);
            }
            case "mute" -> {
                if (arg1 == null || arg2 == null) sendUsage(actor, root + " mute", root + " mute <channel> <player>");
                else handleChannelMute(actor, arg1, arg2);
            }
            case "promote" -> {
                if (arg1 == null || arg2 == null) sendUsage(actor, root + " promote", root + " promote <channel> <player>");
                else handleChannelRole(actor, arg1, arg2, ChannelRole.MODERATOR);
            }
            case "demote" -> {
                if (arg1 == null || arg2 == null) sendUsage(actor, root + " demote", root + " demote <channel> <player>");
                else handleChannelRole(actor, arg1, arg2, ChannelRole.MEMBER);
            }
            case "transfer" -> {
                if (arg1 == null || arg2 == null) sendUsage(actor, root + " transfer", root + " transfer <channel> <player>");
                else handleChannelTransfer(actor, arg1, arg2);
            }
            case "visibility" -> {
                if (arg1 == null) sendUsage(actor, root + " visibility", root + " visibility <channel>");
                else handleChannelVisibility(actor, arg1);
            }
            case "password" -> {
                if (arg1 == null) sendUsage(actor, root + " password", root + " password <channel> [password]");
                else handleChannelPassword(actor, arg1, arg2);
            }
            case "info" -> {
                if (arg1 == null) sendUsage(actor, root + " info", root + " info <channel>");
                else handleChannelInfo(actor, arg1);
            }
            case "chat" -> {
                if (arg1 == null) sendUsage(actor, root + " chat", root + " chat <channel> [message]");
                else handleChannelChat(actor, arg1, joinArgs(arg2, rest));
            }
            case "list" -> handleChannelList(actor, root, parsePageOrInvalid(arg1));
            default -> sendUsage(actor, root, root + " <create|join|leave|delete|invite|kick|mute|promote|demote|transfer|visibility|password|info|list|chat>");
        }
    }

    private void dispatchAdmin(FPlayer actor, String root, String rawAction) {
        String action = lower(rawAction);
        if ("reload".equals(action)) {
            core.platform().scheduler().runAsync(() -> {
                reloadAction.run();
                sender.sendSystem(actor, SocialLocalization::reloaded,
                        Map.of("storage", core.storage().type().name()));
            });
            return;
        }
        if (!"status".equals(action)) {
            sendUsage(actor, root, root + " <reload|status>");
            return;
        }
        core.platform().scheduler().runAsync(() -> {
            SocialLocalization loc = sender.localization(actor);
            boolean dbOk = core.storage().testConnection();
            boolean proxyActive = proxyRegistry != null && proxyRegistry.hasEnabledProxy();
            sender.sendSystem(actor, SocialLocalization::statusFormat,
                    Map.of(
                            "version", BuildVersion.VERSION,
                            "storage", core.storage().type().name(),
                            "proxy", proxyActive ? loc.labels().proxyEnabled() : loc.labels().proxyLocal(),
                            "parties", String.valueOf(core.parties().allParties().size()),
                            "channels", String.valueOf(core.channels().getAllChannels().size())
                    ),
                    Map.of(
                            "db_ok", dbOk ? loc.labels().statusOk() : loc.labels().statusError()
                    ));
        });
    }

    // --- Friend handlers ---

    private void handleFriendAdd(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            FPlayer target = resolvePlayer(targetName);
            if (target == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.friends().sendRequest(actor.uuid(), actor.name(), target.uuid(), target.name());
            switch (res.status()) {
                case SUCCESS -> {
                    sender.sendSystem(actor, loc -> loc.friend().requestSent(), Map.of("target", target.name()));
                    if (target.isOnline()) {
                        sender.sendNotify(target, loc -> loc.friend().requestReceived(), Map.of("sender", actor.name()));
                    }
                }
                case AUTO_ACCEPTED -> {
                    sender.sendSystem(actor, loc -> loc.friend().requestAccepted(), Map.of("target", target.name()));
                    if (target.isOnline()) {
                        sender.sendNotify(target, loc -> loc.friend().requestAccepted(), Map.of("target", actor.name()));
                    }
                }
                case ALREADY_FRIENDS -> sender.sendSystem(actor, loc -> loc.friend().alreadyFriends(), Map.of("target", target.name()));
                case ALREADY_REQUESTED -> sender.sendSystem(actor, loc -> loc.friend().alreadyRequested(), Map.of("target", target.name()));
                case TARGET_REQUESTS_DISABLED -> sender.sendSystem(actor, loc -> loc.friend().requestsDisabled(), Map.of("target", target.name()));
                case MAX_FRIENDS_REACHED, TARGET_MAX_FRIENDS_REACHED -> sender.sendSystem(actor, loc -> loc.friend().maxReached(), Map.of());
                case SELF_NOT_ALLOWED -> sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleFriendAccept(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.friends().acceptRequest(actor.uuid(), actor.name(), targetUuid);
            String resolvedName = core.friends().resolveName(targetUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    sender.sendSystem(actor, loc -> loc.friend().requestAccepted(), Map.of("target", resolvedName));
                    FPlayer requester = fPlayerService.getFPlayer(targetUuid);
                    if (!requester.isUnknown() && requester.isOnline()) {
                        sender.sendNotify(requester, loc -> loc.friend().requestAccepted(), Map.of("target", actor.name()));
                    }
                }
                case REQUEST_NOT_FOUND -> sender.sendSystem(actor, loc -> loc.friend().requestNotFound(), Map.of("target", targetName));
                case MAX_FRIENDS_REACHED, TARGET_MAX_FRIENDS_REACHED -> sender.sendSystem(actor, loc -> loc.friend().maxReached(), Map.of());
                case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleFriendDeny(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.friends().denyRequest(actor.uuid(), targetUuid);
            if (res.status() == FriendService.ActionStatus.SUCCESS) {
                sender.sendSystem(actor, loc -> loc.friend().requestDenied(), Map.of("target", targetName));
            } else {
                sender.sendSystem(actor, loc -> loc.friend().requestNotFound(), Map.of("target", targetName));
            }
        });
    }

    private void handleFriendRemove(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.friends().removeFriend(actor.uuid(), targetUuid);
            if (res.status() == FriendService.ActionStatus.SUCCESS) {
                sender.sendSystem(actor, loc -> loc.friend().removed(), Map.of("target", core.friends().resolveName(targetUuid)));
            } else if (res.status() == FriendService.ActionStatus.NOT_FRIENDS) {
                sender.sendSystem(actor, loc -> loc.friend().notFriends(), Map.of("target", targetName));
            }
        });
    }

    private record FriendEntry(UUID uuid, String name, boolean online) {}

    private void handleFriendList(FPlayer actor, String root, int page) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            Set<UUID> friendUuids = core.friends().getFriendUuids(actor.uuid());
            if (friendUuids.isEmpty()) {
                sender.sendSystem(actor, loc -> loc.friend().listEmpty(), Map.of());
                return;
            }
            List<FriendEntry> entries = new ArrayList<>(friendUuids.size());
            int onlineCount = 0;
            for (UUID id : friendUuids) {
                FPlayer fp = fPlayerService.getFPlayer(id);
                boolean isOnline = !fp.isUnknown() && fp.isOnline() && canSee(actor, fp);
                String name = (!fp.isUnknown() && fp.name() != null) ? fp.name() : core.friends().resolveName(id);
                if (isOnline) onlineCount++;
                entries.add(new FriendEntry(id, name, isOnline));
            }
            entries.sort(Comparator.comparing(FriendEntry::online).reversed()
                    .thenComparing(FriendEntry::name, String.CASE_INSENSITIVE_ORDER));

            int perPage = commandConfig.get().safeFriend().safePerPage();
            int countPage = Math.max(1, (int) Math.ceil((double) entries.size() / perPage));
            if (page < 1 || page > countPage) {
                sender.sendSystem(actor, SocialLocalization::nullPage, Map.of());
                return;
            }

            SocialLocalization loc = sender.localization(actor);
            List<FriendEntry> slice = entries.subList((page - 1) * perPage, Math.min(entries.size(), page * perPage));

            StringBuilder sb = new StringBuilder();
            sb.append(PulseMessageSender.applyPlaceholders(
                    loc.friend().listHeader(),
                    Map.of("online", String.valueOf(onlineCount), "count", String.valueOf(entries.size()))
            )).append("<br>");

            TagResolver resolvers = TagResolver.empty();
            for (int i = 0; i < slice.size(); i++) {
                FriendEntry entry = slice.get(i);
                String template = entry.online() ? loc.friend().listLineOnline() : loc.friend().listLineOffline();
                String statusSymbol = entry.online() ? loc.labels().onlineSymbol() : loc.labels().offlineSymbol();
                String line = PulseMessageSender.applyPlaceholders(
                        template,
                        Map.of("name", entry.name()),
                        Map.of("status", statusSymbol)
                ).replace("<target", "<target_" + i);
                sb.append(line).append("<br>");
                resolvers = TagResolver.resolver(resolvers, targetTagFor(actor, i, entry.uuid(), entry.name()));
            }

            sb.append(formatFooter(loc.friend().listFooter(), "/" + root + " list", page, countPage));
            sender.sendFormatted(actor, sb.toString(), resolvers);
        });
    }

    private record RequestEntry(UUID uuid, String name, boolean incoming) {}

    private void handleFriendRequests(FPlayer actor, String root, int page) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            Collection<FriendRequest> incoming = core.friends().getIncomingRequests(actor.uuid());
            Collection<FriendRequest> outgoing = core.friends().getOutgoingRequests(actor.uuid());
            if (incoming.isEmpty() && outgoing.isEmpty()) {
                sender.sendSystem(actor, loc -> loc.friend().requestsEmpty(), Map.of());
                return;
            }
            List<RequestEntry> entries = new ArrayList<>(incoming.size() + outgoing.size());
            for (FriendRequest r : incoming) {
                entries.add(new RequestEntry(r.senderUuid(), r.senderName(), true));
            }
            for (FriendRequest r : outgoing) {
                entries.add(new RequestEntry(r.targetUuid(), r.targetName(), false));
            }

            int perPage = commandConfig.get().safeFriend().safePerPage();
            int countPage = Math.max(1, (int) Math.ceil((double) entries.size() / perPage));
            if (page < 1 || page > countPage) {
                sender.sendSystem(actor, SocialLocalization::nullPage, Map.of());
                return;
            }

            SocialLocalization loc = sender.localization(actor);
            List<RequestEntry> slice = entries.subList((page - 1) * perPage, Math.min(entries.size(), page * perPage));

            StringBuilder sb = new StringBuilder();
            sb.append(PulseMessageSender.applyPlaceholders(
                    loc.friend().requestsHeader(),
                    Map.of("count", String.valueOf(entries.size()))
            )).append("<br>");

            TagResolver resolvers = TagResolver.empty();
            for (int i = 0; i < slice.size(); i++) {
                RequestEntry entry = slice.get(i);
                String template = entry.incoming()
                        ? loc.friend().requestsLineIncoming()
                        : loc.friend().requestsLineOutgoing();
                String line = PulseMessageSender.applyPlaceholders(
                        template,
                        Map.of("name", entry.name())
                ).replace("<target", "<target_" + i);
                sb.append(line).append("<br>");
                resolvers = TagResolver.resolver(resolvers, targetTagFor(actor, i, entry.uuid(), entry.name()));
            }

            sb.append(formatFooter(loc.friend().requestsFooter(), "/" + root + " requests", page, countPage));
            sender.sendFormatted(actor, sb.toString(), resolvers);
        });
    }

    private void handleFriendToggle(FPlayer actor, String option) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            SocialLocalization loc = sender.localization(actor);
            SocialSettings current = core.friends().getSettings(actor.uuid(), actor.name());
            SocialSettings next;
            String settingLabel;
            boolean enabled;
            if ("notify".equalsIgnoreCase(option)) {
                next = current.withFriendNotifyEnabled(!current.friendNotifyEnabled());
                settingLabel = loc.labels().settingNotify();
                enabled = next.friendNotifyEnabled();
            } else if ("party".equalsIgnoreCase(option)) {
                next = current.withPartyInvitesEnabled(!current.partyInvitesEnabled());
                settingLabel = loc.labels().settingParty();
                enabled = next.partyInvitesEnabled();
            } else {
                next = current.withFriendRequestsEnabled(!current.friendRequestsEnabled());
                settingLabel = loc.labels().settingRequests();
                enabled = next.friendRequestsEnabled();
            }
            core.friends().updateSettings(next);
            sender.sendSystem(actor, SocialLocalization::settingUpdated,
                    Map.of("setting", settingLabel),
                    Map.of("state", enabled ? loc.labels().enabled() : loc.labels().disabled()));
        });
    }

    private void handleFriendChat(FPlayer actor, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            core.platform().scheduler().runAsync(() -> {
                SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
                boolean alreadyFriends = isPulseChatActive(actor, PulseChatRegistrar.CHAT_FRIENDS, s.chatMode() == ChatMode.FRIENDS);
                ChatMode next = alreadyFriends ? ChatMode.DEFAULT : ChatMode.FRIENDS;
                setPulseChatMode(actor, next, s.activeChannelName());
                SocialLocalization loc = sender.localization(actor);
                sender.sendSystem(actor, SocialLocalization::chatModeSet,
                        Map.of("mode", formatChatMode(loc, next, s.activeChannelName())));
            });
            return;
        }
        chatDispatcher.sendFriendChat(actor, message);
    }

    // --- Party handlers ---

    private void handlePartyCreate(FPlayer actor, String name) {
        if (actor.isConsole()) return;
        String resolvedName = (name == null || name.isBlank()) ? defaultPartyName(actor) : name;
        var res = core.parties().createParty(actor.uuid(), actor.name(), resolvedName);
        switch (res.status()) {
            case SUCCESS -> sender.sendSystem(actor, loc -> loc.party().created(), Map.of("party", res.party().name()));
            case ALREADY_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().alreadyInParty(), Map.of());
            case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
            default -> {}
        }
    }

    private void handlePartyInvite(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        FPlayer target = resolvePlayer(targetName);
        if (target == null || !target.isOnline()) {
            sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            return;
        }
        var res = core.parties().invite(actor.uuid(), actor.name(), target.uuid(), target.name(), defaultPartyName(actor));
        switch (res.status()) {
            case SUCCESS -> {
                sender.sendSystem(actor, loc -> loc.party().invited(), Map.of("target", target.name()));
                sender.sendNotify(target, loc -> loc.party().inviteReceived(), Map.of("sender", actor.name()));
            }
            case TARGET_ALREADY_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().targetInParty(), Map.of("target", target.name()));
            case TARGET_INVITES_DISABLED -> sender.sendSystem(actor, loc -> loc.party().invitesDisabled(), Map.of("target", target.name()));
            case PARTY_FULL -> sender.sendSystem(actor, loc -> loc.party().partyFull(), Map.of());
            case SELF_NOT_ALLOWED -> sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
            case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
            case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
            default -> {}
        }
    }

    private void handlePartyAccept(FPlayer actor, String inviterName) {
        if (actor.isConsole()) return;
        UUID inviterUuid = inviterName == null ? null : resolveUuid(inviterName).orElse(null);
        var res = core.parties().acceptInvite(actor.uuid(), actor.name(), inviterUuid);
        switch (res.status()) {
            case SUCCESS -> notifyParty(res.party(), loc -> loc.party().joined(), Map.of("player", actor.name()));
            case ALREADY_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().alreadyInParty(), Map.of());
            case PARTY_FULL -> sender.sendSystem(actor, loc -> loc.party().partyFull(), Map.of());
            case INVITE_NOT_FOUND, PARTY_NOT_FOUND -> sender.sendSystem(actor, loc -> loc.party().inviteNotFound(), Map.of());
            default -> {}
        }
    }

    private void handlePartyOpen(FPlayer actor) {
        if (actor.isConsole()) return;
        var res = core.parties().toggleOpen(actor.uuid());
        switch (res.status()) {
            case SUCCESS -> {
                if (res.party().open()) {
                    notifyParty(res.party(), loc -> loc.party().opened(), Map.of("leader", actor.name()));
                } else {
                    notifyParty(res.party(), loc -> loc.party().closed(), Map.of());
                }
            }
            case NOT_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
            case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
            default -> {}
        }
    }

    private void handlePartyJoin(FPlayer actor, String leaderName) {
        if (actor.isConsole()) return;
        UUID leaderUuid = resolveUuid(leaderName).orElse(null);
        if (leaderUuid == null) {
            sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", leaderName));
            return;
        }
        var res = core.parties().joinOpenParty(actor.uuid(), actor.name(), leaderUuid);
        switch (res.status()) {
            case SUCCESS -> notifyParty(res.party(), loc -> loc.party().joined(), Map.of("player", actor.name()));
            case ALREADY_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().alreadyInParty(), Map.of());
            case PARTY_NOT_OPEN -> sender.sendSystem(actor, loc -> loc.party().notOpen(), Map.of());
            case PARTY_FULL -> sender.sendSystem(actor, loc -> loc.party().partyFull(), Map.of());
            case PARTY_NOT_FOUND -> sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", leaderName));
            case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
            default -> {}
        }
    }

    private void handlePartyLeave(FPlayer actor) {
        if (actor.isConsole()) return;
        var res = core.parties().leave(actor.uuid());
        if (res.status() == PartyService.Status.NOT_IN_PARTY) {
            sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            return;
        }
        clearPulseChatIf(actor, PulseChatRegistrar.CHAT_PARTY);
        sender.sendSystem(actor, loc -> loc.party().left(), Map.of("player", actor.name()));
        if (res.party() != null && res.party().size() > 0 && !res.party().isMember(actor.uuid())) {
            notifyParty(res.party(), loc -> loc.party().left(), Map.of("player", actor.name()));
        }
    }

    private void handlePartyKick(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        UUID targetUuid = resolveUuid(targetName).orElse(null);
        if (targetUuid == null) {
            sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            return;
        }
        var res = core.parties().kick(actor.uuid(), targetUuid);
        switch (res.status()) {
            case SUCCESS -> {
                notifyParty(res.party(), loc -> loc.party().kicked(), Map.of("target", targetName));
                FPlayer kicked = fPlayerService.getFPlayer(targetUuid);
                if (!kicked.isUnknown() && kicked.isOnline()) {
                    sender.sendNotify(kicked, loc -> loc.party().kicked(), Map.of("target", kicked.name()));
                }
            }
            case NOT_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
            case TARGET_NOT_IN_PARTY -> sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            default -> {}
        }
    }

    private void handlePartyTransfer(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        UUID targetUuid = resolveUuid(targetName).orElse(null);
        if (targetUuid == null) {
            sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            return;
        }
        var res = core.parties().transferLeader(actor.uuid(), targetUuid);
        if (res.status() == PartyService.Status.SUCCESS) {
            notifyParty(res.party(), loc -> loc.party().leaderTransferred(), Map.of("target", targetName));
        } else if (res.status() == PartyService.Status.NOT_IN_PARTY) {
            sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
        } else {
            sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
        }
    }

    private void handlePartyRole(FPlayer actor, String targetName, PartyRole newRole) {
        if (actor.isConsole()) return;
        UUID targetUuid = resolveUuid(targetName).orElse(null);
        if (targetUuid == null) {
            sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            return;
        }
        var res = core.parties().setMemberRole(actor.uuid(), targetUuid, newRole);
        switch (res.status()) {
            case SUCCESS -> notifyParty(res.party(),
                    newRole == PartyRole.MODERATOR ? loc -> loc.party().promoted() : loc -> loc.party().demoted(),
                    Map.of("target", core.friends().resolveName(targetUuid)));
            case NOT_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            case TARGET_NOT_IN_PARTY -> sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            case INVALID_ROLE_CHANGE, SELF_NOT_ALLOWED -> sender.sendSystem(actor, loc -> loc.party().invalidRoleChange(), Map.of());
            case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
            default -> {}
        }
    }

    private void handlePartyDisband(FPlayer actor) {
        if (actor.isConsole()) return;
        var res = core.parties().disband(actor.uuid());
        if (res.status() == PartyService.Status.SUCCESS) {
            for (PartyMember member : res.party().memberList()) {
                FPlayer fp = fPlayerService.getFPlayer(member.uuid());
                if (!fp.isUnknown()) clearPulseChatIf(fp, PulseChatRegistrar.CHAT_PARTY);
            }
            notifyParty(res.party(), loc -> loc.party().disbanded(), Map.of());
        } else if (res.status() == PartyService.Status.NOT_IN_PARTY) {
            sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
        } else {
            sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
        }
    }

    private void handlePartyList(FPlayer actor, String root, int page) {
        if (actor.isConsole()) return;
        Optional<Party> partyOpt = core.parties().getPartyOf(actor.uuid());
        if (partyOpt.isEmpty()) {
            sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            return;
        }
        Party p = partyOpt.get();
        List<PartyMember> members = new ArrayList<>(p.memberList());
        int perPage = commandConfig.get().safeParty().safePerPage();
        int countPage = Math.max(1, (int) Math.ceil((double) members.size() / perPage));
        if (page < 1 || page > countPage) {
            sender.sendSystem(actor, SocialLocalization::nullPage, Map.of());
            return;
        }

        SocialLocalization loc = sender.localization(actor);
        int max = core.limitResolver().maxPartySize(p.leaderUuid(), core.featureConfig().maxPartySize());
        String maxLabel = max <= 0 ? "∞" : String.valueOf(max);
        String openTag = p.open() ? loc.labels().partyOpenTag() : "";

        StringBuilder sb = new StringBuilder();
        sb.append(PulseMessageSender.applyPlaceholders(
                loc.party().listHeader(),
                Map.of("party", p.name(), "size", String.valueOf(p.size()), "max", maxLabel),
                Map.of("open_tag", openTag)
        )).append("<br>");

        boolean viewerIsLeader = p.isLeader(actor.uuid());
        List<PartyMember> slice = members.subList((page - 1) * perPage, Math.min(members.size(), page * perPage));
        TagResolver resolvers = TagResolver.empty();

        for (int i = 0; i < slice.size(); i++) {
            PartyMember member = slice.get(i);
            FPlayer fp = fPlayerService.getFPlayer(member.uuid());
            boolean isOnline = !fp.isUnknown() && fp.isOnline();
            String statusSymbol = isOnline ? loc.labels().onlineSymbol() : loc.labels().offlineSymbol();
            String roleText = formatPartyRole(loc, member.role());

            String template;
            if (viewerIsLeader && !member.uuid().equals(actor.uuid())) {
                template = member.role() == PartyRole.MODERATOR
                        ? loc.party().listLineLeaderDemote()
                        : loc.party().listLineLeaderPromote();
            } else {
                template = loc.party().listLine();
            }

            String line = PulseMessageSender.applyPlaceholders(
                    template,
                    Map.of("name", member.name()),
                    Map.of("status", statusSymbol, "role", roleText)
            ).replace("<target", "<target_" + i);
            sb.append(line).append("<br>");
            resolvers = TagResolver.resolver(resolvers, targetTagFor(actor, i, member.uuid(), member.name()));
        }

        sb.append(formatFooter(loc.party().listFooter(), "/" + root + " list", page, countPage));
        sender.sendFormatted(actor, sb.toString(), resolvers);
    }

    private void handlePartyChat(FPlayer actor, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            core.platform().scheduler().runAsync(() -> {
                SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
                boolean alreadyParty = isPulseChatActive(actor, PulseChatRegistrar.CHAT_PARTY, s.chatMode() == ChatMode.PARTY);
                ChatMode next = alreadyParty ? ChatMode.DEFAULT : ChatMode.PARTY;
                setPulseChatMode(actor, next, s.activeChannelName());
                SocialLocalization loc = sender.localization(actor);
                sender.sendSystem(actor, SocialLocalization::chatModeSet,
                        Map.of("mode", formatChatMode(loc, next, s.activeChannelName())));
            });
            return;
        }
        chatDispatcher.sendPartyChat(actor, message);
    }

    // --- Channel handlers ---

    private void handleChannelCreate(FPlayer actor, String name, String tag, String password) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            var res = core.channels().createChannel(actor.uuid(), actor.name(), name, tag, password, true);
            switch (res.status()) {
                case SUCCESS -> {
                    core.friends().setChatMode(actor.uuid(), actor.name(), ChatMode.CHANNEL, res.channel().name());
                    sender.sendSystem(actor, loc -> loc.channel().created(),
                            Map.of("channel", res.channel().name(), "tag", res.channel().tag()));
                }
                case INVALID_NAME -> sender.sendSystem(actor, loc -> loc.channel().invalidName(), Map.of());
                case ALREADY_EXISTS -> sender.sendSystem(actor, loc -> loc.channel().alreadyExists(), Map.of("channel", name));
                case MAX_CHANNELS_OWNED -> sender.sendSystem(actor, loc -> loc.channel().limitReached(), Map.of());
                case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelJoin(FPlayer actor, String name, String password) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            boolean admin = permissionChecker.check(actor, permissionConfig.get().safeAdmin());
            var res = core.channels().joinChannel(actor.uuid(), actor.name(), name, password, admin);
            switch (res.status()) {
                case SUCCESS -> {
                    core.friends().setChatMode(actor.uuid(), actor.name(), ChatMode.CHANNEL, res.channel().name());
                    sender.sendSystem(actor, loc -> loc.channel().joined(), Map.of("channel", res.channel().name()));
                }
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case ALREADY_MEMBER -> sender.sendSystem(actor, loc -> loc.channel().alreadyMember(), Map.of("channel", name));
                case WRONG_PASSWORD -> sender.sendSystem(actor, loc -> loc.channel().wrongPassword(), Map.of("channel", name));
                case PRIVATE_CHANNEL -> sender.sendSystem(actor, loc -> loc.channel().privateChannel(), Map.of("channel", name));
                case CHANNEL_FULL -> sender.sendSystem(actor, loc -> loc.channel().limitReached(), Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelLeave(FPlayer actor, String name) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            var res = core.channels().leaveChannel(actor.uuid(), name);
            switch (res.status()) {
                case SUCCESS -> {
                    SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
                    if (name.equalsIgnoreCase(s.activeChannelName())) {
                        setPulseChatMode(actor, ChatMode.DEFAULT, null);
                    }
                    sender.sendSystem(actor, loc -> loc.channel().left(), Map.of("channel", res.channel().name()));
                }
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case NOT_MEMBER -> sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", name));
                case OWNER_CANNOT_LEAVE -> sender.sendSystem(actor, loc -> loc.channel().ownerCannotLeave(), Map.of("channel", name));
                default -> {}
            }
        });
    }

    private void handleChannelDelete(FPlayer actor, String name) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            boolean admin = permissionChecker.check(actor, permissionConfig.get().safeAdmin());
            var res = core.channels().deleteChannel(actor.uuid(), name, admin);
            switch (res.status()) {
                case SUCCESS -> sender.sendSystem(actor, loc -> loc.channel().deleted(), Map.of("channel", res.channel().name()));
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelInvite(FPlayer actor, String channelName, String targetName) {
        if (actor.isConsole()) return;
        FPlayer target = resolvePlayer(targetName);
        if (target == null || !target.isOnline()) {
            sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            return;
        }
        core.platform().scheduler().runAsync(() -> {
            var res = core.channels().inviteMember(actor.uuid(), actor.name(), channelName, target.uuid());
            switch (res.status()) {
                case SUCCESS -> {
                    sender.sendSystem(actor, loc -> loc.channel().invited(),
                            Map.of("target", target.name(), "channel", res.channel().name()));
                    sender.sendNotify(target, loc -> loc.channel().inviteReceived(),
                            Map.of("sender", actor.name(), "channel", res.channel().name()));
                }
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case ALREADY_MEMBER -> sender.sendSystem(actor, loc -> loc.channel().alreadyMember(), Map.of("channel", channelName));
                case CHANNEL_FULL -> sender.sendSystem(actor, loc -> loc.channel().limitReached(), Map.of());
                case SELF_NOT_ALLOWED -> sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case FEATURE_DISABLED -> sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelKick(FPlayer actor, String channelName, String targetName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.channels().kickMember(actor.uuid(), channelName, targetUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    String resolvedName = core.friends().resolveName(targetUuid);
                    SocialSettings targetSettings = core.friends().getSettings(targetUuid, resolvedName);
                    if (targetSettings.chatMode() == ChatMode.CHANNEL
                            && res.channel().name().equalsIgnoreCase(targetSettings.activeChannelName())) {
                        core.friends().setChatMode(targetUuid, resolvedName, ChatMode.DEFAULT, null);
                    }
                    sender.sendSystem(actor, loc -> loc.channel().kicked(),
                            Map.of("target", resolvedName, "channel", res.channel().name()));
                    FPlayer kicked = fPlayerService.getFPlayer(targetUuid);
                    if (!kicked.isUnknown() && kicked.isOnline()) {
                        sender.sendNotify(kicked, loc -> loc.channel().kicked(),
                                Map.of("target", kicked.name(), "channel", res.channel().name()));
                    }
                }
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelMute(FPlayer actor, String channelName, String targetName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.channels().toggleMuteMember(actor.uuid(), channelName, targetUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    String resolvedName = core.friends().resolveName(targetUuid);
                    Function<SocialLocalization, String> msg = res.targetMuted()
                            ? loc -> loc.channel().muted()
                            : loc -> loc.channel().unmuted();
                    Map<String, String> params = Map.of("target", resolvedName, "channel", res.channel().name());
                    sender.sendSystem(actor, msg, params);
                    FPlayer target = fPlayerService.getFPlayer(targetUuid);
                    if (!target.isUnknown() && target.isOnline()) {
                        sender.sendNotify(target, msg, params);
                    }
                }
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case SELF_NOT_ALLOWED -> sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelVisibility(FPlayer actor, String channelName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            var res = core.channels().toggleVisibility(actor.uuid(), channelName);
            switch (res.status()) {
                case SUCCESS -> sender.sendSystem(actor,
                        res.channel().isPublic() ? loc -> loc.channel().visibilityPublic() : loc -> loc.channel().visibilityPrivate(),
                        Map.of("channel", res.channel().name()));
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelRole(FPlayer actor, String channelName, String targetName, ChannelRole newRole) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.channels().setMemberRole(actor.uuid(), channelName, targetUuid, newRole);
            switch (res.status()) {
                case SUCCESS -> sender.sendSystem(actor,
                        newRole == ChannelRole.MODERATOR ? loc -> loc.channel().promoted() : loc -> loc.channel().demoted(),
                        Map.of("target", core.friends().resolveName(targetUuid), "channel", res.channel().name()));
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case INVALID_ROLE_CHANGE, SELF_NOT_ALLOWED -> sender.sendSystem(actor, loc -> loc.party().invalidRoleChange(), Map.of());
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelTransfer(FPlayer actor, String channelName, String targetName) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            var res = core.channels().transferOwner(actor.uuid(), channelName, targetUuid);
            switch (res.status()) {
                case SUCCESS -> sender.sendSystem(actor, loc -> loc.channel().ownerTransferred(),
                        Map.of("target", core.friends().resolveName(targetUuid), "channel", res.channel().name()));
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelInfo(FPlayer actor, String channelName) {
        Optional<CustomChannel> opt = core.channels().getChannel(channelName);
        if (opt.isEmpty()) {
            sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
            return;
        }
        CustomChannel ch = opt.get();
        if (!ch.isPublic() && !ch.isMember(actor.uuid())
                && !permissionChecker.check(actor, permissionConfig.get().safeAdmin())) {
            sender.sendSystem(actor, loc -> loc.channel().privateChannel(), Map.of("channel", ch.name()));
            return;
        }
        SocialLocalization loc = sender.localization(actor);
        String ownerName = ch.member(ch.ownerUuid()).map(ChannelMember::name)
                .orElseGet(() -> core.friends().resolveName(ch.ownerUuid()));
        String visibility = (ch.isPublic() ? loc.labels().visibilityPublic() : loc.labels().visibilityPrivate())
                + (ch.hasPassword() ? " (" + loc.labels().visibilityPassword() + ")" : "");
        String memberList = ch.members().values().stream()
                .map(m -> {
                    String safeName = PulseMessageSender.escapeMiniMessage(m.name());
                    String rolePart = m.role() == ChannelRole.MEMBER ? "" : " " + formatChannelRole(loc, m.role());
                    String mutedPart = m.muted() ? loc.labels().mutedTag() : "";
                    return "<fcolor:2>" + safeName + "</fcolor:2>" + rolePart + mutedPart;
                })
                .collect(Collectors.joining("<fcolor:1>, </fcolor:1>"));

        String rendered = PulseMessageSender.applyPlaceholders(
                loc.channel().infoFormat(),
                Map.of(
                        "channel", ch.name(),
                        "tag", ch.tag(),
                        "owner", ownerName,
                        "visibility", visibility,
                        "size", String.valueOf(ch.members().size())
                ),
                Map.of("members", memberList)
        );
        sender.sendFormatted(actor, rendered, TagResolver.empty());
    }

    private void handleChannelPassword(FPlayer actor, String name, String password) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            var res = core.channels().setPassword(actor.uuid(), name, password);
            switch (res.status()) {
                case SUCCESS -> sender.sendSystem(actor, loc -> loc.channel().passwordUpdated(), Map.of("channel", res.channel().name()));
                case NOT_FOUND -> sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case NO_PERMISSION -> sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                default -> {}
            }
        });
    }

    private void handleChannelList(FPlayer actor, String root, int page) {
        List<CustomChannel> list = core.channels().getPublicChannels();
        if (list.isEmpty()) {
            sender.sendSystem(actor, loc -> loc.channel().listEmpty(), Map.of());
            return;
        }
        int perPage = commandConfig.get().safeChannel().safePerPage();
        int countPage = Math.max(1, (int) Math.ceil((double) list.size() / perPage));
        if (page < 1 || page > countPage) {
            sender.sendSystem(actor, SocialLocalization::nullPage, Map.of());
            return;
        }

        SocialLocalization loc = sender.localization(actor);
        List<CustomChannel> slice = list.subList((page - 1) * perPage, Math.min(list.size(), page * perPage));

        StringBuilder sb = new StringBuilder();
        sb.append(PulseMessageSender.applyPlaceholders(
                loc.channel().listHeader(),
                Map.of("count", String.valueOf(list.size()))
        )).append("<br>");

        for (CustomChannel ch : slice) {
            String template;
            if (!actor.isConsole() && ch.isMember(actor.uuid())) {
                template = loc.channel().listLineJoined();
            } else if (ch.hasPassword()) {
                template = loc.channel().listLinePassword();
            } else {
                template = loc.channel().listLineJoin();
            }
            sb.append(PulseMessageSender.applyPlaceholders(
                    template,
                    Map.of(
                            "channel", ch.name(),
                            "tag", ch.tag(),
                            "size", String.valueOf(ch.members().size())
                    )
            )).append("<br>");
        }

        sb.append(formatFooter(loc.channel().listFooter(), "/" + root + " list", page, countPage));
        sender.sendFormatted(actor, sb.toString(), TagResolver.empty());
    }

    private void handleChannelChat(FPlayer actor, String channelName, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            core.platform().scheduler().runAsync(() -> {
                Optional<CustomChannel> ch = core.channels().getChannel(channelName);
                if (ch.isEmpty()) {
                    sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                    return;
                }
                if (!ch.get().isMember(actor.uuid())) {
                    sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", ch.get().name()));
                    return;
                }
                SocialSettings current = core.friends().getSettings(actor.uuid(), actor.name());
                boolean alreadySameChannel = isPulseChatActive(actor, PulseChatRegistrar.CHAT_CHANNEL,
                        current.chatMode() == ChatMode.CHANNEL)
                        && ch.get().name().equalsIgnoreCase(current.activeChannelName());
                ChatMode next = alreadySameChannel ? ChatMode.DEFAULT : ChatMode.CHANNEL;
                setPulseChatMode(actor, next, ch.get().name());
                SocialLocalization loc = sender.localization(actor);
                sender.sendSystem(actor, SocialLocalization::chatModeSet,
                        Map.of("mode", formatChatMode(loc, next, ch.get().name())));
            });
            return;
        }
        chatDispatcher.sendChannelChat(actor, channelName, message);
    }

    private boolean isPulseChatActive(FPlayer actor, String pulseChatName, boolean fallback) {
        if (pulseSocialService == null) return fallback;
        String current = pulseSocialService.getSetting(actor, SettingText.CHAT_NAME);
        return pulseChatName.equalsIgnoreCase(current);
    }

    private void setPulseChatMode(FPlayer actor, ChatMode mode, String activeChannelName) {
        core.friends().setChatMode(actor.uuid(), actor.name(), mode, activeChannelName);
        if (pulseSocialService == null) return;
        String pulseChat = switch (mode) {
            case PARTY -> PulseChatRegistrar.CHAT_PARTY;
            case FRIENDS -> PulseChatRegistrar.CHAT_FRIENDS;
            case CHANNEL -> PulseChatRegistrar.CHAT_CHANNEL;
            case DEFAULT -> null;
        };
        pulseSocialService.saveSetting(actor, SettingText.CHAT_NAME, pulseChat);
    }

    private void clearPulseChatIf(FPlayer actor, String expectedChatName) {
        if (pulseSocialService != null) {
            String current = pulseSocialService.getSetting(actor, SettingText.CHAT_NAME);
            if (expectedChatName.equalsIgnoreCase(current)) {
                pulseSocialService.saveSetting(actor, SettingText.CHAT_NAME, null);
            }
        }
        SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
        if ((PulseChatRegistrar.CHAT_PARTY.equals(expectedChatName) && s.chatMode() == ChatMode.PARTY)
                || (PulseChatRegistrar.CHAT_CHANNEL.equals(expectedChatName) && s.chatMode() == ChatMode.CHANNEL)) {
            core.friends().setChatMode(actor.uuid(), actor.name(), ChatMode.DEFAULT, s.activeChannelName());
        }
    }

    // --- Formatting & Pagination Helpers ---

    private TagResolver targetTagFor(FPlayer viewer, int index, UUID targetUuid, String fallbackName) {
        FPlayer fp = targetUuid != null ? fPlayerService.getFPlayer(targetUuid) : null;
        if (fp != null && !fp.isUnknown()) {
            return pipeline.targetTag("target_" + index, viewer, fp);
        }
        return pipeline.resolver("target_" + index, Component.text(fallbackName != null ? fallbackName : "?"));
    }

    private static String formatFooter(String footerTemplate, String command, int page, int countPage) {
        return PulseMessageSender.applyPlaceholders(
                footerTemplate,
                Map.of(),
                Map.of(
                        "command", command,
                        "prev_page", String.valueOf(page - 1),
                        "next_page", String.valueOf(page + 1),
                        "current_page", String.valueOf(page),
                        "last_page", String.valueOf(countPage)
                )
        );
    }

    private static String formatPartyRole(SocialLocalization loc, PartyRole role) {
        if (loc == null || loc.roles() == null || loc.roles().party() == null) return role.name();
        return switch (role) {
            case LEADER -> loc.roles().party().leader();
            case MODERATOR -> loc.roles().party().moderator();
            case MEMBER -> loc.roles().party().member();
        };
    }

    private static String formatChannelRole(SocialLocalization loc, ChannelRole role) {
        if (loc == null || loc.roles() == null || loc.roles().channel() == null) return role.name();
        return switch (role) {
            case OWNER -> loc.roles().channel().owner();
            case MODERATOR -> loc.roles().channel().moderator();
            case MEMBER -> loc.roles().channel().member();
        };
    }

    private static String formatChatMode(SocialLocalization loc, ChatMode mode, String channelName) {
        return switch (mode) {
            case DEFAULT -> loc.labels().chatDefault();
            case FRIENDS -> loc.labels().chatFriends();
            case PARTY -> loc.labels().chatParty();
            case CHANNEL -> loc.labels().chatChannel()
                    .replace("<channel>", channelName != null ? channelName : "");
        };
    }

    private String defaultPartyName(FPlayer actor) {
        SocialLocalization loc = sender.localization(actor);
        String template = (loc != null && loc.party() != null && loc.party().defaultName() != null)
                ? loc.party().defaultName()
                : "<leader>'s Party";
        return template.replace("<leader>", actor.name());
    }

    private void sendUsage(FPlayer actor, String command, String syntax) {
        sender.sendSystem(actor, SocialLocalization::usage,
                Map.of("syntax", syntax),
                Map.of("command", command),
                false, false);
    }

    private void notifyParty(Party party, Function<SocialLocalization, String> template, Map<String, String> placeholders) {
        if (party == null) return;
        for (PartyMember member : party.memberList()) {
            FPlayer fp = fPlayerService.getFPlayer(member.uuid());
            if (!fp.isUnknown() && fp.isOnline()) {
                sender.sendNotify(fp, template, placeholders);
            }
        }
    }

    private boolean canSee(FPlayer viewer, FPlayer target) {
        if (target == null || target.isUnknown()) return false;
        if (!core.featureConfig().respectVanish() || pulseSocialService == null || viewer == null) return true;
        return pulseSocialService.canSeeVanished(target, viewer);
    }

    private FPlayer resolvePlayer(String name) {
        FPlayer fp = fPlayerService.getFPlayer(name);
        return (fp == null || fp.isUnknown()) ? null : fp;
    }

    private Optional<UUID> resolveUuid(String name) {
        FPlayer fp = fPlayerService.getFPlayer(name);
        if (fp != null && !fp.isUnknown()) return Optional.of(fp.uuid());
        return core.friends().resolveUuidByName(name);
    }

    private static int parsePageOrInvalid(String raw) {
        if (raw == null || raw.isBlank()) return 1;
        return parsePositiveInt(raw).orElse(-1);
    }

    private static Optional<Integer> parsePositiveInt(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        try {
            int n = Integer.parseInt(raw.trim());
            return n > 0 ? Optional.of(n) : Optional.empty();
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    private static String prefixOf(String token) {
        return token == null ? "" : token.toLowerCase(Locale.ROOT);
    }

    private static boolean matches(String candidate, String lowerPrefix) {
        return lowerPrefix.isEmpty() || candidate.toLowerCase(Locale.ROOT).startsWith(lowerPrefix);
    }

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String joinArgs(String arg1, String rest) {
        if (arg1 == null || arg1.isBlank()) return rest;
        if (rest == null || rest.isBlank()) return arg1;
        return arg1 + " " + rest;
    }

    private static String firstToken(String rest) {
        if (rest == null || rest.isBlank()) return null;
        String trimmed = rest.trim();
        int idx = trimmed.indexOf(' ');
        return idx < 0 ? trimmed : trimmed.substring(0, idx);
    }

    private static void register(CommandRegistry registry,
                                 Function<CommandManager<FPlayer>, Command.Builder<FPlayer>> builder) {
        registry.registerCommand(builder);
    }

    private static Command.Builder<FPlayer> base(CommandManager<FPlayer> manager, String root, String[] aliases, String permission) {
        return manager.commandBuilder(root, aliases).permission(permission);
    }
}
