package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.config.Message;
import net.flectone.pulse.config.Permission;
import net.flectone.pulse.constant.MessageFlag;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.dispatcher.MessageDispatcher;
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
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Sends localized system notifications, paginated FlectonePulse-style lists, and social chat
 * messages through FlectonePulse's {@link MessageDispatcher} under {@link ModuleName#ADDON}.
 */
public final class PulseMessageSender {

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
    private final AddonLocalization<SocialLocalization> localization;

    public PulseMessageSender(AddonConfig<SocialMessageConfig> messageConfig,
                              AddonLocalization<SocialLocalization> localization) {
        this.messageConfig = messageConfig;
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

    public void sendSystem(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> placeholders) {
        sendSystem(receiver, templateSelector, placeholders, Map.of(), false, true);
    }

    public void sendSystem(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> escapedPlaceholders, Map<String, String> rawPlaceholders) {
        sendSystem(receiver, templateSelector, escapedPlaceholders, rawPlaceholders, false, true);
    }

    public void sendSystemLine(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                               Map<String, String> placeholders) {
        sendSystem(receiver, templateSelector, placeholders, Map.of(), false, false);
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

        Destination dest = isNotify ? cfg.safeNotifyDestination() : cfg.safeDestination();
        active.dispatch(EventMetadata.builder()
                .filter(receiver)
                .range(Range.Type.PLAYER)
                .destination(dest)
                .messageContext(target -> {
                    SocialLocalization loc = localization.get(target);
                    String template = templateSelector.apply(loc);
                    String prefix = includePrefix ? safe(loc.prefix()) : "";
                    String full = prefix + applyPlaceholders(safe(template), escapedPlaceholders, rawPlaceholders);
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
                            .message(message)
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

    public void sendChat(FPlayer sender, Collection<FPlayer> receivers,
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

        Destination destination = cfg.safeDestination();
        Pair<Sound, net.flectone.pulse.config.setting.PermissionSetting> sound = null;
        if (activeChat != null && pulseChatKey != null) {
            Message.Chat.Type chatType = activeChat.config().types().get(pulseChatKey);
            Permission.Message.Chat.Type chatPerm = activeChat.permission().types().get(pulseChatKey);
            if (chatType != null) {
                if (chatType.destination() != null) {
                    destination = chatType.destination();
                }
                sound = new Chat(pulseChatKey, chatType, chatPerm).sound();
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

                    FPlayer effectiveSender = (sender != null && !sender.isUnknown()) ? sender : receiver;
                    String formatted = applyPlaceholders(template, placeholders);

                    var builder = MessageContext.builder()
                            .module(ModuleName.ADDON)
                            .sender(effectiveSender)
                            .receiver(receiver)
                            .flag(MessageFlag.USE_CACHE, false);

                    if (activePipeline != null) {
                        builder.message(formatted)
                                .tagResolver(activePipeline.messageTag(effectiveSender, receiver, rawPlayerMessage));
                    } else {
                        builder.message(formatted.replace("<message>", safeFallbackMessage));
                    }
                    return builder.build();
                });

        active.dispatch(metadataBuilder.build(), targets);
    }

    public static String applyPlaceholders(String template, Map<String, String> placeholders) {
        return applyPlaceholders(template, placeholders, Map.of());
    }

    public static String applyPlaceholders(String template,
                                           Map<String, String> escapedPlaceholders,
                                           Map<String, String> rawPlaceholders) {
        String out = safe(template);
        if (rawPlaceholders != null && !rawPlaceholders.isEmpty()) {
            for (Map.Entry<String, String> entry : rawPlaceholders.entrySet()) {
                out = out.replace("<" + entry.getKey() + ">", safe(entry.getValue()));
            }
        }
        if (escapedPlaceholders != null && !escapedPlaceholders.isEmpty()) {
            for (Map.Entry<String, String> entry : escapedPlaceholders.entrySet()) {
                out = out.replace("<" + entry.getKey() + ">", escapeMiniMessage(entry.getValue()));
            }
        }
        return out;
    }

    /**
     * Neutralizes untrusted user-supplied MiniMessage tags so player names / chat text
     * cannot inject arbitrary formatting or click events into system/chat templates.
     */
    public static String escapeMiniMessage(String input) {
        if (input == null || input.isEmpty()) return "";
        return input.replace("\\", "\\\\").replace("<", "\\<");
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
