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
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyInvite;
import org.misqzy.flectonesocial.common.domain.PartyMember;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.lower;
import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.matches;
import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.prefixOf;

/**
 * Registers all FlectoneSocial commands through FlectonePulse's {@link CommandRegistry}
 * using FlectonePulse's own {@link SingleMessageParser} and {@link MessageParser} so Cloud
 * Brigadier enables server-side tab-completion ({@code .cloudSuggestions()}) on Paper/Purpur
 * as well as all other supported platforms.
 *
 * <p>All suggestion providers read strictly from in-memory caches (zero SQL I/O on tab-complete).</p>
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

    private final SocialCommandSupport support;
    private final FriendCommandHandler friendHandler;
    private final PartyCommandHandler partyHandler;
    private final ChannelCommandHandler channelHandler;
    private final AdminCommandHandler adminHandler;
    private final ParserDescriptor<FPlayer, String> singleArg;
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
        this.singleArg = ParserDescriptor.of(singleMessageParser, String.class);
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

    private void registerFriendCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeFriend().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(FRIEND_ACTIONS))
                .optional("target", singleArg, friendArg1Suggestions())
                .optional("message", greedyArg)
                .handler(ctx -> friendHandler.dispatch(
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
        String perm = support.permissionConfig.get().safeParty().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(PARTY_ACTIONS))
                .optional("target", singleArg, partyArg1Suggestions())
                .optional("message", greedyArg)
                .handler(ctx -> partyHandler.dispatch(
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
        String perm = support.permissionConfig.get().safeChannel().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(CHANNEL_ACTIONS))
                .optional("channel", singleArg, channelArg1Suggestions())
                .optional("value", singleArg, channelArg2Suggestions())
                .optional("rest", greedyArg)
                .handler(ctx -> channelHandler.dispatch(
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
        String perm = support.permissionConfig.get().safeAdmin().name();
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional("action", singleArg, actionSuggestions(ADMIN_ACTIONS))
                .handler(ctx -> adminHandler.dispatch(ctx.sender(), root, ctx.getOrDefault("action", "status"))));
    }

    // --- Context-Aware Cache-Only Cloud Suggestion Providers ---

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
                case "accept", "deny" -> support.core.friends().getCachedIncomingRequests(actor.uuid()).stream()
                        .map(FriendRequest::senderName)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList();
                case "remove" -> listFriendNames(actor, prefix);
                case "toggle" -> List.of("requests", "notify", "party").stream()
                        .filter(o -> matches(o, prefix)).toList();
                case "list" -> pageSuggestions(support.core.friends().getCachedFriendUuids(actor.uuid()).size(),
                        support.commandConfig.get().safeFriend().safePerPage(), prefix);
                case "requests" -> {
                    int total = support.core.friends().getCachedIncomingRequests(actor.uuid()).size()
                            + support.core.friends().getCachedOutgoingRequests(actor.uuid()).size();
                    yield pageSuggestions(total, support.commandConfig.get().safeFriend().safePerPage(), prefix);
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
                case "accept" -> support.core.parties().getInvitesFor(actor.uuid()).stream()
                        .map(PartyInvite::inviterName)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList();
                case "join" -> listOpenPartyLeaders(actor, prefix);
                case "kick", "promote", "demote", "transfer" -> listPartyMembers(actor, prefix);
                case "list" -> support.core.parties().getPartyOf(actor.uuid())
                        .map(p -> pageSuggestions(p.size(), support.commandConfig.get().safeParty().safePerPage(), prefix))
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
                case "leave", "chat", "info" -> support.core.channels().getChannelsOf(actor.uuid()).stream()
                        .map(CustomChannel::name).filter(n -> matches(n, prefix)).toList();
                case "delete", "invite", "kick", "mute", "promote", "demote", "transfer", "visibility", "password" ->
                        listModeratedChannels(actor, prefix);
                case "list" -> pageSuggestions(support.core.channels().getPublicChannels().size(),
                        support.commandConfig.get().safeChannel().safePerPage(), prefix);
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
                    yield support.core.channels().getChannel(channelName)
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
        for (FPlayer fp : support.fPlayerService.getOnlineFPlayers()) {
            if (fp.isUnknown() || fp.isConsole() || fp.uuid().equals(actor.uuid())) continue;
            if (!support.canSee(actor, fp)) continue;
            String name = fp.name();
            if (name != null && matches(name, prefix)) out.add(name);
        }
        return out;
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

    private List<String> listPartyMembers(FPlayer actor, String prefix) {
        return support.core.parties().getPartyOf(actor.uuid())
                .map(party -> party.memberList().stream()
                        .filter(m -> !m.uuid().equals(actor.uuid()))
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
