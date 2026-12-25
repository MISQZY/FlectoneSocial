package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.Localization;
import net.flectone.pulse.file.FileFacade;
import net.flectone.pulse.library.cloud.cloud.Command;
import net.flectone.pulse.library.cloud.cloud.CommandManager;
import net.flectone.pulse.library.cloud.cloud.parser.ParserDescriptor;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.parser.player.PlayerParser;
import net.flectone.pulse.parser.string.MessageParser;
import net.flectone.pulse.parser.string.SingleMessageParser;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.registry.CommandRegistry;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.bridge.NetworkPresenceCache;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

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
 */
public final class SocialCommands {

    static final List<String> FRIEND_ACTIONS = List.of(
            "add", "accept", "deny", "cancel", "remove", "list", "requests", "toggle", "chat"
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
    private final SocialSuggestionProvider suggestions;
    private final FriendCommandHandler friendHandler;
    private final PartyCommandHandler partyHandler;
    private final ChannelCommandHandler channelHandler;
    private final AdminCommandHandler adminHandler;
    private final FileFacade fileFacade;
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
        this(core, sender, chatDispatcher, fPlayerService, pulseSocialService, proxyRegistry,
                permissionChecker, pipeline, fileFacade, playerParser, singleMessageParser, messageParser,
                addonConfig, commandConfig, permissionConfig, null, reloadAction);
    }

    public SocialCommands(SocialCore core, PulseMessageSender sender, SocialChatDispatcher chatDispatcher,
                          FPlayerService fPlayerService, SocialService pulseSocialService,
                          ProxyRegistry proxyRegistry, PermissionChecker permissionChecker,
                          MessagePipeline pipeline, FileFacade fileFacade,
                          PlayerParser playerParser,
                          SingleMessageParser singleMessageParser, MessageParser messageParser,
                          AddonConfig<SocialAddonConfig> addonConfig,
                          AddonConfig<SocialCommandConfig> commandConfig,
                          AddonConfig<SocialPermissionConfig> permissionConfig,
                          NetworkPresenceCache presenceCache,
                          Runnable reloadAction) {
        this.support = new SocialCommandSupport(
                core, sender, chatDispatcher, fPlayerService, pulseSocialService,
                proxyRegistry, permissionChecker, pipeline, addonConfig, commandConfig, permissionConfig, presenceCache);
        this.suggestions = new SocialSuggestionProvider(this.support, playerParser);
        this.friendHandler = new FriendCommandHandler(this.support);
        this.partyHandler = new PartyCommandHandler(this.support);
        this.channelHandler = new ChannelCommandHandler(this.support);
        this.adminHandler = new AdminCommandHandler(this.support, reloadAction);
        this.fileFacade = fileFacade;
        this.singleArg = ParserDescriptor.of(singleMessageParser, String.class);
        this.greedyArg = ParserDescriptor.of(messageParser, String.class);
    }

    public void registerAll(CommandRegistry registry) {
        registeredRoots.clear();
        SocialCommandConfig cfg = support.commandConfig.get();
        if (!cfg.enable()) return;

        String typePrompt = resolvePrompt(Localization.Command.Prompt::type, "type");
        String valuePrompt = resolvePrompt(Localization.Command.Prompt::value, "value");

        registerFriendCommands(registry, cfg.safeFriendAliases(), typePrompt, valuePrompt);
        registerPartyCommands(registry, cfg.safePartyAliases(), typePrompt, valuePrompt);
        registerChannelCommands(registry, cfg.safeChannelAliases(), typePrompt, valuePrompt);
        registerAdminCommands(registry, cfg.safeAdminAliases(), typePrompt);
    }

    public void unregisterAll(CommandRegistry registry) {
        for (String root : registeredRoots) {
            registry.unregisterCommand(root);
        }
        registeredRoots.clear();
    }

    private void registerFriendCommands(CommandRegistry registry, List<String> aliases,
                                        String typePrompt, String valuePrompt) {
        String root = trackRoot(aliases);
        String perm = support.permissionConfig.get().safeFriend().name();
        register(registry, m -> base(m, root, extraAliases(aliases), perm)
                .optional(typePrompt, singleArg, suggestions.actionSuggestions(FRIEND_ACTIONS, null))
                .optional(valuePrompt, greedyArg, suggestions.friendArgs(typePrompt))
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

    private void registerPartyCommands(CommandRegistry registry, List<String> aliases,
                                       String typePrompt, String valuePrompt) {
        String root = trackRoot(aliases);
        String perm = support.permissionConfig.get().safeParty().name();
        register(registry, m -> base(m, root, extraAliases(aliases), perm)
                .optional(typePrompt, singleArg, suggestions.actionSuggestions(PARTY_ACTIONS, null))
                .optional(valuePrompt, greedyArg, suggestions.partyArgs(typePrompt))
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

    private void registerChannelCommands(CommandRegistry registry, List<String> aliases,
                                         String typePrompt, String valuePrompt) {
        String root = trackRoot(aliases);
        String perm = support.permissionConfig.get().safeChannel().name();
        register(registry, m -> base(m, root, extraAliases(aliases), perm)
                .optional(typePrompt, singleArg, suggestions.actionSuggestions(CHANNEL_ACTIONS, (actor, action) ->
                        !"create".equals(action)
                                || support.permissionChecker.check(actor, support.permissionConfig.get().safeChannelCreate())))
                .optional(valuePrompt, greedyArg, suggestions.channelArgs(typePrompt))
                .handler(ctx -> {
                    String action = ctx.getOrDefault(typePrompt, "list");
                    ParsedArgs a = splitArgs(ctx.getOrDefault(valuePrompt, null));
                    channelHandler.dispatch(ctx.sender(), root, action, a.arg1, a.arg2, a.rest2);
                }));
    }

    private void registerAdminCommands(CommandRegistry registry, List<String> aliases, String typePrompt) {
        String root = trackRoot(aliases);
        String perm = support.permissionConfig.get().safeAdmin().name();
        register(registry, m -> base(m, root, extraAliases(aliases), perm)
                .optional(typePrompt, singleArg, suggestions.actionSuggestions(ADMIN_ACTIONS, null))
                .handler(ctx -> adminHandler.dispatch(ctx.sender(), root, ctx.getOrDefault(typePrompt, "status"))));
    }

    private String trackRoot(List<String> aliases) {
        String root = aliases.getFirst();
        registeredRoots.add(root);
        return root;
    }

    private static String[] extraAliases(List<String> aliases) {
        return aliases.subList(1, aliases.size()).toArray(String[]::new);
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

    private static void register(CommandRegistry registry,
                                 Function<CommandManager<FPlayer>, Command.Builder<FPlayer>> builder) {
        registry.registerCommand(builder);
    }

    private static Command.Builder<FPlayer> base(CommandManager<FPlayer> manager, String root, String[] aliases, String permission) {
        return manager.commandBuilder(root, aliases).permission(permission);
    }
}
