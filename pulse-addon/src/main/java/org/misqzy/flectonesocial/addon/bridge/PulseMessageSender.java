package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.config.AddonLocalization;
import net.flectone.pulse.constant.MessageFlag;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.dispatcher.MessageDispatcher;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.EventMetadata;
import net.flectone.pulse.model.event.message.context.MessageContext;
import net.flectone.pulse.model.value.Destination;
import net.flectone.pulse.model.value.Range;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Sends localized system notifications and social chat messages through FlectonePulse's
 * {@link MessageDispatcher} under {@link ModuleName#ADDON}.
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
    private final AddonConfig<SocialMessageConfig> messageConfig;
    private final AddonLocalization<SocialLocalization> localization;

    public PulseMessageSender(AddonConfig<SocialMessageConfig> messageConfig,
                              AddonLocalization<SocialLocalization> localization) {
        this.messageConfig = messageConfig;
        this.localization = localization;
    }

    public void attach(MessageDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    public void sendSystem(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> placeholders) {
        sendSystem(receiver, templateSelector, placeholders, false, true);
    }

    public void sendSystemLine(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                               Map<String, String> placeholders) {
        sendSystem(receiver, templateSelector, placeholders, false, false);
    }

    public void sendNotify(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> placeholders) {
        sendSystem(receiver, templateSelector, placeholders, true, true);
    }

    public void sendSystem(FPlayer receiver, Function<SocialLocalization, String> templateSelector,
                           Map<String, String> placeholders, boolean isNotify, boolean includePrefix) {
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
                    String full = prefix + applyPlaceholders(safe(template), placeholders);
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

    public void sendChat(FPlayer sender, Collection<FPlayer> receivers,
                         Function<SocialLocalization, String> formatSelector,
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

        String safeMessage = escapeMiniMessage(rawPlayerMessage);
        active.dispatch(EventMetadata.builder()
                .destination(cfg.safeDestination())
                .range(Range.Type.SERVER)
                .messageContext(receiver -> {
                    SocialLocalization loc = localization.get(receiver);
                    String template = safe(formatSelector.apply(loc));
                    String formatted = applyPlaceholders(template, placeholders)
                            .replace("<message>", safeMessage);
                    return MessageContext.builder()
                            .module(ModuleName.ADDON)
                            .sender(sender != null ? sender : receiver)
                            .receiver(receiver)
                            .message(formatted)
                            .flag(MessageFlag.USE_CACHE, false)
                            .build();
                })
                .build(), targets);
    }

    public static String applyPlaceholders(String template, Map<String, String> placeholders) {
        if (template == null || placeholders == null || placeholders.isEmpty()) return safe(template);
        String out = template;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            out = out.replace("<" + entry.getKey() + ">", escapeMiniMessage(entry.getValue()));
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
