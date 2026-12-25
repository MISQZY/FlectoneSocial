package org.misqzy.flectonesocial.addon.listener;

import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.constant.MessageFlag;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.Tag;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.listener.PulseListener;
import net.flectone.pulse.file.FileFacade;
import net.flectone.pulse.model.entity.FEntity;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.message.MessageFormattingEvent;
import net.flectone.pulse.model.event.message.MessagePrepareEvent;
import net.flectone.pulse.model.event.message.ProxyMessageEvent;
import net.flectone.pulse.model.event.message.context.MessageContext;
import net.flectone.pulse.model.event.message.context.StringMessageContext;
import net.flectone.pulse.model.event.player.PlayerJoinEvent;
import net.flectone.pulse.model.event.player.PlayerQuitEvent;
import net.flectone.pulse.module.message.chat.model.ChatMessageContext;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.PlayerSwitchService;
import net.flectone.pulse.service.SocialService;
import net.flectone.pulse.util.payload.ProxyPayload;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.service.SocialChatRouter;

import java.io.IOException;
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
    private final PlayerSwitchService playerSwitchService;
    private final ProxyRegistry proxyRegistry;
    private final FileFacade fileFacade;
    private final MessagePipeline pipeline;
    private final Supplier<SocialMessageConfig> messageConfigSupplier;
    private volatile boolean active = true;

    public PulseSocialListener(SocialCore core, SocialChatDispatcher chatDispatcher,
                               FPlayerService fPlayerService, SocialService pulseSocialService,
                               MessagePipeline pipeline,
                               Supplier<SocialMessageConfig> messageConfigSupplier) {
        this(core, chatDispatcher, fPlayerService, pulseSocialService, null, null, null, pipeline, messageConfigSupplier);
    }

    public PulseSocialListener(SocialCore core, SocialChatDispatcher chatDispatcher,
                               FPlayerService fPlayerService, SocialService pulseSocialService,
                               PlayerSwitchService playerSwitchService, ProxyRegistry proxyRegistry,
                               FileFacade fileFacade, MessagePipeline pipeline,
                               Supplier<SocialMessageConfig> messageConfigSupplier) {
        this.core = core;
        this.chatDispatcher = chatDispatcher;
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.playerSwitchService = playerSwitchService;
        this.proxyRegistry = proxyRegistry;
        this.fileFacade = fileFacade;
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

        boolean networkProxy = isNetworkProxyActive();
        boolean firstLocalPlayer = fPlayerService != null && fPlayerService.getPlatformFPlayers().size() <= 1;
        core.parties().onPlayerOnline(player.uuid());
        core.platform().scheduler().runAsync(() -> {
            core.friends().loadPlayer(player.uuid(), player.name());
            core.parties().syncPlayerPartyFromStorage(player.uuid());
            core.parties().getPartyOf(player.uuid())
                    .ifPresent(party -> chatDispatcher.voiceBridge().onPartyJoined(player.uuid(), party));
            if (firstLocalPlayer) {
                core.channels().loadAllFromStorage();
            }
            if (!networkProxy) {
                chatDispatcher.notifyFriendsPresence(player, true, true);
            }
        });
        return event;
    }

    /**
     * In Velocity/BungeeCord proxy mode, FlectonePulse sends {@link ModuleName#PLAYER_CONNECTED}
     * with {@code firstTime=true} ONLY on the player's initial network login (and {@code false}
     * when switching between backend servers). Runs at {@link Event.Priority#LOW} without marking
     * the event processed so FlectonePulse's own listeners still handle it.
     */
    @Pulse(priority = Event.Priority.LOW)
    public Event onProxyPlayerState(ProxyMessageEvent event) {
        if (!active || event.cancelled()) return event;
        if (event.name() != ModuleName.PLAYER_CONNECTED || !event.sentByThisServer()) return event;
        if (!isNetworkProxyActive()) return event;
        if (!(event.sender() instanceof FPlayer player) || player.isUnknown() || player.isConsole()) return event;

        boolean firstTime;
        try (ProxyPayload payload = event.openPayload()) {
            firstTime = payload.readBoolean();
        } catch (IOException | RuntimeException e) {
            return event;
        }
        if (!firstTime) return event;

        core.platform().scheduler().runAsync(() -> {
            core.friends().loadPlayer(player.uuid(), player.name());
            core.parties().syncPlayerPartyFromStorage(player.uuid());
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
        boolean switching = playerSwitchService != null && playerSwitchService.isSwitching(uuid);
        if (switching) {
            // Player is moving to another backend server on the same proxy:
            // keep party active and suppress false offline friend notifications.
            core.platform().scheduler().runAsync(() -> core.friends().unloadPlayer(uuid));
            return event;
        }

        core.parties().onPlayerOffline(uuid, core.platform()::isPlayerOnline);
        core.platform().scheduler().runAsync(() -> {
            chatDispatcher.notifyFriendsPresence(player, false, true);
            core.friends().unloadPlayer(uuid);
        });
        return event;
    }

    private boolean isNetworkProxyActive() {
        if (proxyRegistry == null || !proxyRegistry.hasEnabledProxy()) return false;
        if (fileFacade != null && fileFacade.config() != null && fileFacade.config().proxy() != null) {
            var proxy = fileFacade.config().proxy();
            return Boolean.TRUE.equals(proxy.velocity()) || Boolean.TRUE.equals(proxy.bungeecord());
        }
        return true;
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
                chatDispatcher.sendPartyChat(sender, rawMessage, true);
                return event.withCancelled(true);
            }
            if (PulseChatRegistrar.CHAT_FRIENDS.equals(chatName)) {
                chatDispatcher.sendFriendChat(sender, rawMessage, true);
                return event.withCancelled(true);
            }
            if (PulseChatRegistrar.CHAT_CHANNEL.equals(chatName)) {
                routeChannelChat(sender, rawMessage);
                return event.withCancelled(true);
            }

            // Player is speaking in a non-social FlectonePulse chat (e.g. global/local via /chatsetting
            // or an explicit trigger like "!hello"). Only honour explicit social prefix triggers here
            // and never hijack the message with a stale core ChatMode.
            Optional<SocialChatRouter.RouteDecision> triggerOpt = core.chatRouter().resolveTriggerOnly(rawMessage);
            if (triggerOpt.isEmpty()) {
                syncStaleChatModeAsync(sender);
                return event;
            }
            return dispatchRouteDecision(event, sender, triggerOpt.get());
        }

        // 2. Fallback for platforms/contexts without ChatMessageContext
        Optional<SocialChatRouter.RouteDecision> decisionOpt =
                core.chatRouter().resolve(sender.uuid(), sender.name(), rawMessage);
        if (decisionOpt.isEmpty()) return event;
        return dispatchRouteDecision(event, sender, decisionOpt.get());
    }

    private Event dispatchRouteDecision(MessagePrepareEvent event, FPlayer sender, SocialChatRouter.RouteDecision decision) {
        boolean routed = switch (decision.targetMode()) {
            case PARTY -> chatDispatcher.sendPartyChat(sender, decision.strippedMessage(), true);
            case FRIENDS -> chatDispatcher.sendFriendChat(sender, decision.strippedMessage(), true);
            case CHANNEL -> chatDispatcher.sendChannelChat(sender, decision.channelName(), decision.strippedMessage(), true);
            case DEFAULT -> false;
        };

        if (routed || decision.targetMode() != ChatMode.DEFAULT) {
            return event.withCancelled(true);
        }
        return event;
    }

    private void syncStaleChatModeAsync(FPlayer sender) {
        SocialSettings cached = core.friends().getCachedSettings(sender.uuid()).orElse(null);
        if (cached != null && cached.chatMode() != ChatMode.DEFAULT) {
            core.platform().scheduler().runAsync(() ->
                    core.friends().setChatMode(sender.uuid(), sender.name(), ChatMode.DEFAULT, cached.activeChannelName()));
        }
    }

    private void routeChannelChat(FPlayer sender, String rawMessage) {
        String trimmed = rawMessage.trim();
        int space = trimmed.indexOf(' ');
        if (space > 0 && space < trimmed.length() - 1) {
            String candidateName = trimmed.substring(0, space);
            Optional<CustomChannel> explicit = core.channels().getChannel(candidateName);
            if (explicit.isPresent() && explicit.get().isMember(sender.uuid())) {
                chatDispatcher.sendChannelChat(sender, explicit.get().name(), trimmed.substring(space + 1).trim(), true);
                return;
            }
        }
        SocialSettings settings = core.friends().getCachedSettings(sender.uuid()).orElse(null);
        String activeChannel = settings != null ? settings.activeChannelName() : null;
        if (activeChannel == null || activeChannel.isBlank()) {
            Collection<CustomChannel> joined = core.channels().getChannelsOf(sender.uuid());
            if (!joined.isEmpty()) {
                activeChannel = joined.iterator().next().name();
            }
        }
        if (activeChannel != null && !activeChannel.isBlank()) {
            chatDispatcher.sendChannelChat(sender, activeChannel, trimmed, true);
        } else {
            chatDispatcher.sendChannelChat(sender, "", trimmed, true);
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
                String name = core.friends().getCachedSettings(sender.uuid())
                        .map(SocialSettings::activeChannelName)
                        .orElse("");
                return Tag.selfClosingInserting(Component.text(name == null ? "" : name));
            });
            updated = updated.addTagResolver(r);
        }
        if (updated.hasTag("channel_tag")) {
            TagResolver r = pipeline.resolver("channel_tag", (queue, context) -> {
                String activeCh = core.friends().getCachedSettings(sender.uuid())
                        .map(SocialSettings::activeChannelName)
                        .orElse(null);
                String tag = activeCh == null ? ""
                        : core.channels().getChannel(activeCh).map(CustomChannel::tag).orElse("");
                return Tag.selfClosingInserting(Component.text(tag));
            });
            updated = updated.addTagResolver(r);
        }
        if (updated.hasTag("friends_online")) {
            TagResolver r = pipeline.resolver("friends_online", (queue, context) -> {
                boolean respectVanish = core.featureConfig().respectVanish();
                Set<UUID> friendIds = core.friends().getCachedFriendUuids(sender.uuid());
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
        return core.friends().areFriendsCached(sender.uuid(), receiver.uuid())
                ? sameFriend.safeIsFriend()
                : sameFriend.safeNotFriend();
    }
}
