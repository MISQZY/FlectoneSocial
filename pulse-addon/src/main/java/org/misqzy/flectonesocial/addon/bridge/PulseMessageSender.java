package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.config.Message;
import net.flectone.pulse.config.Permission;
import net.flectone.pulse.constant.MessageFlag;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.dispatcher.MessageDispatcher;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.EventMetadata;
import net.flectone.pulse.model.event.message.context.MessageContext;
import net.flectone.pulse.model.value.Destination;
import net.flectone.pulse.model.value.Pair;
import net.flectone.pulse.model.value.Range;
import net.flectone.pulse.model.value.Sound;
import net.flectone.pulse.module.message.chat.ChatModule;
import net.flectone.pulse.module.message.chat.model.Chat;
import net.flectone.pulse.pipeline.MessagePipeline;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends localized system notifications, paginated FlectonePulse-style lists, and social chat
 * messages through FlectonePulse's {@link MessageDispatcher} under {@link ModuleName#ADDON}.
 */
public final class PulseMessageSender {

    private static final Pattern PLACEHOLDER_TOKEN = Pattern.compile("<([a-zA-Z0-9_]+)>");

    private static final MessageFlag[] SYSTEM_DISABLED_FLAGS = {
            MessageFlag.LEGACY_COLOR_CONVERSION,
            MessageFlag.REMOVE_DISABLED_TAGS,
            MessageFlag.URL_PROCESSING,
            MessageFlag.ITEM_DETECTION,
            MessageFlag.MENTION_MODULE,
            MessageFlag.QUESTIONANSWER_MODULE,
            MessageFlag.REPLACEMENT_MODULE,
            MessageFlag.TRANSLATE_MODULE,
            MessageFlag.NICKNAME_MODULE,
            MessageFlag.INVISIBLE_NAME_DETECTION,
            MessageFlag.VIOLATION_PROCESSING,
            MessageFlag.SWEAR_MODULE,
            MessageFlag.SPAM_MODULE,
            MessageFlag.CAPS_MODULE,
            MessageFlag.FLOOD_MODULE,
            MessageFlag.FIXATION_MODULE,
            MessageFlag.DELETE_MODULE,
            MessageFlag.PADDING_MODULE,
            MessageFlag.USE_CACHE
    };

    private volatile MessageDispatcher dispatcher;
    private volatile MessagePipeline pipeline;
    private volatile ChatModule chatModule;
    private final AddonConfig<SocialMessageConfig> messageConfig;
    private final AddonConfig<SocialCommandConfig> commandConfig;
    private final AddonLocalization<SocialLocalization> localization;

    public PulseMessageSender(AddonConfig<SocialMessageConfig> messageConfig,
                              AddonConfig<SocialCommandConfig> commandConfig,
                              AddonLocalization<SocialLocalization> localization) {
        this.messageConfig = messageConfig;
        this.commandConfig = commandConfig;
        this.localization = localization;
    }

    public void attach(MessageDispatcher dispatcher, MessagePipeline pipeline, ChatModule chatModule) {
        this.dispatcher = dispatcher;
        this.pipeline = pipeline;
        this.chatModule = chatModule;
    }

    public SocialLocalization localization(FPlayer player) {
        return localization.get(player);
    }

    public Map<String, String> commandAliasPlaceholders() {
        SocialCommandConfig cfg = commandConfig != null ? commandConfig.get() : null;
        if (cfg == null) {
            return Map.of("friend_cmd", "friend", "party_cmd", "party", "channel_cmd", "channel");
        }
        return Map.of(
                "friend_cmd", cfg.safeFriendAliases().getFirst(),
                "party_cmd", cfg.safePartyAliases().getFirst(),
                "channel_cmd", cfg.safeChannelAliases().getFirst()
        );
    }

    public void sendSystem(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> placeholders) {
        sendSystem(receiver, templateSelector, placeholders, Map.of(), false, true);
    }

    public void sendSystem(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> escapedPlaceholders, Map<String, String> rawPlaceholders) {
        sendSystem(receiver, templateSelector, escapedPlaceholders, rawPlaceholders, false, true);
    }

    public void sendNotify(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> placeholders) {
        sendSystem(receiver, templateSelector, placeholders, Map.of(), true, true);
    }

    public void sendSystem(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> escapedPlaceholders, Map<String, String> rawPlaceholders,
                           boolean isNotify, boolean includePrefix) {
        MessageDispatcher active = this.dispatcher;
        if (active == null || receiver == null || receiver.isUnknown()) return;
        SocialMessageConfig cfg = messageConfig.get();
        if (!cfg.enable()) return;

        Map<String, String> mergedRaw = mergeRawWithCommands(rawPlaceholders);
        Destination dest = isNotify ? cfg.safeNotifyDestination() : cfg.safeDestination();
        active.dispatch(EventMetadata.builder()
                .filter(receiver)
                .range(Range.Type.PLAYER)
                .destination(dest)
                .messageContext(target -> {
                    SocialLocalization loc = localization.get(target);
                    String template = templateSelector.apply(loc);
                    String prefix = includePrefix ? safe(loc.prefix()) : "";
                    String full = prefix + applyPlaceholders(safe(template), escapedPlaceholders, mergedRaw);
                    var builder = MessageContext.builder()
                            .module(ModuleName.ADDON)
                            .sender(target)
                            .receiver(target)
                            .message(full);
                    for (MessageFlag flag : SYSTEM_DISABLED_FLAGS) {
                        builder.flag(flag, false);
                    }
                    return builder.build();
                })
                .build());
    }

    /**
     * Sends a pre-assembled FlectonePulse-formatted message (e.g. a paginated list built with
     * {@code <br>} and {@code MessagePipeline#targetTag} resolvers) in a single dispatch.
     */
    public void sendFormatted(FPlayer receiver, String message, TagResolver tagResolver) {
        MessageDispatcher active = this.dispatcher;
        if (active == null || receiver == null || receiver.isUnknown() || message == null || message.isEmpty()) return;
        SocialMessageConfig cfg = messageConfig.get();
        if (!cfg.enable()) return;

        String withCommands = applyPlaceholders(message, Map.of(), commandAliasPlaceholders());
        TagResolver safeResolver = tagResolver != null ? tagResolver : TagResolver.empty();
        active.dispatch(EventMetadata.builder()
                .filter(receiver)
                .range(Range.Type.PLAYER)
                .destination(cfg.safeDestination())
                .messageContext(target -> {
                    var builder = MessageContext.builder()
                            .module(ModuleName.ADDON)
                            .sender(target)
                            .receiver(target)
                            .message(withCommands)
                            .tagResolver(safeResolver);
                    for (MessageFlag flag : SYSTEM_DISABLED_FLAGS) {
                        builder.flag(flag, false);
                    }
                    return builder.build();
                })
                .build());
    }

    public boolean isNativeChatEnabled(String pulseChatKey) {
        ChatModule activeChat = this.chatModule;
        if (activeChat == null || pulseChatKey == null) return true;
        Message.Chat.Type chatType = activeChat.config().types().get(pulseChatKey);
        return chatType == null || Boolean.TRUE.equals(chatType.enable());
    }

    /** Resolves FlectonePulse's native {@link Chat} definition (config + permissions) for a social chat key. */
    public Chat resolveNativeChat(String pulseChatKey) {
        ChatModule activeChat = this.chatModule;
        if (activeChat == null || pulseChatKey == null) return null;
        Message.Chat.Type chatType = activeChat.config().types().get(pulseChatKey);
        if (chatType == null) return null;
        Permission.Message.Chat.Type chatPerm = activeChat.permission() != null
                ? activeChat.permission().types().get(pulseChatKey)
                : null;
        return new Chat(pulseChatKey, chatType, chatPerm);
    }

    /** Returns the cooldown owner prefix matching FlectonePulse's native ChatModule key when available. */
    public String cooldownOwnerKey(String pulseChatKey) {
        ChatModule activeChat = this.chatModule;
        if (activeChat != null && pulseChatKey != null) {
            return activeChat.getClass().getName() + pulseChatKey;
        }
        return "flectonesocial:chat:" + safe(pulseChatKey);
    }

    /**
     * Dispatches FlectonePulse's native {@code null_receiver} message when enabled for the chat type
     * and nobody besides the sender could receive the message.
     */
    public void sendNullReceiver(FPlayer author, String pulseChatKey) {
        MessageDispatcher active = this.dispatcher;
        ChatModule activeChat = this.chatModule;
        if (active == null || activeChat == null || author == null || author.isUnknown() || pulseChatKey == null) return;
        Message.Chat.Type chatType = activeChat.config().types().get(pulseChatKey);
        if (chatType == null || chatType.nullReceiver() == null
                || !Boolean.TRUE.equals(chatType.nullReceiver().enable())) {
            return;
        }
        Destination dest = chatType.nullReceiver().destination();
        if (dest == null) dest = Destination.EMPTY_CHAT;
        active.dispatch(EventMetadata.builder()
                .filter(author)
                .range(Range.Type.PLAYER)
                .destination(dest)
                .messageContext(target -> {
                    var chatLoc = activeChat.localization(target);
                    String text = chatLoc != null ? safe(chatLoc.nullReceiver()) : "";
                    var builder = MessageContext.builder()
                            .module(ModuleName.ADDON)
                            .sender(target)
                            .receiver(target)
                            .message(text);
                    for (MessageFlag flag : SYSTEM_DISABLED_FLAGS) {
                        builder.flag(flag, false);
                    }
                    return builder.build();
                })
                .build());
    }

    public void sendChat(FPlayer sender, String senderName, Collection<FPlayer> receivers,
                         String pulseChatKey,
                         Map<String, String> placeholders, String rawPlayerMessage) {
        sendChat(sender != null ? sender.uuid() : null, sender, senderName, receivers,
                pulseChatKey, placeholders, rawPlayerMessage);
    }

    public void sendChat(UUID senderUuid, FPlayer sender, String senderName, Collection<FPlayer> receivers,
                         String pulseChatKey,
                         Map<String, String> placeholders, String rawPlayerMessage) {
        MessageDispatcher active = this.dispatcher;
        if (active == null || receivers == null || receivers.isEmpty()) return;
        SocialMessageConfig cfg = messageConfig.get();
        if (!cfg.enable()) return;

        Set<FPlayer> targets = new LinkedHashSet<>();
        for (FPlayer r : receivers) {
            if (r != null && !r.isUnknown() && r.isOnline()) {
                targets.add(r);
            }
        }
        if (targets.isEmpty()) return;

        MessagePipeline activePipeline = this.pipeline;
        ChatModule activeChat = this.chatModule;
        String safeFallbackMessage = escapeMiniMessage(rawPlayerMessage);
        String resolvedSenderName = safe(senderName);
        boolean knownSender = sender != null && !sender.isUnknown();
        // Never substitute receiver as effectiveSender for unknown remote senders: doing so would evaluate
        // MiniMessage/chat permissions against the receiver (e.g. an OP/admin) and leak receiver tags.
        FPlayer effectiveSender = knownSender
                ? sender
                : FPlayer.builder()
                        .id(FPlayer.UNKNOWN_ID)
                        .type(FPlayer.PLAYER_TYPE)
                        .uuid(senderUuid != null ? senderUuid : FPlayer.UNKNOWN.uuid())
                        .name(resolvedSenderName.isEmpty() ? FPlayer.UNKNOWN.name() : resolvedSenderName)
                        .online(true)
                        .build();

        Destination destination = cfg.safeDestination();
        Pair<Sound, net.flectone.pulse.config.setting.PermissionSetting> sound = null;
        if (activeChat != null && pulseChatKey != null) {
            Chat resolvedChat = resolveNativeChat(pulseChatKey);
            if (resolvedChat != null && resolvedChat.config() != null) {
                if (resolvedChat.config().destination() != null) {
                    destination = resolvedChat.config().destination();
                }
                sound = resolvedChat.sound();
            }
        }

        EventMetadata.Builder metadataBuilder = EventMetadata.builder()
                .destination(destination)
                .range(Range.Type.SERVER)
                .sound(sound)
                .messageContext(receiver -> {
                    String template = null;
                    if (activeChat != null && pulseChatKey != null) {
                        var chatLoc = activeChat.localization(receiver);
                        if (chatLoc != null && chatLoc.types() != null) {
                            template = chatLoc.types().get(pulseChatKey);
                        }
                    }
                    if (template == null || template.isBlank()) {
                        template = PulseChatRegistrar.defaultFormat(pulseChatKey);
                    }

                    String formatted = applyPlaceholders(template, placeholders);

                    var builder = MessageContext.builder()
                            .module(ModuleName.ADDON)
                            .sender(effectiveSender)
                            .receiver(receiver)
                            .flag(MessageFlag.USE_CACHE, false);

                    if (activePipeline != null) {
                        TagResolver messageTag = activePipeline.messageTag(effectiveSender, receiver, rawPlayerMessage);
                        if (!knownSender && !resolvedSenderName.isEmpty()) {
                            // Cross-server sender is unknown locally: bind <display_name> explicitly so
                            // receivers see the remote sender's name while keeping non-privileged permissions.
                            TagResolver displayNameTag = activePipeline.resolver(
                                    "display_name", Component.text(resolvedSenderName));
                            builder.message(formatted)
                                    .tagResolver(TagResolver.resolver(messageTag, displayNameTag));
                        } else {
                            builder.message(formatted).tagResolver(messageTag);
                        }
                    } else {
                        String fallback = formatted.replace("<message>", safeFallbackMessage);
                        if (!knownSender && !resolvedSenderName.isEmpty()) {
                            fallback = fallback.replace("<display_name>", escapeMiniMessage(resolvedSenderName));
                        }
                        builder.message(fallback);
                    }
                    return builder.build();
                });

        active.dispatch(metadataBuilder.build(), targets);
    }

    /**
     * Single-pass placeholder substitution so substituted values are never re-scanned as template tokens.
     */
    public static String applyPlaceholders(String template, Map<String, String> placeholders) {
        return applyPlaceholders(template, placeholders, Map.of());
    }

    public static String applyPlaceholders(String template,
                                           Map<String, String> escapedPlaceholders,
                                           Map<String, String> rawPlaceholders) {
        String source = safe(template);
        boolean hasEscaped = escapedPlaceholders != null && !escapedPlaceholders.isEmpty();
        boolean hasRaw = rawPlaceholders != null && !rawPlaceholders.isEmpty();
        if (!hasEscaped && !hasRaw) return source;

        Matcher matcher = PLACEHOLDER_TOKEN.matcher(source);
        StringBuilder out = new StringBuilder(source.length() + 32);
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement = null;
            if (hasEscaped && escapedPlaceholders.containsKey(key)) {
                replacement = escapeMiniMessage(escapedPlaceholders.get(key));
            } else if (hasRaw && rawPlaceholders.containsKey(key)) {
                replacement = safe(rawPlaceholders.get(key));
            }
            if (replacement != null) {
                matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
            } else {
                matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group(0)));
            }
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /**
     * Neutralizes untrusted user-supplied MiniMessage tags and attribute quotes so player names,
     * channel tags, or chat text cannot break quoted MiniMessage attributes or inject click events.
     */
    public static String escapeMiniMessage(String input) {
        if (input == null || input.isEmpty()) return "";
        return input
                .replace("\\", "\\\\")
                .replace("<", "\\<")
                .replace("\"", "\\\"");
    }

    private Map<String, String> mergeRawWithCommands(Map<String, String> rawPlaceholders) {
        Map<String, String> defaults = commandAliasPlaceholders();
        if (rawPlaceholders == null || rawPlaceholders.isEmpty()) {
            return defaults;
        }
        Map<String, String> merged = new HashMap<>(defaults);
        merged.putAll(rawPlaceholders);
        return merged;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
