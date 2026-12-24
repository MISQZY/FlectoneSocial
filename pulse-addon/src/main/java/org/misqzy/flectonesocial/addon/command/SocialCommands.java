package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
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
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelInvite;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyInvite;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.matches;
import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.prefixOf;

/**
 * Registers all FlectoneSocial commands as structured Cloud literal subcommands through
 * FlectonePulse's {@link CommandRegistry}.
 *
 * <p>All string arguments use FlectonePulse's {@link MessageParser} ({@code greedyString} with
 * explicit {@code .cloudSuggestions()} in {@code BrigadierCommandRegistry}), which:</p>
 * <ul>
 *     <li>Accepts full Unicode &amp; Cyrillic unquoted (unlike Brigadier {@code word()} which is ASCII-only)</li>
 *     <li>Shows every literal subcommand and optional parameter directly in Brigadier's command tree</li>
 *     <li>Enables server-side dynamic Cloud tab-completion on Paper/Purpur as well as all other platforms</li>
 * </ul>
 *
 * <p>All suggestion providers read strictly from in-memory caches (zero SQL I/O on tab-complete).</p>
 */
public final class SocialCommands {

    private final SocialCommandSupport support;
    private final FriendCommandHandler friendHandler;
    private final PartyCommandHandler partyHandler;
    private final ChannelCommandHandler channelHandler;
    private final AdminCommandHandler adminHandler;
    private final ParserDescriptor<FPlayer, String> greedyArg;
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
        this.support = new SocialCommandSupport(
                core, sender, chatDispatcher, fPlayerService, pulseSocialService,
                proxyRegistry, permissionChecker, pipeline, addonConfig, commandConfig, permissionConfig);
        this.friendHandler = new FriendCommandHandler(this.support);
        this.partyHandler = new PartyCommandHandler(this.support);
        this.channelHandler = new ChannelCommandHandler(this.support);
        this.adminHandler = new AdminCommandHandler(this.support, reloadAction);
        this.greedyArg = ParserDescriptor.of(messageParser, String.class);
    }

    public void registerAll(CommandRegistry registry) {
        registeredRoots.clear();
        SocialCommandConfig cfg = support.commandConfig.get();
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

    // --- /friend ---

    private void registerFriendCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeFriend().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "list", null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("add")
                .optional("player", greedyArg, singleTokenSuggestions(this::listOnlinePlayers))
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "add", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("accept")
                .optional("player", greedyArg, singleTokenSuggestions(this::listIncomingRequestSenders))
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "accept", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("deny")
                .optional("player", greedyArg, singleTokenSuggestions(this::listIncomingRequestSenders))
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "deny", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("remove")
                .optional("player", greedyArg, singleTokenSuggestions(this::listFriendNames))
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "remove", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("list")
                .optional("page", greedyArg, singleTokenSuggestions((actor, prefix) -> pageSuggestions(
                        support.core.friends().getCachedFriendUuids(actor.uuid()).size(),
                        support.commandConfig.get().safeFriend().safePerPage(), prefix)))
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "list", firstToken(ctx, "page"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("requests")
                .optional("page", greedyArg, singleTokenSuggestions((actor, prefix) -> {
                    int total = support.core.friends().getCachedIncomingRequests(actor.uuid()).size()
                            + support.core.friends().getCachedOutgoingRequests(actor.uuid()).size();
                    return pageSuggestions(total, support.commandConfig.get().safeFriend().safePerPage(), prefix);
                }))
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "requests", firstToken(ctx, "page"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("toggle")
                .optional("setting", greedyArg, singleTokenSuggestions((actor, prefix) ->
                        List.of("requests", "notify", "party").stream().filter(o -> matches(o, prefix)).toList()))
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "toggle", firstToken(ctx, "setting"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("chat")
                .optional("message", greedyArg)
                .handler(ctx -> friendHandler.dispatch(ctx.sender(), root, "chat", ctx.getOrDefault("message", null), null)));
    }

    // --- /party ---

    private void registerPartyCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeParty().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "list", null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("create")
                .optional("name", greedyArg)
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "create", ctx.getOrDefault("name", null), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("invite")
                .optional("player", greedyArg, singleTokenSuggestions(this::listOnlinePlayers))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "invite", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("accept")
                .optional("sender", greedyArg, singleTokenSuggestions(this::listPartyInviters))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "accept", firstToken(ctx, "sender"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("open")
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "open", null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("join")
                .optional("leader", greedyArg, singleTokenSuggestions(this::listOpenPartyLeaders))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "join", firstToken(ctx, "leader"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("leave")
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "leave", null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("kick")
                .optional("player", greedyArg, singleTokenSuggestions((a, p) -> listPartyMembers(a, p, m2 -> true)))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "kick", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("promote")
                .optional("player", greedyArg, singleTokenSuggestions((a, p) -> listPartyMembers(a, p, m2 -> m2.role() == PartyRole.MEMBER)))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "promote", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("demote")
                .optional("player", greedyArg, singleTokenSuggestions((a, p) -> listPartyMembers(a, p, m2 -> m2.role() == PartyRole.MODERATOR)))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "demote", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("transfer")
                .optional("player", greedyArg, singleTokenSuggestions((a, p) -> listPartyMembers(a, p, m2 -> true)))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "transfer", firstToken(ctx, "player"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("disband")
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "disband", null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("list")
                .optional("page", greedyArg, singleTokenSuggestions((actor, prefix) -> support.core.parties().getPartyOf(actor.uuid())
                        .map(p -> pageSuggestions(p.size(), support.commandConfig.get().safeParty().safePerPage(), prefix))
                        .orElse(List.of())))
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "list", firstToken(ctx, "page"), null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("chat")
                .optional("message", greedyArg)
                .handler(ctx -> partyHandler.dispatch(ctx.sender(), root, "chat", ctx.getOrDefault("message", null), null)));
    }

    // --- /channel ---

    private void registerChannelCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeChannel().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .handler(ctx -> channelHandler.dispatch(ctx.sender(), root, "list", null, null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("create")
                .optional("name [tag] [password]", greedyArg)
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("name [tag] [password]", null));
                    channelHandler.dispatch(ctx.sender(), root, "create", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("join")
                .optional("channel [password]", greedyArg, firstTokenSuggestions(this::listJoinableChannels))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel [password]", null));
                    channelHandler.dispatch(ctx.sender(), root, "join", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("leave")
                .optional("channel", greedyArg, singleTokenSuggestions(this::listJoinedChannels))
                .handler(ctx -> channelHandler.dispatch(ctx.sender(), root, "leave", firstToken(ctx, "channel"), null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("delete")
                .optional("channel", greedyArg, singleTokenSuggestions(this::listModeratedChannels))
                .handler(ctx -> channelHandler.dispatch(ctx.sender(), root, "delete", firstToken(ctx, "channel"), null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("invite")
                .optional("channel player", greedyArg, twoTokenSuggestions(
                        this::listModeratedChannels,
                        (actor, ch, prefix) -> listOnlinePlayers(actor, prefix)))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel player", null));
                    channelHandler.dispatch(ctx.sender(), root, "invite", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("kick")
                .optional("channel player", greedyArg, twoTokenSuggestions(
                        this::listModeratedChannels,
                        (actor, ch, prefix) -> listChannelMembers(actor, ch, prefix, m2 -> true)))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel player", null));
                    channelHandler.dispatch(ctx.sender(), root, "kick", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("mute")
                .optional("channel player", greedyArg, twoTokenSuggestions(
                        this::listModeratedChannels,
                        (actor, ch, prefix) -> listChannelMembers(actor, ch, prefix, m2 -> true)))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel player", null));
                    channelHandler.dispatch(ctx.sender(), root, "mute", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("promote")
                .optional("channel player", greedyArg, twoTokenSuggestions(
                        this::listModeratedChannels,
                        (actor, ch, prefix) -> listChannelMembers(actor, ch, prefix, m2 -> m2.role() == ChannelRole.MEMBER)))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel player", null));
                    channelHandler.dispatch(ctx.sender(), root, "promote", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("demote")
                .optional("channel player", greedyArg, twoTokenSuggestions(
                        this::listModeratedChannels,
                        (actor, ch, prefix) -> listChannelMembers(actor, ch, prefix, m2 -> m2.role() == ChannelRole.MODERATOR)))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel player", null));
                    channelHandler.dispatch(ctx.sender(), root, "demote", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("transfer")
                .optional("channel player", greedyArg, twoTokenSuggestions(
                        this::listModeratedChannels,
                        (actor, ch, prefix) -> listChannelMembers(actor, ch, prefix, m2 -> true)))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel player", null));
                    channelHandler.dispatch(ctx.sender(), root, "transfer", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("visibility")
                .optional("channel", greedyArg, singleTokenSuggestions(this::listModeratedChannels))
                .handler(ctx -> channelHandler.dispatch(ctx.sender(), root, "visibility", firstToken(ctx, "channel"), null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("password")
                .optional("channel [password]", greedyArg, firstTokenSuggestions(this::listModeratedChannels))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel [password]", null));
                    channelHandler.dispatch(ctx.sender(), root, "password", a.arg1, a.arg2, a.rest);
                }));

        register(registry, m -> base(m, root, extra, perm)
                .literal("info")
                .optional("channel", greedyArg, singleTokenSuggestions(this::listInfoChannels))
                .handler(ctx -> channelHandler.dispatch(ctx.sender(), root, "info", firstToken(ctx, "channel"), null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("list")
                .optional("page", greedyArg, singleTokenSuggestions((actor, prefix) -> pageSuggestions(
                        support.core.channels().getPublicChannels().size(),
                        support.commandConfig.get().safeChannel().safePerPage(), prefix)))
                .handler(ctx -> channelHandler.dispatch(ctx.sender(), root, "list", firstToken(ctx, "page"), null, null)));

        register(registry, m -> base(m, root, extra, perm)
                .literal("chat")
                .optional("channel [message]", greedyArg, firstTokenSuggestions(this::listJoinedChannels))
                .handler(ctx -> {
                    ParsedArgs a = splitArgs(ctx.getOrDefault("channel [message]", null));
                    channelHandler.dispatch(ctx.sender(), root, "chat", a.arg1, a.arg2, a.rest);
                }));
    }

    // --- /flectonesocial ---

    private void registerAdminCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeAdmin().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .handler(ctx -> adminHandler.dispatch(ctx.sender(), root, "status")));

        register(registry, m -> base(m, root, extra, perm)
                .literal("reload")
                .handler(ctx -> adminHandler.dispatch(ctx.sender(), root, "reload")));

        register(registry, m -> base(m, root, extra, perm)
                .literal("status")
                .handler(ctx -> adminHandler.dispatch(ctx.sender(), root, "status")));
    }

    // --- Greedy Token-Aware Cache-Only Cloud Suggestion Providers ---

    private BlockingSuggestionProvider<FPlayer> singleTokenSuggestions(
            BiFunction<FPlayer, String, List<String>> provider) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String remaining = input.remainingInput();
            if (remaining.indexOf(' ') >= 0) return List.of();
            return toSuggestions(provider.apply(actor, prefixOf(remaining)));
        };
    }

    private BlockingSuggestionProvider<FPlayer> firstTokenSuggestions(
            BiFunction<FPlayer, String, List<String>> provider) {
        return singleTokenSuggestions(provider);
    }

    @FunctionalInterface
    private interface SecondTokenProvider {
        List<String> suggest(FPlayer actor, String firstToken, String prefix);
    }

    private BlockingSuggestionProvider<FPlayer> twoTokenSuggestions(
            BiFunction<FPlayer, String, List<String>> firstProvider,
            SecondTokenProvider secondProvider) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String remaining = input.remainingInput();
            int firstSpace = remaining.indexOf(' ');
            if (firstSpace < 0) {
                return toSuggestions(firstProvider.apply(actor, prefixOf(remaining)));
            }
            String firstToken = remaining.substring(0, firstSpace);
            String afterFirst = remaining.substring(firstSpace + 1);
            // Only suggest the second token (do not interfere if a third token is being typed)
            if (afterFirst.indexOf(' ') >= 0) return List.of();
            String prefix = prefixOf(afterFirst);
            String head = firstToken + " ";
            return secondProvider.suggest(actor, firstToken, prefix).stream()
                    .map(candidate -> Suggestion.suggestion(head + candidate))
                    .toList();
        };
    }

    // --- Cache-Only Suggestion Sources ---

    private List<String> listOnlinePlayers(FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        for (FPlayer fp : support.fPlayerService.getOnlineFPlayers()) {
            if (fp.isUnknown() || fp.isConsole() || fp.uuid().equals(actor.uuid())) continue;
            if (!support.canSee(actor, fp)) continue;
            String name = fp.name();
            if (name != null && matches(name, prefix)) out.add(name);
        }
        return out;
    }

    private List<String> listIncomingRequestSenders(FPlayer actor, String prefix) {
        return support.core.friends().getCachedIncomingRequests(actor.uuid()).stream()
                .map(FriendRequest::senderName)
                .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                .toList();
    }

    private List<String> listFriendNames(FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        for (UUID friendId : support.core.friends().getCachedFriendUuids(actor.uuid())) {
            FPlayer fp = support.fPlayerService.getFPlayer(friendId);
            String name = (!fp.isUnknown() && fp.name() != null)
                    ? fp.name()
                    : support.core.friends().resolveCachedName(friendId);
            if (matches(name, prefix)) out.add(name);
        }
        return out;
    }

    private List<String> listPartyInviters(FPlayer actor, String prefix) {
        return support.core.parties().getInvitesFor(actor.uuid()).stream()
                .map(PartyInvite::inviterName)
                .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                .toList();
    }

    private List<String> listOpenPartyLeaders(FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        for (Party party : support.core.parties().getOpenParties()) {
            if (party.isMember(actor.uuid())) continue;
            String leaderName = party.leader().map(PartyMember::name).orElse(null);
            if (leaderName != null && !leaderName.isBlank() && matches(leaderName, prefix)) {
                out.add(leaderName);
            }
        }
        return out;
    }

    private List<String> listPartyMembers(FPlayer actor, String prefix, Predicate<PartyMember> filter) {
        return support.core.parties().getPartyOf(actor.uuid())
                .map(party -> party.memberList().stream()
                        .filter(m -> !m.uuid().equals(actor.uuid()) && filter.test(m))
                        .map(PartyMember::name)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList())
                .orElse(List.of());
    }

    private List<String> listJoinableChannels(FPlayer actor, String prefix) {
        Set<String> names = new LinkedHashSet<>();
        for (CustomChannel ch : support.core.channels().getPublicChannels()) {
            if (!ch.isMember(actor.uuid()) && matches(ch.name(), prefix)) {
                names.add(ch.name());
            }
        }
        for (ChannelInvite inv : support.core.channels().getInvitesFor(actor.uuid())) {
            if (matches(inv.channelName(), prefix)) {
                names.add(inv.channelName());
            }
        }
        return List.copyOf(names);
    }

    private List<String> listJoinedChannels(FPlayer actor, String prefix) {
        return support.core.channels().getChannelsOf(actor.uuid()).stream()
                .map(CustomChannel::name)
                .filter(n -> matches(n, prefix))
                .toList();
    }

    private List<String> listInfoChannels(FPlayer actor, String prefix) {
        Set<String> names = new LinkedHashSet<>();
        for (CustomChannel ch : support.core.channels().getChannelsOf(actor.uuid())) {
            if (matches(ch.name(), prefix)) names.add(ch.name());
        }
        for (CustomChannel ch : support.core.channels().getPublicChannels()) {
            if (matches(ch.name(), prefix)) names.add(ch.name());
        }
        return List.copyOf(names);
    }

    private List<String> listModeratedChannels(FPlayer actor, String prefix) {
        boolean isAdmin = support.permissionChecker.check(actor, support.permissionConfig.get().safeAdmin());
        Collection<CustomChannel> source = isAdmin
                ? support.core.channels().getAllChannels()
                : support.core.channels().getModeratedChannelsOf(actor.uuid());
        return source.stream()
                .map(CustomChannel::name)
                .filter(name -> matches(name, prefix))
                .toList();
    }

    private List<String> listChannelMembers(FPlayer actor, String channelName, String prefix,
                                            Predicate<ChannelMember> filter) {
        if (channelName == null || channelName.isBlank()) return List.of();
        return support.core.channels().getChannel(channelName)
                .map(ch -> ch.members().values().stream()
                        .filter(m -> !m.uuid().equals(actor.uuid()) && filter.test(m))
                        .map(ChannelMember::name)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList())
                .orElse(List.of());
    }

    // --- Helpers ---

    private record ParsedArgs(String arg1, String arg2, String rest) {}

    private static ParsedArgs splitArgs(String raw) {
        if (raw == null || raw.isBlank()) return new ParsedArgs(null, null, null);
        String trimmed = raw.trim();
        int sp1 = trimmed.indexOf(' ');
        if (sp1 < 0) return new ParsedArgs(trimmed, null, null);
        String arg1 = trimmed.substring(0, sp1);
        String tail1 = trimmed.substring(sp1 + 1).trim();
        if (tail1.isEmpty()) return new ParsedArgs(arg1, null, null);
        int sp2 = tail1.indexOf(' ');
        if (sp2 < 0) return new ParsedArgs(arg1, tail1, null);
        String arg2 = tail1.substring(0, sp2);
        String rest = tail1.substring(sp2 + 1).trim();
        return new ParsedArgs(arg1, arg2, rest.isEmpty() ? null : rest);
    }

    private static String firstToken(net.flectone.pulse.library.cloud.cloud.context.CommandContext<FPlayer> ctx, String key) {
        return SocialCommandSupport.firstToken(ctx.getOrDefault(key, null));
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

    private static void register(CommandRegistry registry,
                                 Function<CommandManager<FPlayer>, Command.Builder<FPlayer>> builder) {
        registry.registerCommand(builder);
    }

    private static Command.Builder<FPlayer> base(CommandManager<FPlayer> manager, String root, String[] aliases, String permission) {
        return manager.commandBuilder(root, aliases).permission(permission);
    }
}
