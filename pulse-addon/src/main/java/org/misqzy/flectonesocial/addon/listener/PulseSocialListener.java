package org.misqzy.flectonesocial.addon.listener;

import net.flectone.pulse.annotation.Pulse;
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
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.service.SocialChatRouter;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Native FlectonePulse listener handling:
 * <ul>
 *     <li>Async friend/settings load, party online tracking, and vanish-aware presence notifications</li>
 *     <li>Chat trigger & toggled chat mode interception on {@link MessagePrepareEvent}</li>
 *     <li>Custom MiniMessage tags ({@code <party_name>}, {@code <party_size>}, {@code <channel_name>},
 *         {@code <channel_tag>}, {@code <friends_online>}) on {@link MessageFormattingEvent}</li>
 * </ul>
 */
public final class PulseSocialListener implements PulseListener {

    private final SocialCore core;
    private final SocialChatDispatcher chatDispatcher;
    private final FPlayerService fPlayerService;
    private final SocialService pulseSocialService;
    private final MessagePipeline pipeline;
    private volatile boolean active = true;

    public PulseSocialListener(SocialCore core, SocialChatDispatcher chatDispatcher,
                               FPlayerService fPlayerService, SocialService pulseSocialService,
                               MessagePipeline pipeline) {
        this.core = core;
        this.chatDispatcher = chatDispatcher;
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.pipeline = pipeline;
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

        Optional<SocialChatRouter.RouteDecision> decisionOpt =
                core.chatRouter().resolve(sender.uuid(), sender.name(), rawMessage);
        if (decisionOpt.isEmpty()) return event;

        SocialChatRouter.RouteDecision decision = decisionOpt.get();
        boolean routed = switch (decision.targetMode()) {
            case PARTY -> chatDispatcher.sendPartyChat(sender, decision.strippedMessage());
            case FRIENDS -> chatDispatcher.sendFriendChat(sender, decision.strippedMessage());
            case CHANNEL -> chatDispatcher.sendChannelChat(sender, decision.channelName(), decision.strippedMessage());
            case DEFAULT -> false;
        };

        if (routed || decision.targetMode() != ChatMode.DEFAULT) {
            return event.withCancelled(true);
        }
        return event;
    }

    @Pulse
    public Event onMessageFormatting(MessageFormattingEvent event) {
        if (!active || event.cancelled()) return event;
        MessageContext ctx = event.context();
        FEntity senderEntity = ctx.sender();
        if (!(senderEntity instanceof FPlayer sender) || sender.isUnknown() || sender.isConsole()) {
            return event;
        }

        MessageContext updated = ctx;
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
}
