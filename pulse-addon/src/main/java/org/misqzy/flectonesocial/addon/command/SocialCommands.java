package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.library.cloud.cloud.Command;
import net.flectone.pulse.library.cloud.cloud.CommandManager;
import net.flectone.pulse.library.cloud.cloud.parser.standard.StringParser;
import net.flectone.pulse.library.cloud.cloud.suggestion.SuggestionProvider;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.platform.registry.CommandRegistry;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.BuildVersion;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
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
 * Registers all FlectoneSocial commands with context-aware Cloud tab-completion directly
 * through FlectonePulse's {@link CommandRegistry} so commands work uniformly across Paper,
 * Spigot, Folia, Fabric, NeoForge, Sponge, and Hytale.
 */
public final class SocialCommands {

    private final SocialCore core;
    private final PulseMessageSender sender;
    private final SocialChatDispatcher chatDispatcher;
    private final FPlayerService fPlayerService;
    private final SocialService pulseSocialService;
    private final ProxyRegistry proxyRegistry;
    private final PermissionChecker permissionChecker;
    private final AddonConfig<SocialCommandConfig> commandConfig;
    private final AddonConfig<SocialPermissionConfig> permissionConfig;
    private final Runnable reloadAction;
    private final List<String> registeredRoots = new ArrayList<>();

    public SocialCommands(SocialCore core, PulseMessageSender sender, SocialChatDispatcher chatDispatcher,
                          FPlayerService fPlayerService, SocialService pulseSocialService,
                          ProxyRegistry proxyRegistry, PermissionChecker permissionChecker,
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
        this.commandConfig = commandConfig;
        this.permissionConfig = permissionConfig;
        this.reloadAction = reloadAction;
    }

    public void registerAll(CommandRegistry registry) {
        registeredRoots.clear();
        SocialCommandConfig cfg = commandConfig.get();
        if (!cfg.enable()) return;

        registerFriendCommands(registry, cfg.safeFriendAliases(), cfg.safeFriendChatAliases());
        registerPartyCommands(registry, cfg.safePartyAliases(), cfg.safePartyChatAliases());
        registerChannelCommands(registry, cfg.safeChannelAliases(), cfg.safeChannelChatAliases());
        registerAdminCommands(registry, cfg.safeAdminAliases());
    }

    public void unregisterAll(CommandRegistry registry) {
        for (String root : registeredRoots) {
            registry.unregisterCommand(root);
        }
        registeredRoots.clear();
    }

    // --- Cloud Suggestion Providers ---

    private SuggestionProvider<FPlayer> onlinePlayerSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            String prefix = prefixOf(input.lastRemainingToken());
            List<String> out = new ArrayList<>();
            for (FPlayer fp : fPlayerService.getOnlineFPlayers()) {
                if (fp.isUnknown() || fp.isConsole() || fp.uuid().equals(actor.uuid())) continue;
                if (!canSee(actor, fp)) continue;
                String name = fp.name();
                if (name != null && matches(name, prefix)) out.add(name);
            }
            return out;
        });
    }

    private SuggestionProvider<FPlayer> incomingFriendRequestSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            return core.friends().getIncomingRequests(actor.uuid()).stream()
                    .map(FriendRequest::senderName)
                    .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                    .toList();
        });
    }

    private SuggestionProvider<FPlayer> friendSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            List<String> out = new ArrayList<>();
            for (UUID friendId : core.friends().getFriendUuids(actor.uuid())) {
                FPlayer fp = fPlayerService.getFPlayer(friendId);
                String name = (!fp.isUnknown() && fp.name() != null) ? fp.name() : core.friends().resolveName(friendId);
                if (matches(name, prefix)) out.add(name);
            }
            return out;
        });
    }

    private SuggestionProvider<FPlayer> friendToggleOptionSuggestions() {
        return SuggestionProvider.suggestingStrings("requests", "notify", "party");
    }

    private SuggestionProvider<FPlayer> partyInviterSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            return core.parties().getInvitesFor(actor.uuid()).stream()
                    .map(PartyInvite::inviterName)
                    .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                    .toList();
        });
    }

    private SuggestionProvider<FPlayer> openPartyLeaderSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            List<String> out = new ArrayList<>();
            for (Party party : core.parties().getOpenParties()) {
                if (party.isMember(actor.uuid())) continue;
                String leaderName = party.leader().map(PartyMember::name).orElse(null);
                if (leaderName != null && !leaderName.isBlank() && matches(leaderName, prefix)) {
                    out.add(leaderName);
                }
            }
            return out;
        });
    }

    private SuggestionProvider<FPlayer> partyMemberSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            return core.parties().getPartyOf(actor.uuid())
                    .map(party -> party.memberList().stream()
                            .filter(m -> !m.uuid().equals(actor.uuid()))
                            .map(PartyMember::name)
                            .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                            .toList())
                    .orElse(List.of());
        });
    }

    private SuggestionProvider<FPlayer> joinableChannelSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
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
        });
    }

    private SuggestionProvider<FPlayer> joinedChannelSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            return core.channels().getChannelsOf(actor.uuid()).stream()
                    .map(CustomChannel::name)
                    .filter(name -> matches(name, prefix))
                    .toList();
        });
    }

    private SuggestionProvider<FPlayer> moderatedChannelSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            boolean isAdmin = permissionChecker.check(actor, permissionConfig.get().safeAdmin());
            Collection<CustomChannel> source = isAdmin
                    ? core.channels().getAllChannels()
                    : core.channels().getModeratedChannelsOf(actor.uuid());
            return source.stream()
                    .map(CustomChannel::name)
                    .filter(name -> matches(name, prefix))
                    .toList();
        });
    }

    private SuggestionProvider<FPlayer> channelMemberSuggestions() {
        return SuggestionProvider.blockingStrings((ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String channelName = ctx.getOrDefault("name", null);
            if (channelName == null || channelName.isBlank()) return List.of();
            String prefix = prefixOf(input.lastRemainingToken());
            return core.channels().getChannel(channelName)
                    .map(ch -> ch.members().values().stream()
                            .filter(m -> !m.uuid().equals(actor.uuid()))
                            .map(ChannelMember::name)
                            .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                            .toList())
                    .orElse(List.of());
        });
    }

    private static String prefixOf(String token) {
        return token == null ? "" : token.toLowerCase(Locale.ROOT);
    }

    private static boolean matches(String candidate, String lowerPrefix) {
        return lowerPrefix.isEmpty() || candidate.toLowerCase(Locale.ROOT).startsWith(lowerPrefix);
    }

    // --- Command Registration ---

    private void registerFriendCommands(CommandRegistry registry, List<String> aliases, List<String> chatAliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeFriend().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .literal("add")
                .required("target", StringParser.stringParser(), onlinePlayerSuggestions())
                .handler(ctx -> handleFriendAdd(ctx.sender(), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("accept")
                .required("target", StringParser.stringParser(), incomingFriendRequestSuggestions())
                .handler(ctx -> handleFriendAccept(ctx.sender(), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("deny")
                .required("target", StringParser.stringParser(), incomingFriendRequestSuggestions())
                .handler(ctx -> handleFriendDeny(ctx.sender(), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("remove")
                .required("target", StringParser.stringParser(), friendSuggestions())
                .handler(ctx -> handleFriendRemove(ctx.sender(), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("list")
                .handler(ctx -> handleFriendList(ctx.sender())));

        register(registry, m -> base(m, root, extra, perm)
                .literal("requests")
                .handler(ctx -> handleFriendRequests(ctx.sender())));

        register(registry, m -> base(m, root, extra, perm)
                .literal("toggle")
                .required("option", StringParser.stringParser(), friendToggleOptionSuggestions())
                .handler(ctx -> handleFriendToggle(ctx.sender(), ctx.get("option"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("chat")
                .optional("message", StringParser.greedyStringParser())
                .handler(ctx -> handleFriendChat(ctx.sender(), ctx.getOrDefault("message", null))));

        String fcRoot = chatAliases.getFirst();
        String[] fcExtra = chatAliases.subList(1, chatAliases.size()).toArray(String[]::new);
        registeredRoots.add(fcRoot);
        register(registry, m -> base(m, fcRoot, fcExtra, perm)
                .optional("message", StringParser.greedyStringParser())
                .handler(ctx -> handleFriendChat(ctx.sender(), ctx.getOrDefault("message", null))));
    }

    private void registerPartyCommands(CommandRegistry registry, List<String> aliases, List<String> chatAliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeParty().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .literal("create")
                .optional("name", StringParser.greedyStringParser())
                .handler(ctx -> handlePartyCreate(ctx.sender(), ctx.getOrDefault("name", null))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("invite")
                .required("target", StringParser.stringParser(), onlinePlayerSuggestions())
                .handler(ctx -> handlePartyInvite(ctx.sender(), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("accept")
                .optional("sender", StringParser.stringParser(), partyInviterSuggestions())
                .handler(ctx -> handlePartyAccept(ctx.sender(), ctx.getOrDefault("sender", null))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("open")
                .handler(ctx -> handlePartyOpen(ctx.sender())));

        register(registry, m -> base(m, root, extra, perm)
                .literal("join")
                .required("leader", StringParser.stringParser(), openPartyLeaderSuggestions())
                .handler(ctx -> handlePartyJoin(ctx.sender(), ctx.get("leader"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("leave")
                .handler(ctx -> handlePartyLeave(ctx.sender())));

        register(registry, m -> base(m, root, extra, perm)
                .literal("kick")
                .required("target", StringParser.stringParser(), partyMemberSuggestions())
                .handler(ctx -> handlePartyKick(ctx.sender(), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("transfer")
                .required("target", StringParser.stringParser(), partyMemberSuggestions())
                .handler(ctx -> handlePartyTransfer(ctx.sender(), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("promote")
                .required("target", StringParser.stringParser(), partyMemberSuggestions())
                .handler(ctx -> handlePartyRole(ctx.sender(), ctx.get("target"), PartyRole.MODERATOR)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("demote")
                .required("target", StringParser.stringParser(), partyMemberSuggestions())
                .handler(ctx -> handlePartyRole(ctx.sender(), ctx.get("target"), PartyRole.MEMBER)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("disband")
                .handler(ctx -> handlePartyDisband(ctx.sender())));

        register(registry, m -> base(m, root, extra, perm)
                .literal("list")
                .handler(ctx -> handlePartyList(ctx.sender())));

        register(registry, m -> base(m, root, extra, perm)
                .literal("chat")
                .optional("message", StringParser.greedyStringParser())
                .handler(ctx -> handlePartyChat(ctx.sender(), ctx.getOrDefault("message", null))));

        String pcRoot = chatAliases.getFirst();
        String[] pcExtra = chatAliases.subList(1, chatAliases.size()).toArray(String[]::new);
        registeredRoots.add(pcRoot);
        register(registry, m -> base(m, pcRoot, pcExtra, perm)
                .optional("message", StringParser.greedyStringParser())
                .handler(ctx -> handlePartyChat(ctx.sender(), ctx.getOrDefault("message", null))));
    }

    private void registerChannelCommands(CommandRegistry registry, List<String> aliases, List<String> chatAliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeChannel().name();
        String createPerm = permissionConfig.get().safeChannelCreate().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, createPerm)
                .literal("create")
                .required("name", StringParser.stringParser())
                .optional("tag", StringParser.stringParser())
                .optional("password", StringParser.stringParser())
                .handler(ctx -> handleChannelCreate(ctx.sender(),
                        ctx.get("name"), ctx.getOrDefault("tag", null), ctx.getOrDefault("password", null))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("join")
                .required("name", StringParser.stringParser(), joinableChannelSuggestions())
                .optional("password", StringParser.stringParser())
                .handler(ctx -> handleChannelJoin(ctx.sender(), ctx.get("name"), ctx.getOrDefault("password", null))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("leave")
                .required("name", StringParser.stringParser(), joinedChannelSuggestions())
                .handler(ctx -> handleChannelLeave(ctx.sender(), ctx.get("name"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("delete")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .handler(ctx -> handleChannelDelete(ctx.sender(), ctx.get("name"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("invite")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .required("target", StringParser.stringParser(), onlinePlayerSuggestions())
                .handler(ctx -> handleChannelInvite(ctx.sender(), ctx.get("name"), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("kick")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .required("target", StringParser.stringParser(), channelMemberSuggestions())
                .handler(ctx -> handleChannelKick(ctx.sender(), ctx.get("name"), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("mute")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .required("target", StringParser.stringParser(), channelMemberSuggestions())
                .handler(ctx -> handleChannelMute(ctx.sender(), ctx.get("name"), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("visibility")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .handler(ctx -> handleChannelVisibility(ctx.sender(), ctx.get("name"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("promote")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .required("target", StringParser.stringParser(), channelMemberSuggestions())
                .handler(ctx -> handleChannelRole(ctx.sender(), ctx.get("name"), ctx.get("target"), ChannelRole.MODERATOR)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("demote")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .required("target", StringParser.stringParser(), channelMemberSuggestions())
                .handler(ctx -> handleChannelRole(ctx.sender(), ctx.get("name"), ctx.get("target"), ChannelRole.MEMBER)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("transfer")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .required("target", StringParser.stringParser(), channelMemberSuggestions())
                .handler(ctx -> handleChannelTransfer(ctx.sender(), ctx.get("name"), ctx.get("target"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("info")
                .required("name", StringParser.stringParser(), joinedChannelSuggestions())
                .handler(ctx -> handleChannelInfo(ctx.sender(), ctx.get("name"))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("password")
                .required("name", StringParser.stringParser(), moderatedChannelSuggestions())
                .optional("password", StringParser.stringParser())
                .handler(ctx -> handleChannelPassword(ctx.sender(), ctx.get("name"), ctx.getOrDefault("password", null))));

        register(registry, m -> base(m, root, extra, perm)
                .literal("list")
                .handler(ctx -> handleChannelList(ctx.sender())));

        register(registry, m -> base(m, root, extra, perm)
                .literal("chat")
                .required("name", StringParser.stringParser(), joinedChannelSuggestions())
                .optional("message", StringParser.greedyStringParser())
                .handler(ctx -> handleChannelChat(ctx.sender(), ctx.get("name"), ctx.getOrDefault("message", null))));

        String ccRoot = chatAliases.getFirst();
        String[] ccExtra = chatAliases.subList(1, chatAliases.size()).toArray(String[]::new);
        registeredRoots.add(ccRoot);
        register(registry, m -> base(m, ccRoot, ccExtra, perm)
                .optional("message", StringParser.greedyStringParser())
                .handler(ctx -> handleQuickChannelChat(ctx.sender(), ctx.getOrDefault("message", null))));
    }

    private void registerAdminCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = permissionConfig.get().safeAdmin().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .literal("reload")
                .handler(ctx -> {
                    FPlayer actor = ctx.sender();
                    core.platform().scheduler().runAsync(() -> {
                        reloadAction.run();
                        sender.sendSystem(actor, SocialLocalization::reloaded,
                                Map.of("storage", core.storage().type().name()));
                    });
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("status")
                .handler(ctx -> {
                    FPlayer actor = ctx.sender();
                    core.platform().scheduler().runAsync(() -> {
                        boolean dbOk = core.storage().testConnection();
                        boolean proxyActive = proxyRegistry != null && proxyRegistry.hasEnabledProxy();
                        sender.sendSystem(actor, SocialLocalization::statusFormat, Map.of(
                                "version", BuildVersion.VERSION,
                                "storage", core.storage().type().name(),
                                "db_ok", dbOk ? "OK" : "ERROR",
                                "proxy", proxyActive ? "ENABLED" : "LOCAL",
                                "parties", String.valueOf(core.parties().allParties().size()),
                                "channels", String.valueOf(core.channels().getAllChannels().size())
                        ));
                    });
                }));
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

    private void handleFriendList(FPlayer actor) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            Set<UUID> friendUuids = core.friends().getFriendUuids(actor.uuid());
            if (friendUuids.isEmpty()) {
                sender.sendSystem(actor, loc -> loc.friend().listEmpty(), Map.of());
                return;
            }
            List<String> onlineNames = new ArrayList<>();
            List<String> offlineNames = new ArrayList<>();
            for (UUID id : friendUuids) {
                FPlayer fp = fPlayerService.getFPlayer(id);
                boolean isOnline = !fp.isUnknown() && fp.isOnline() && canSee(actor, fp);
                String name = (!fp.isUnknown() && fp.name() != null) ? fp.name() : core.friends().resolveName(id);
                if (isOnline) {
                    onlineNames.add(name);
                } else {
                    offlineNames.add(name);
                }
            }
            onlineNames.sort(String.CASE_INSENSITIVE_ORDER);
            offlineNames.sort(String.CASE_INSENSITIVE_ORDER);

            sender.sendSystem(actor, loc -> loc.friend().listHeader(), Map.of(
                    "online", String.valueOf(onlineNames.size()),
                    "total", String.valueOf(friendUuids.size())
            ));
            for (String name : onlineNames) {
                sender.sendSystemLine(actor, loc -> loc.friend().listEntryOnline(), Map.of("name", name));
            }
            for (String name : offlineNames) {
                sender.sendSystemLine(actor, loc -> loc.friend().listEntryOffline(), Map.of("name", name));
            }
        });
    }

    private void handleFriendRequests(FPlayer actor) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            Collection<FriendRequest> incoming = core.friends().getIncomingRequests(actor.uuid());
            Collection<FriendRequest> outgoing = core.friends().getOutgoingRequests(actor.uuid());
            if (incoming.isEmpty() && outgoing.isEmpty()) {
                sender.sendSystem(actor, loc -> loc.friend().requestsEmpty(), Map.of());
                return;
            }
            if (!incoming.isEmpty()) {
                sender.sendSystem(actor, loc -> loc.friend().requestsIncomingHeader(),
                        Map.of("count", String.valueOf(incoming.size())));
                for (FriendRequest req : incoming) {
                    sender.sendSystemLine(actor, loc -> loc.friend().requestsIncomingEntry(),
                            Map.of("sender", req.senderName()));
                }
            }
            if (!outgoing.isEmpty()) {
                String outNames = outgoing.stream().map(FriendRequest::targetName).collect(Collectors.joining(", "));
                sender.sendSystem(actor, loc -> loc.friend().requestsOutgoingHeader(),
                        Map.of("count", String.valueOf(outgoing.size()), "list", outNames));
            }
        });
    }

    private void handleFriendToggle(FPlayer actor, String option) {
        if (actor.isConsole()) return;
        core.platform().scheduler().runAsync(() -> {
            SocialSettings current = core.friends().getSettings(actor.uuid(), actor.name());
            SocialSettings next;
            String label;
            if ("notify".equalsIgnoreCase(option)) {
                next = current.withFriendNotifyEnabled(!current.friendNotifyEnabled());
                label = "notify=" + next.friendNotifyEnabled();
            } else if ("party".equalsIgnoreCase(option)) {
                next = current.withPartyInvitesEnabled(!current.partyInvitesEnabled());
                label = "party_invites=" + next.partyInvitesEnabled();
            } else {
                next = current.withFriendRequestsEnabled(!current.friendRequestsEnabled());
                label = "friend_requests=" + next.friendRequestsEnabled();
            }
            core.friends().updateSettings(next);
            sender.sendSystem(actor, SocialLocalization::chatModeSet, Map.of("mode", label));
        });
    }

    private void handleFriendChat(FPlayer actor, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            core.platform().scheduler().runAsync(() -> {
                SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
                ChatMode next = s.chatMode() == ChatMode.FRIENDS ? ChatMode.DEFAULT : ChatMode.FRIENDS;
                core.friends().setChatMode(actor.uuid(), actor.name(), next, s.activeChannelName());
                sender.sendSystem(actor, SocialLocalization::chatModeSet, Map.of("mode", next.name()));
            });
            return;
        }
        chatDispatcher.sendFriendChat(actor, message);
    }

    // --- Party handlers ---

    private void handlePartyCreate(FPlayer actor, String name) {
        if (actor.isConsole()) return;
        var res = core.parties().createParty(actor.uuid(), actor.name(), name);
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
        var res = core.parties().invite(actor.uuid(), actor.name(), target.uuid(), target.name());
        switch (res.status()) {
            case SUCCESS -> {
                sender.sendSystem(actor, loc -> loc.party().invited(), Map.of("target", target.name()));
                sender.sendNotify(target, loc -> loc.party().inviteReceived(), Map.of("sender", actor.name()));
            }
            case TARGET_ALREADY_IN_PARTY -> sender.sendSystem(actor, loc -> loc.party().targetInParty(), Map.of("target", target.name()));
            case PARTY_FULL -> sender.sendSystem(actor, loc -> loc.party().partyFull(), Map.of());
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
            notifyParty(res.party(), loc -> loc.party().disbanded(), Map.of());
        } else if (res.status() == PartyService.Status.NOT_IN_PARTY) {
            sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
        } else {
            sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
        }
    }

    private void handlePartyList(FPlayer actor) {
        if (actor.isConsole()) return;
        Optional<Party> partyOpt = core.parties().getPartyOf(actor.uuid());
        if (partyOpt.isEmpty()) {
            sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            return;
        }
        Party p = partyOpt.get();
        int max = core.limitResolver().maxPartySize(p.leaderUuid(), core.featureConfig().maxPartySize());
        String maxLabel = max <= 0 ? "∞" : String.valueOf(max);
        sender.sendSystem(actor, loc -> loc.party().listHeader(), Map.of(
                "party", p.name() + (p.open() ? " (open)" : ""),
                "size", String.valueOf(p.size()),
                "max", maxLabel
        ));
        boolean viewerIsLeader = p.isLeader(actor.uuid());
        for (PartyMember member : p.memberList()) {
            Map<String, String> params = Map.of(
                    "name", member.name(),
                    "role", member.role().name()
            );
            if (viewerIsLeader && !member.uuid().equals(actor.uuid())) {
                if (member.role() == PartyRole.MODERATOR) {
                    sender.sendSystemLine(actor, loc -> loc.party().listEntryLeaderDemote(), params);
                } else {
                    sender.sendSystemLine(actor, loc -> loc.party().listEntryLeaderPromote(), params);
                }
            } else {
                sender.sendSystemLine(actor, loc -> loc.party().listEntry(), params);
            }
        }
    }

    private void handlePartyChat(FPlayer actor, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            core.platform().scheduler().runAsync(() -> {
                SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
                ChatMode next = s.chatMode() == ChatMode.PARTY ? ChatMode.DEFAULT : ChatMode.PARTY;
                core.friends().setChatMode(actor.uuid(), actor.name(), next, s.activeChannelName());
                sender.sendSystem(actor, SocialLocalization::chatModeSet, Map.of("mode", next.name()));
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
                    if (s.chatMode() == ChatMode.CHANNEL && name.equalsIgnoreCase(s.activeChannelName())) {
                        core.friends().setChatMode(actor.uuid(), actor.name(), ChatMode.DEFAULT, null);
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
        String ownerName = ch.member(ch.ownerUuid()).map(ChannelMember::name)
                .orElseGet(() -> core.friends().resolveName(ch.ownerUuid()));
        String visibility = (ch.isPublic() ? "PUBLIC" : "PRIVATE") + (ch.hasPassword() ? "+PASS" : "");
        String memberList = ch.members().values().stream()
                .map(m -> {
                    String suffix = m.role() == ChannelRole.OWNER ? " [O]"
                            : (m.role() == ChannelRole.MODERATOR ? " [M]" : "");
                    return m.name() + suffix + (m.muted() ? " (muted)" : "");
                })
                .collect(Collectors.joining(", "));
        sender.sendSystem(actor, loc -> loc.channel().infoFormat(), Map.of(
                "channel", ch.name(),
                "tag", ch.tag(),
                "owner", ownerName,
                "visibility", visibility,
                "size", String.valueOf(ch.members().size()),
                "members", memberList
        ));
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

    private void handleChannelList(FPlayer actor) {
        List<CustomChannel> list = core.channels().getPublicChannels();
        if (list.isEmpty()) {
            sender.sendSystem(actor, loc -> loc.channel().listEmpty(), Map.of());
            return;
        }
        sender.sendSystem(actor, loc -> loc.channel().listHeader(), Map.of(
                "count", String.valueOf(list.size())
        ));
        for (CustomChannel ch : list) {
            Map<String, String> params = Map.of(
                    "channel", ch.name(),
                    "tag", ch.tag(),
                    "size", String.valueOf(ch.members().size())
            );
            if (!actor.isConsole() && ch.isMember(actor.uuid())) {
                sender.sendSystemLine(actor, loc -> loc.channel().listEntryJoined(), params);
            } else if (ch.hasPassword()) {
                sender.sendSystemLine(actor, loc -> loc.channel().listEntryPassword(), params);
            } else {
                sender.sendSystemLine(actor, loc -> loc.channel().listEntryJoin(), params);
            }
        }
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
                core.friends().setChatMode(actor.uuid(), actor.name(), ChatMode.CHANNEL, ch.get().name());
                sender.sendSystem(actor, SocialLocalization::chatModeSet, Map.of("mode", "CHANNEL:" + ch.get().name()));
            });
            return;
        }
        chatDispatcher.sendChannelChat(actor, channelName, message);
    }

    private void handleQuickChannelChat(FPlayer actor, String message) {
        if (actor.isConsole()) return;
        SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
        if (message == null || message.isBlank()) {
            core.platform().scheduler().runAsync(() -> {
                ChatMode next = s.chatMode() == ChatMode.CHANNEL ? ChatMode.DEFAULT : ChatMode.CHANNEL;
                if (next == ChatMode.CHANNEL && s.activeChannelName() == null) {
                    sender.sendSystem(actor, loc -> loc.channel().listEmpty(), Map.of());
                    return;
                }
                core.friends().setChatMode(actor.uuid(), actor.name(), next, s.activeChannelName());
                sender.sendSystem(actor, SocialLocalization::chatModeSet, Map.of("mode", next.name()));
            });
            return;
        }
        if (s.activeChannelName() == null) {
            sender.sendSystem(actor, loc -> loc.channel().listEmpty(), Map.of());
            return;
        }
        chatDispatcher.sendChannelChat(actor, s.activeChannelName(), message);
    }

    // --- Helpers ---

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

    private static void register(CommandRegistry registry,
                                 Function<CommandManager<FPlayer>, Command.Builder<FPlayer>> builder) {
        registry.registerCommand(builder);
    }

    private static Command.Builder<FPlayer> base(CommandManager<FPlayer> manager, String root, String[] aliases, String permission) {
        return manager.commandBuilder(root, aliases).permission(permission);
    }
}
