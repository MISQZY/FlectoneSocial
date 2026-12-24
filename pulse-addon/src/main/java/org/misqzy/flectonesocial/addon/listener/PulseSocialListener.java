package org.misqzy.flectonesocial.addon.listener;

import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.constant.MessageFlag;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.Tag;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.listener.PulseListener;
import net.flectone.pulse.model.entity.FEntity;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.message.MessageFormattingEvent;
import net.flectone.pulse.model.event.message.MessagePrepareEvent;
import net.flectone.pulse.model.event.message.context.MessageContext;
import net.flectone.pulse.model.event.message.context.StringMessageContext;
import net.flectone.pulse.model.event.player.PlayerJoinEvent;
import net.flectone.pulse.model.event.player.PlayerQuitEvent;
import net.flectone.pulse.module.message.chat.model.ChatMessageContext;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.service.SocialChatRouter;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Native FlectonePulse listener handling:
 * <ul>
 *     <li>Async friend/settings load, party online tracking, and vanish-aware presence notifications</li>
 *     <li>Chat trigger &amp; toggled chat mode interception on {@link MessagePrepareEvent}</li>
 *     <li>Custom MiniMessage tags ({@code <party_name>}, {@code <party_size>}, {@code <channel_name>},
 *         {@code <channel_tag>}, {@code <friends_online>}) and configurable relational tags
 *         ({@code <same_party>}, {@code <same_friend>}) on {@link MessageFormattingEvent}</li>
 * </ul>
 */
public final class PulseSocialListener implements PulseListener {

    private static final String SAME_PARTY_TAG = "<same_party>";
    private static final String SAME_FRIEND_TAG = "<same_friend>";

    private final SocialCore core;
    private final SocialChatDispatcher chatDispatcher;
    private final FPlayerService fPlayerService;
    private final SocialService pulseSocialService;
    private final MessagePipeline pipeline;
    private final Supplier<SocialMessageConfig> messageConfigSupplier;
    private volatile boolean active = true;

    public PulseSocialListener(SocialCore core, SocialChatDispatcher chatDispatcher,
                               FPlayerService fPlayerService, SocialService pulseSocialService,
                               MessagePipeline pipeline,
                               Supplier<SocialMessageConfig> messageConfigSupplier) {
        this.core = core;
        this.chatDispatcher = chatDispatcher;
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.pipeline = pipeline;
        this.messageConfigSupplier = messageConfigSupplier;
    }

    public void deactivate() {
        this.active = false;
    }

    @Pulse
    public Event onPlayerJoin(PlayerJoinEvent event) {
        if (!active) return event;
        FPlayer player = event.player();
        if (player == null || player.isUnknown() || player.isConsole()) return event;

        core.parties().onPlayerOnline(player.uuid());
        core.platform().scheduler().runAsync(() -> {
            core.friends().loadPlayer(player.uuid(), player.name());
            chatDispatcher.notifyFriendsPresence(player, true, true);
        });
        return event;
    }

    @Pulse
    public Event onPlayerQuit(PlayerQuitEvent event) {
        if (!active) return event;
        FPlayer player = event.player();
        if (player == null || player.isUnknown() || player.isConsole()) return event;

        UUID uuid = player.uuid();
        core.parties().onPlayerOffline(uuid, core.platform()::isPlayerOnline);
        core.platform().scheduler().runAsync(() -> {
            chatDispatcher.notifyFriendsPresence(player, false, true);
            core.friends().unloadPlayer(uuid);
        });
        return event;
    }

    @Pulse(priority = Event.Priority.LOW)
    public Event onMessagePrepare(MessagePrepareEvent event) {
        if (!active || event.cancelled()) return event;
        if (event.moduleName() != ModuleName.MESSAGE_CHAT) return event;

        MessageContext ctx = event.messageContext();
        FEntity senderEntity = ctx.sender();
        if (!(senderEntity instanceof FPlayer sender) || sender.isUnknown() || sender.isConsole()) {
            return event;
        }

        if (!(ctx instanceof StringMessageContext stringCtx)) return event;
        String rawMessage = stringCtx.string();
        if (rawMessage == null || rawMessage.isBlank()) return event;

        // 1. Native FlectonePulse chats registered via PulseChatRegistrar (triggers & /chatsetting)
        if (ctx instanceof ChatMessageContext chatCtx) {
            String chatName = chatCtx.chat().name();
            if (PulseChatRegistrar.CHAT_PARTY.equals(chatName)) {
                chatDispatcher.sendPartyChat(sender, rawMessage, false);
                return event.withCancelled(true);
            }
            if (PulseChatRegistrar.CHAT_FRIENDS.equals(chatName)) {
                chatDispatcher.sendFriendChat(sender, rawMessage, false);
                return event.withCancelled(true);
            }
            if (PulseChatRegistrar.CHAT_CHANNEL.equals(chatName)) {
                routeChannelChat(sender, rawMessage);
                return event.withCancelled(true);
            }
        }

        // 2. Fallback for toggled core ChatMode when FlectonePulse chat wasn't matched directly
        Optional<SocialChatRouter.RouteDecision> decisionOpt =
                core.chatRouter().resolve(sender.uuid(), sender.name(), rawMessage);
        if (decisionOpt.isEmpty()) return event;

        SocialChatRouter.RouteDecision decision = decisionOpt.get();
        boolean routed = switch (decision.targetMode()) {
            case PARTY -> chatDispatcher.sendPartyChat(sender, decision.strippedMessage(), false);
            case FRIENDS -> chatDispatcher.sendFriendChat(sender, decision.strippedMessage(), false);
            case CHANNEL -> chatDispatcher.sendChannelChat(sender, decision.channelName(), decision.strippedMessage(), false);
            case DEFAULT -> false;
        };

        if (routed || decision.targetMode() != ChatMode.DEFAULT) {
            return event.withCancelled(true);
        }
        return event;
    }

    private void routeChannelChat(FPlayer sender, String rawMessage) {
        String trimmed = rawMessage.trim();
        int space = trimmed.indexOf(' ');
        if (space > 0 && space < trimmed.length() - 1) {
            String candidateName = trimmed.substring(0, space);
            Optional<CustomChannel> explicit = core.channels().getChannel(candidateName);
            if (explicit.isPresent() && explicit.get().isMember(sender.uuid())) {
                chatDispatcher.sendChannelChat(sender, explicit.get().name(), trimmed.substring(space + 1).trim(), false);
                return;
            }
        }
        SocialSettings settings = core.friends().getSettings(sender.uuid(), sender.name());
        String activeChannel = settings.activeChannelName();
        if (activeChannel == null || activeChannel.isBlank()) {
            Collection<CustomChannel> joined = core.channels().getChannelsOf(sender.uuid());
            if (!joined.isEmpty()) {
                activeChannel = joined.iterator().next().name();
            }
        }
        if (activeChannel != null && !activeChannel.isBlank()) {
            chatDispatcher.sendChannelChat(sender, activeChannel, trimmed, false);
        } else {
            chatDispatcher.sendChannelChat(sender, "", trimmed, false);
        }
    }

    /**
     * Runs at {@link Event.Priority#NORMAL} — before FlectonePulse's {@code PulseFColorListener}
     * ({@link Event.Priority#HIGH}) — so relational replacements like {@code <same_party>} can
     * inject {@code <fcolor:2>} or arbitrary MiniMessage tags and have FlectonePulse parse them.
     */
    @Pulse(priority = Event.Priority.NORMAL)
    public Event onMessageFormatting(MessageFormattingEvent event) {
        if (!active || event.cancelled()) return event;
        MessageContext ctx = event.context();
        FEntity senderEntity = ctx.sender();
        if (!(senderEntity instanceof FPlayer sender) || sender.isUnknown() || sender.isConsole()) {
            return event;
        }

        MessageContext updated = ctx;

        // Relational placeholders (only expanded in templates, never in untrusted player messages)
        if (!updated.isFlag(MessageFlag.PLAYER_MESSAGE)) {
            String raw = updated.message();
            if (raw.contains(SAME_PARTY_TAG)) {
                String replacement = resolveSamePartyText(sender, updated.receiver());
                updated = updated.withMessage(raw.replace(SAME_PARTY_TAG, replacement));
                raw = updated.message();
            }
            if (raw.contains(SAME_FRIEND_TAG)) {
                String replacement = resolveSameFriendText(sender, updated.receiver());
                updated = updated.withMessage(raw.replace(SAME_FRIEND_TAG, replacement));
            }
        }

        if (updated.hasTag("party_name")) {
            TagResolver r = pipeline.resolver("party_name", (queue, context) -> {
                String value = core.parties().getPartyOf(sender.uuid()).map(Party::name).orElse("");
                return Tag.selfClosingInserting(Component.text(value));
            });
            updated = updated.addTagResolver(r);
        }
        if (updated.hasTag("party_size")) {
            TagResolver r = pipeline.resolver("party_size", (queue, context) -> {
                int size = core.parties().getPartyOf(sender.uuid()).map(Party::size).orElse(0);
                return Tag.selfClosingInserting(Component.text(String.valueOf(size)));
            });
            updated = updated.addTagResolver(r);
        }
        if (updated.hasTag("channel_name")) {
            TagResolver r = pipeline.resolver("channel_name", (queue, context) -> {
                SocialSettings s = core.friends().getSettings(sender.uuid(), sender.name());
                String name = s.activeChannelName() == null ? "" : s.activeChannelName();
                return Tag.selfClosingInserting(Component.text(name));
            });
            updated = updated.addTagResolver(r);
        }
        if (updated.hasTag("channel_tag")) {
            TagResolver r = pipeline.resolver("channel_tag", (queue, context) -> {
                SocialSettings s = core.friends().getSettings(sender.uuid(), sender.name());
                String tag = s.activeChannelName() == null ? ""
                        : core.channels().getChannel(s.activeChannelName()).map(CustomChannel::tag).orElse("");
                return Tag.selfClosingInserting(Component.text(tag));
            });
            updated = updated.addTagResolver(r);
        }
        if (updated.hasTag("friends_online")) {
            TagResolver r = pipeline.resolver("friends_online", (queue, context) -> {
                boolean respectVanish = core.featureConfig().respectVanish();
                Set<UUID> friendIds = core.friends().getFriendUuids(sender.uuid());
                int online = 0;
                for (UUID id : friendIds) {
                    FPlayer fp = fPlayerService.getFPlayer(id);
                    if (fp.isUnknown() || !fp.isOnline()) continue;
                    if (respectVanish && pulseSocialService != null && !pulseSocialService.canSeeVanished(fp, sender)) {
                        continue;
                    }
                    online++;
                }
                return Tag.selfClosingInserting(Component.text(String.valueOf(online)));
            });
            updated = updated.addTagResolver(r);
        }

        return updated == ctx ? event : event.withContext(updated);
    }

    private String resolveSamePartyText(FPlayer sender, FPlayer receiver) {
        SocialMessageConfig cfg = messageConfigSupplier != null ? messageConfigSupplier.get() : null;
        if (cfg == null) return "";
        SocialMessageConfig.SameParty sameParty = cfg.safePlaceholders().safeSameParty();
        if (!sameParty.enable()) return "";
        if (receiver == null || receiver.isUnknown() || receiver.isConsole()) {
            return sameParty.safeNotInParty();
        }
        boolean matched;
        if (sender.uuid().equals(receiver.uuid())) {
            matched = sameParty.includeSelf() && core.parties().getPartyOf(sender.uuid()).isPresent();
        } else {
            matched = core.parties().areInSameParty(sender.uuid(), receiver.uuid());
        }
        return matched ? sameParty.safeInParty() : sameParty.safeNotInParty();
    }

    private String resolveSameFriendText(FPlayer sender, FPlayer receiver) {
        SocialMessageConfig cfg = messageConfigSupplier != null ? messageConfigSupplier.get() : null;
        if (cfg == null) return "";
        SocialMessageConfig.SameFriend sameFriend = cfg.safePlaceholders().safeSameFriend();
        if (!sameFriend.enable()) return "";
        if (receiver == null || receiver.isUnknown() || receiver.isConsole()
                || sender.uuid().equals(receiver.uuid())) {
            return sameFriend.safeNotFriend();
        }
        return core.friends().areFriends(sender.uuid(), receiver.uuid())
                ? sameFriend.safeIsFriend()
                : sameFriend.safeNotFriend();
    }
}
