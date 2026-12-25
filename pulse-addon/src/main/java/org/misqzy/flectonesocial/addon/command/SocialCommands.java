package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.Localization;
import net.flectone.pulse.file.FileFacade;
import net.flectone.pulse.library.cloud.cloud.Command;
import net.flectone.pulse.library.cloud.cloud.CommandManager;
import net.flectone.pulse.library.cloud.cloud.context.CommandContext;
import net.flectone.pulse.library.cloud.cloud.context.CommandInput;
import net.flectone.pulse.library.cloud.cloud.parser.ParserDescriptor;
import net.flectone.pulse.library.cloud.cloud.suggestion.BlockingSuggestionProvider;
import net.flectone.pulse.library.cloud.cloud.suggestion.Suggestion;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.parser.player.PlayerParser;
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
import java.util.function.Function;
import java.util.function.Predicate;

import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.lower;
import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.matches;
import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.prefixOf;

/**
 * Registers all FlectoneSocial commands through FlectonePulse's {@link CommandRegistry}.
 *
 * <p>FlectonePulse's {@code CommandRegistryImpl} allows exactly ONE {@code registerCommand}
 * registration per root command name (subsequent calls for the same root are ignored).
 * Therefore each root command registers:
 * <ul>
 *     <li>{@code action} via {@link SingleMessageParser} (ASCII subcommand names with Cloud suggestions)</li>
 *     <li>{@code args} via {@link MessageParser} ({@code greedyString} with explicit
 *         {@code .cloudSuggestions()} in {@code BrigadierCommandRegistry}), allowing unquoted
 *         Cyrillic/Unicode names, multi-word party names, and full multi-token tab-completion.</li>
 * </ul>
 * </p>
 *
 * <p>All suggestion providers read strictly from in-memory caches (zero SQL I/O on tab-complete).</p>
 */
public final class SocialCommands {

    static final List<String> FRIEND_ACTIONS = List.of(
            "add", "accept", "deny", "remove", "list", "requests", "toggle", "chat"
    );
    static final List<String> PARTY_ACTIONS = List.of(
            "create", "rename", "invite", "accept", "open", "join", "leave", "kick",
            "promote", "demote", "transfer", "disband", "list", "chat", "voice"
    );
    static final List<String> CHANNEL_ACTIONS = List.of(
            "create", "rename", "join", "leave", "delete", "invite", "kick", "mute",
            "promote", "demote", "transfer", "visibility", "password", "info", "list", "chat", "voice"
    );
    static final List<String> ADMIN_ACTIONS = List.of("reload", "status");

    private final SocialCommandSupport support;
    private final FriendCommandHandler friendHandler;
    private final PartyCommandHandler partyHandler;
    private final ChannelCommandHandler channelHandler;
    private final AdminCommandHandler adminHandler;
    private final FileFacade fileFacade;
    private final PlayerParser playerParser;
    private final ParserDescriptor<FPlayer, String> singleArg;
    private final ParserDescriptor<FPlayer, String> greedyArg;
    private final List<String> registeredRoots = new ArrayList<>();

    public SocialCommands(SocialCore core, PulseMessageSender sender, SocialChatDispatcher chatDispatcher,
                          FPlayerService fPlayerService, SocialService pulseSocialService,
                          ProxyRegistry proxyRegistry, PermissionChecker permissionChecker,
                          MessagePipeline pipeline, FileFacade fileFacade,
                          PlayerParser playerParser,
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
        this.fileFacade = fileFacade;
        this.playerParser = playerParser;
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
        String typePrompt = resolvePrompt(Localization.Command.Prompt::type, "type");
        String valuePrompt = resolvePrompt(Localization.Command.Prompt::value, "value");
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional(typePrompt, singleArg, actionSuggestions(FRIEND_ACTIONS, null))
                .optional(valuePrompt, greedyArg, friendArgsSuggestions(typePrompt))
                .handler(ctx -> {
                    String action = ctx.getOrDefault(typePrompt, "list");
                    String rawArgs = ctx.getOrDefault(valuePrompt, null);
                    if ("chat".equalsIgnoreCase(action)) {
                        friendHandler.dispatch(ctx.sender(), root, action, rawArgs, null);
                    } else {
                        ParsedArgs a = splitArgs(rawArgs);
                        friendHandler.dispatch(ctx.sender(), root, action, a.arg1, a.rest1);
                    }
                }));
    }

    private void registerPartyCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeParty().name();
        String typePrompt = resolvePrompt(Localization.Command.Prompt::type, "type");
        String valuePrompt = resolvePrompt(Localization.Command.Prompt::value, "value");
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional(typePrompt, singleArg, actionSuggestions(PARTY_ACTIONS, null))
                .optional(valuePrompt, greedyArg, partyArgsSuggestions(typePrompt))
                .handler(ctx -> {
                    String action = ctx.getOrDefault(typePrompt, "list");
                    String rawArgs = ctx.getOrDefault(valuePrompt, null);
                    if ("create".equalsIgnoreCase(action)
                            || "rename".equalsIgnoreCase(action)
                            || "chat".equalsIgnoreCase(action)) {
                        partyHandler.dispatch(ctx.sender(), root, action, rawArgs, null);
                    } else {
                        ParsedArgs a = splitArgs(rawArgs);
                        partyHandler.dispatch(ctx.sender(), root, action, a.arg1, a.rest1);
                    }
                }));
    }

    private void registerChannelCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeChannel().name();
        String typePrompt = resolvePrompt(Localization.Command.Prompt::type, "type");
        String valuePrompt = resolvePrompt(Localization.Command.Prompt::value, "value");
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional(typePrompt, singleArg, actionSuggestions(CHANNEL_ACTIONS, (actor, action) ->
                        !"create".equals(action)
                                || support.permissionChecker.check(actor, support.permissionConfig.get().safeChannelCreate())))
                .optional(valuePrompt, greedyArg, channelArgsSuggestions(typePrompt))
                .handler(ctx -> {
                    String action = ctx.getOrDefault(typePrompt, "list");
                    ParsedArgs a = splitArgs(ctx.getOrDefault(valuePrompt, null));
                    channelHandler.dispatch(ctx.sender(), root, action, a.arg1, a.arg2, a.rest2);
                }));
    }

    private void registerAdminCommands(CommandRegistry registry, List<String> aliases) {
        String root = aliases.getFirst();
        String[] extra = aliases.subList(1, aliases.size()).toArray(String[]::new);
        String perm = support.permissionConfig.get().safeAdmin().name();
        String typePrompt = resolvePrompt(Localization.Command.Prompt::type, "type");
        registeredRoots.add(root);

        register(registry, m -> base(m, root, extra, perm)
                .optional(typePrompt, singleArg, actionSuggestions(ADMIN_ACTIONS, null))
                .handler(ctx -> adminHandler.dispatch(ctx.sender(), root, ctx.getOrDefault(typePrompt, "status"))));
    }

    private String resolvePrompt(Function<Localization.Command.Prompt, String> selector, String fallback) {
        if (fileFacade != null && fileFacade.localization() != null
                && fileFacade.localization().command() != null
                && fileFacade.localization().command().prompt() != null) {
            String value = selector.apply(fileFacade.localization().command().prompt());
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return fallback;
    }

    // --- Context-Aware Cache-Only Cloud Suggestion Providers ---

    @FunctionalInterface
    private interface ActionVisibility {
        boolean isAllowed(FPlayer actor, String action);
    }

    private BlockingSuggestionProvider<FPlayer> actionSuggestions(List<String> actions, ActionVisibility filter) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            String prefix = prefixOf(input.lastRemainingToken());
            return actions.stream()
                    .filter(a -> filter == null || filter.isAllowed(actor, a))
                    .filter(a -> matches(a, prefix))
                    .map(Suggestion::suggestion)
                    .toList();
        };
    }

    private BlockingSuggestionProvider<FPlayer> friendArgsSuggestions(String typePrompt) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String remaining = input.remainingInput();
            if (remaining.indexOf(' ') >= 0) return List.of();
            String action = lower(ctx.getOrDefault(typePrompt, ""));
            String prefix = prefixOf(remaining);
            List<String> values = switch (action) {
                case "add" -> listOnlinePlayers(ctx, input, actor, prefix);
                case "accept", "deny" -> listIncomingRequestSenders(actor, prefix);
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

    private BlockingSuggestionProvider<FPlayer> partyArgsSuggestions(String typePrompt) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String remaining = input.remainingInput();
            if (remaining.indexOf(' ') >= 0) return List.of();
            String action = lower(ctx.getOrDefault(typePrompt, ""));
            String prefix = prefixOf(remaining);
            List<String> values = switch (action) {
                case "invite" -> listOnlinePlayers(ctx, input, actor, prefix);
                case "accept" -> listPartyInviters(actor, prefix);
                case "join" -> listOpenPartyLeaders(actor, prefix);
                case "kick", "transfer" -> listPartyMembers(actor, prefix, m -> true);
                case "promote" -> listPartyMembers(actor, prefix, m -> m.role() == PartyRole.MEMBER);
                case "demote" -> listPartyMembers(actor, prefix, m -> m.role() == PartyRole.MODERATOR);
                case "list" -> support.core.parties().getPartyOf(actor.uuid())
                        .map(p -> pageSuggestions(p.size(), support.commandConfig.get().safeParty().safePerPage(), prefix))
                        .orElse(List.of());
                default -> List.of();
            };
            return toSuggestions(values);
        };
    }

    private BlockingSuggestionProvider<FPlayer> channelArgsSuggestions(String typePrompt) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String action = lower(ctx.getOrDefault(typePrompt, ""));
            String remaining = input.remainingInput();
            int firstSpace = remaining.indexOf(' ');

            // Token 1 (channel name or page number)
            if (firstSpace < 0) {
                String prefix = prefixOf(remaining);
                List<String> values = switch (action) {
                    case "join" -> listJoinableChannels(actor, prefix);
                    case "leave", "chat", "voice" -> listJoinedChannels(actor, prefix);
                    case "info" -> listInfoChannels(actor, prefix);
                    case "delete", "rename", "invite", "kick", "mute", "promote", "demote", "transfer", "visibility", "password" ->
                            listModeratedChannels(actor, prefix);
                    case "list" -> pageSuggestions(support.core.channels().getPublicChannels().size(),
                            support.commandConfig.get().safeChannel().safePerPage(), prefix);
                    default -> List.of();
                };
                return toSuggestions(values);
            }

            // Token 2 (target player for 2-arg channel commands, prefix-preserving for Brigadier greedyString)
            String channelName = remaining.substring(0, firstSpace);
            String afterFirst = remaining.substring(firstSpace + 1);
            if (afterFirst.indexOf(' ') >= 0) return List.of();
            String prefix = prefixOf(afterFirst);
            String head = channelName + " ";

            List<String> secondValues = switch (action) {
                case "invite" -> listOnlinePlayers(ctx, input, actor, prefix);
                case "kick", "mute", "transfer" -> listChannelMembers(actor, channelName, prefix, m -> true);
                case "promote" -> listChannelMembers(actor, channelName, prefix, m -> m.role() == ChannelRole.MEMBER);
                case "demote" -> listChannelMembers(actor, channelName, prefix, m -> m.role() == ChannelRole.MODERATOR);
                default -> List.of();
            };
            return secondValues.stream()
                    .map(candidate -> Suggestion.suggestion(head + candidate))
                    .toList();
        };
    }

    // --- Cache-Only Suggestion Sources ---

    private List<String> listOnlinePlayers(CommandContext<FPlayer> ctx, CommandInput input,
                                           FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        if (playerParser != null) {
            for (String name : playerParser.stringSuggestions(ctx, input)) {
                if (name == null || name.isBlank() || name.equalsIgnoreCase(actor.name())) continue;
                if (matches(name, prefix)) out.add(name);
            }
            return out;
        }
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

    private record ParsedArgs(String arg1, String arg2, String rest1, String rest2) {}

    private static ParsedArgs splitArgs(String raw) {
        if (raw == null || raw.isBlank()) return new ParsedArgs(null, null, null, null);
        String trimmed = raw.trim();
        int sp1 = trimmed.indexOf(' ');
        if (sp1 < 0) return new ParsedArgs(trimmed, null, null, null);
        String arg1 = trimmed.substring(0, sp1);
        String tail1 = trimmed.substring(sp1 + 1).trim();
        if (tail1.isEmpty()) return new ParsedArgs(arg1, null, null, null);
        int sp2 = tail1.indexOf(' ');
        if (sp2 < 0) return new ParsedArgs(arg1, tail1, tail1, null);
        String arg2 = tail1.substring(0, sp2);
        String tail2 = tail1.substring(sp2 + 1).trim();
        return new ParsedArgs(arg1, arg2, tail1, tail2.isEmpty() ? null : tail2);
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
