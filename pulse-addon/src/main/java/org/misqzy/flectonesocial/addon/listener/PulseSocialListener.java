package org.misqzy.flectonesocial.addon.listener;

import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.constant.MessageFlag;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.constant.SettingText;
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
import net.flectone.pulse.module.command.spy.model.SpyMessageContext;
import net.flectone.pulse.module.message.chat.model.ChatMessageContext;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.PlayerSwitchService;
import net.flectone.pulse.service.SocialService;
import net.flectone.pulse.util.payload.ProxyPayload;
import org.misqzy.flectonesocial.addon.bridge.NetworkPresenceCache;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulsePlayerLookup;
import org.misqzy.flectonesocial.addon.bridge.RelationalPlaceholderFormatter;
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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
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
    private static final long POST_CHAT_SUPPRESS_TTL_MS = 2_000L;

    private record SuppressedPostChat(
            FPlayer sender,
            long expiresAtMillis,
            AtomicBoolean nullReceiverConsumed,
            AtomicBoolean spyConsumed,
            AtomicBoolean bubbleConsumed
    ) {}

    private record PlayerSession(long seq, boolean quit) {}

    private final SocialCore core;
    private final SocialChatDispatcher chatDispatcher;
    private final FPlayerService fPlayerService;
    private final SocialService pulseSocialService;
    private final PlayerSwitchService playerSwitchService;
    private final ProxyRegistry proxyRegistry;
    private final FileFacade fileFacade;
    private final MessagePipeline pipeline;
    private final Supplier<SocialMessageConfig> messageConfigSupplier;
    private final NetworkPresenceCache presenceCache;
    private final Map<UUID, SuppressedPostChat> suppressedPostChat = new ConcurrentHashMap<>();
    private final AtomicLong sessionCounter = new AtomicLong();
    private final Map<UUID, PlayerSession> latestSessionByPlayer = new ConcurrentHashMap<>();
    private volatile boolean active = true;

    public PulseSocialListener(SocialCore core, SocialChatDispatcher chatDispatcher,
                               FPlayerService fPlayerService, SocialService pulseSocialService,
                               MessagePipeline pipeline,
                               Supplier<SocialMessageConfig> messageConfigSupplier) {
        this(core, chatDispatcher, fPlayerService, pulseSocialService, null, null, null, pipeline, messageConfigSupplier, null);
    }

    public PulseSocialListener(SocialCore core, SocialChatDispatcher chatDispatcher,
                               FPlayerService fPlayerService, SocialService pulseSocialService,
                               PlayerSwitchService playerSwitchService, ProxyRegistry proxyRegistry,
                               FileFacade fileFacade, MessagePipeline pipeline,
                               Supplier<SocialMessageConfig> messageConfigSupplier) {
        this(core, chatDispatcher, fPlayerService, pulseSocialService, playerSwitchService, proxyRegistry,
                fileFacade, pipeline, messageConfigSupplier, null);
    }

    public PulseSocialListener(SocialCore core, SocialChatDispatcher chatDispatcher,
                               FPlayerService fPlayerService, SocialService pulseSocialService,
                               PlayerSwitchService playerSwitchService, ProxyRegistry proxyRegistry,
                               FileFacade fileFacade, MessagePipeline pipeline,
                               Supplier<SocialMessageConfig> messageConfigSupplier,
                               NetworkPresenceCache presenceCache) {
        this.core = core;
        this.chatDispatcher = chatDispatcher;
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.playerSwitchService = playerSwitchService;
        this.proxyRegistry = proxyRegistry;
        this.fileFacade = fileFacade;
        this.pipeline = pipeline;
        this.messageConfigSupplier = messageConfigSupplier;
        this.presenceCache = presenceCache;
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
        PlayerSession joinSession = new PlayerSession(sessionCounter.incrementAndGet(), false);
        latestSessionByPlayer.put(player.uuid(), joinSession);
        if (presenceCache != null) {
            presenceCache.recordPresence(player.uuid(), player.withOnline(true), true);
        }
        core.parties().onPlayerOnline(player.uuid());
        core.platform().scheduler().runAsync(() -> {
            if (!active || core.isClosed()) return;
            if (!joinSession.equals(latestSessionByPlayer.get(player.uuid()))) return;
            core.friends().loadPlayer(player.uuid(), player.name());
            core.parties().syncPlayerPartyFromStorage(player.uuid());
            if (!active || core.isClosed()
                    || !joinSession.equals(latestSessionByPlayer.get(player.uuid()))) {
                return;
            }
            if (!chatDispatcher.voiceBridge().isPlayerInAnyVoiceGroup(player.uuid())) {
                core.parties().getPartyOf(player.uuid())
                        .ifPresent(party -> chatDispatcher.voiceBridge().onPartyJoined(player.uuid(), party));
            }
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

        UUID uuid = player.uuid();
        long proxyEventSeq = sessionCounter.incrementAndGet();
        if (presenceCache != null) {
            presenceCache.recordPresence(uuid, player.withOnline(true), true);
        }
        core.platform().scheduler().runAsync(() -> {
            if (!isProxyLoginStillValid(player, proxyEventSeq)) return;
            PlayerSession cur = latestSessionByPlayer.get(uuid);
            boolean joinInProgressOrActive = (cur != null && !cur.quit());
            if (!joinInProgressOrActive && !core.friends().hasCachedFriends(uuid)) {
                core.friends().loadPlayer(uuid, player.name());
                core.parties().syncPlayerPartyFromStorage(uuid);
            }
            if (!isProxyLoginStillValid(player, proxyEventSeq)) return;
            chatDispatcher.notifyFriendsPresence(player, true, true);
        });
        return event;
    }

    private boolean isProxyLoginStillValid(FPlayer player, long proxyEventSeq) {
        if (!active || core.isClosed()) return false;
        PlayerSession cur = latestSessionByPlayer.get(player.uuid());
        if (cur != null) {
            // Abort only if a quit happened AFTER this proxy login event (not an older quit from a prior session)
            return !(cur.quit() && cur.seq() > proxyEventSeq);
        }
        // No session entry: either join hasn't fired yet or a quit+cleanup already finished
        return chatDispatcher.isLocalPlayer(player);
    }

    @Pulse
    public Event onPlayerQuit(PlayerQuitEvent event) {
        if (!active) return event;
        FPlayer player = event.player();
        if (player == null || player.isUnknown() || player.isConsole()) return event;

        UUID uuid = player.uuid();
        PlayerSession quitSession = new PlayerSession(sessionCounter.incrementAndGet(), true);
        latestSessionByPlayer.put(uuid, quitSession);
        suppressedPostChat.remove(uuid);
        boolean switching = playerSwitchService != null && playerSwitchService.isSwitching(uuid);
        if (switching) {
            // Player is moving to another backend server on the same proxy:
            // keep party active and suppress false offline friend notifications.
            core.platform().scheduler().runAsync(() -> {
                if (core.isClosed()) return;
                if (!quitSession.equals(latestSessionByPlayer.get(uuid))) return;
                core.friends().unloadPlayer(uuid);
                latestSessionByPlayer.remove(uuid, quitSession);
            });
            return event;
        }

        if (presenceCache != null) {
            presenceCache.recordPresence(uuid, player.withOnline(false), false);
        }
        core.platform().scheduler().runAsync(() -> {
            if (core.isClosed()) return;
            if (!quitSession.equals(latestSessionByPlayer.get(uuid))) return;
            core.parties().onPlayerOffline(uuid, core.platform()::isPlayerOnline);
            chatDispatcher.notifyFriendsPresence(player, false, true);
            core.friends().unloadPlayer(uuid);
            latestSessionByPlayer.remove(uuid, quitSession);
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

        ModuleName module = event.moduleName();
        MessageContext ctx = event.messageContext();
        if (ctx == null) return event;

        // Suppress FlectonePulse ChatModuleImpl post-dispatch side effects (null_receiver, duplicate /spy, bubbles)
        // triggered immediately after we cancelled a social chat MessagePrepareEvent.
        if (module == ModuleName.COMMAND_SPY) {
            if (!SocialChatDispatcher.isDispatchingSocialSpy()
                    && ctx instanceof SpyMessageContext spyCtx
                    && isChatSpyAction(spyCtx.action())
                    && ctx.sender() instanceof FPlayer sp
                    && consumeSuppressedSpy(sp.uuid())) {
                return event.withCancelled(true);
            }
            return event;
        }
        if (module == ModuleName.MESSAGE_BUBBLE) {
            if (ctx.sender() instanceof FPlayer sp && consumeSuppressedBubble(sp.uuid())) {
                return event.withCancelled(true);
            }
            return event;
        }

        if (module != ModuleName.MESSAGE_CHAT) return event;

        // ChatModuleImpl#checkReceiversLater dispatches a MESSAGE_CHAT without ChatMessageContext
        if (!(ctx instanceof ChatMessageContext) && !(ctx instanceof StringMessageContext)) {
            if (consumeMatchingSuppressedNullReceiver(event, ctx)) {
                return event.withCancelled(true);
            }
            return event;
        }

        FEntity senderEntity = ctx.sender();
        if (!(senderEntity instanceof FPlayer sender) || sender.isUnknown() || sender.isConsole()) {
            return event;
        }

        if (!(ctx instanceof StringMessageContext stringCtx)) return event;
        String rawMessage = stringCtx.string();
        if (rawMessage == null || rawMessage.isBlank()) return event;

        // 1. Native FlectonePulse chats registered via PulseChatRegistrar (triggers & /chatsetting)
        // Note: ChatModuleImpl already verified native cooldown before firing MessagePrepareEvent.
        if (ctx instanceof ChatMessageContext chatCtx) {
            String chatName = chatCtx.chat().name();
            if (PulseChatRegistrar.CHAT_PARTY.equals(chatName)) {
                markSuppressedPostChat(sender);
                chatDispatcher.sendPartyChat(sender, rawMessage, true, false);
                return event.withCancelled(true);
            }
            if (PulseChatRegistrar.CHAT_FRIENDS.equals(chatName)) {
                markSuppressedPostChat(sender);
                chatDispatcher.sendFriendChat(sender, rawMessage, true, false);
                return event.withCancelled(true);
            }
            if (PulseChatRegistrar.CHAT_CHANNEL.equals(chatName)) {
                markSuppressedPostChat(sender);
                routeChannelChat(sender, rawMessage, false);
                return event.withCancelled(true);
            }

            // Player is speaking in a non-social FlectonePulse chat (e.g. global/local via /chatsetting
            // or an explicit trigger like "!hello"). Only honour explicit social prefix triggers here
            // and never hijack the message with a stale core ChatMode.
            Optional<SocialChatRouter.RouteDecision> triggerOpt = core.chatRouter().resolveTriggerOnly(sender.uuid(), rawMessage);
            if (triggerOpt.isEmpty()) {
                suppressedPostChat.remove(sender.uuid());
                syncStaleChatModeAsync(sender);
                return event;
            }
            markSuppressedPostChat(sender);
            return dispatchRouteDecision(event, sender, triggerOpt.get(), true);
        }

        // 2. Fallback for platforms/contexts without ChatMessageContext
        Optional<SocialChatRouter.RouteDecision> decisionOpt =
                core.chatRouter().resolve(sender.uuid(), sender.name(), rawMessage);
        if (decisionOpt.isEmpty()) {
            suppressedPostChat.remove(sender.uuid());
            return event;
        }
        markSuppressedPostChat(sender);
        return dispatchRouteDecision(event, sender, decisionOpt.get(), true);
    }

    private void markSuppressedPostChat(FPlayer sender) {
        if (sender == null || sender.uuid() == null) return;
        suppressedPostChat.put(sender.uuid(), new SuppressedPostChat(
                sender,
                System.currentTimeMillis() + POST_CHAT_SUPPRESS_TTL_MS,
                new AtomicBoolean(false),
                new AtomicBoolean(false),
                new AtomicBoolean(false)));
    }

    private static boolean isChatSpyAction(String action) {
        return action != null && action.startsWith("chat");
    }

    private boolean consumeSuppressedSpy(UUID playerUuid) {
        SuppressedPostChat entry = getValidSuppressedPostChat(playerUuid);
        return entry != null && entry.spyConsumed().compareAndSet(false, true);
    }

    private boolean consumeSuppressedBubble(UUID playerUuid) {
        SuppressedPostChat entry = getValidSuppressedPostChat(playerUuid);
        return entry != null && entry.bubbleConsumed().compareAndSet(false, true);
    }

    private boolean consumeMatchingSuppressedNullReceiver(MessagePrepareEvent event, MessageContext ctx) {
        UUID directUuid = extractPlayerUuid(ctx.sender());
        if (directUuid == null) directUuid = extractPlayerUuid(ctx.receiver());
        if (directUuid != null) {
            SuppressedPostChat entry = getValidSuppressedPostChat(directUuid);
            return entry != null && entry.nullReceiverConsumed().compareAndSet(false, true);
        }
        if (event.receivers() != null && event.receivers().size() == 1) {
            FPlayer only = event.receivers().iterator().next();
            UUID receiverUuid = extractPlayerUuid(only);
            if (receiverUuid != null) {
                SuppressedPostChat entry = getValidSuppressedPostChat(receiverUuid);
                return entry != null && entry.nullReceiverConsumed().compareAndSet(false, true);
            }
        }
        var metadata = event.eventMetadata();
        if (metadata != null && metadata.filter() != null && !suppressedPostChat.isEmpty()) {
            long now = System.currentTimeMillis();
            for (var it : suppressedPostChat.entrySet()) {
                SuppressedPostChat entry = it.getValue();
                if (now > entry.expiresAtMillis()) {
                    suppressedPostChat.remove(it.getKey(), entry);
                    continue;
                }
                if (entry.sender() != null
                        && !entry.nullReceiverConsumed().get()
                        && metadata.filter().test(entry.sender())
                        && entry.nullReceiverConsumed().compareAndSet(false, true)) {
                    return true;
                }
            }
        }
        return false;
    }

    private SuppressedPostChat getValidSuppressedPostChat(UUID playerUuid) {
        if (playerUuid == null) return null;
        SuppressedPostChat entry = suppressedPostChat.get(playerUuid);
        if (entry == null) return null;
        if (System.currentTimeMillis() > entry.expiresAtMillis()) {
            suppressedPostChat.remove(playerUuid, entry);
            return null;
        }
        return entry;
    }

    private static UUID extractPlayerUuid(FEntity entity) {
        if (entity instanceof FPlayer fp && !fp.isUnknown() && !fp.isConsole()) {
            return fp.uuid();
        }
        return null;
    }

    private Event dispatchRouteDecision(MessagePrepareEvent event, FPlayer sender,
                                        SocialChatRouter.RouteDecision decision, boolean checkCooldown) {
        boolean routed = switch (decision.targetMode()) {
            case PARTY -> chatDispatcher.sendPartyChat(sender, decision.strippedMessage(), true, checkCooldown);
            case FRIENDS -> chatDispatcher.sendFriendChat(sender, decision.strippedMessage(), true, checkCooldown);
            case CHANNEL -> chatDispatcher.sendChannelChat(sender, decision.channelName(), decision.strippedMessage(), true, checkCooldown);
            case DEFAULT -> false;
        };

        if (routed || decision.targetMode() != ChatMode.DEFAULT) {
            return event.withCancelled(true);
        }
        return event;
    }

    private void syncStaleChatModeAsync(FPlayer sender) {
        SocialSettings cached = core.friends().getCachedSettings(sender.uuid()).orElse(null);
        if (cached != null && cached.chatMode() != ChatMode.DEFAULT && !core.isClosed()) {
            core.platform().scheduler().runAsync(() -> {
                if (core.isClosed()) return;
                // Do not reset toggled social chat mode when the player used a one-off trigger (e.g. "!global")
                if (pulseSocialService != null) {
                    String currentPulseChat = pulseSocialService.getSetting(sender, SettingText.CHAT_NAME);
                    if (PulseChatRegistrar.CHAT_PARTY.equals(currentPulseChat)
                            || PulseChatRegistrar.CHAT_FRIENDS.equals(currentPulseChat)
                            || PulseChatRegistrar.CHAT_CHANNEL.equals(currentPulseChat)) {
                        return;
                    }
                }
                core.friends().setChatMode(sender.uuid(), sender.name(), ChatMode.DEFAULT, cached.activeChannelName());
            });
        }
    }

    private void routeChannelChat(FPlayer sender, String rawMessage, boolean checkCooldown) {
        String trimmed = rawMessage.trim();
        int space = trimmed.indexOf(' ');
        if (space > 0 && space < trimmed.length() - 1) {
            String candidateName = trimmed.substring(0, space);
            Optional<CustomChannel> explicit = core.channels().getChannel(candidateName);
            if (explicit.isPresent() && explicit.get().isMember(sender.uuid())) {
                chatDispatcher.sendChannelChat(sender, explicit.get().name(), trimmed.substring(space + 1).trim(), true, checkCooldown);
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
            chatDispatcher.sendChannelChat(sender, activeChannel, trimmed, true, checkCooldown);
        } else {
            chatDispatcher.sendNoActiveChannel(sender);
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
        if (!(senderEntity instanceof FPlayer sender) || sender.isConsole()) {
            return event;
        }
        // Allow synthetic cross-server senders (id == UNKNOWN_ID with real remote UUID) to expand social/relational tags
        UUID senderUuid = sender.uuid();
        if (senderUuid == null || (sender.isUnknown() && senderUuid.equals(FPlayer.UNKNOWN.uuid()))) {
            return event;
        }

        // Only expand custom and relational placeholders in server templates, never in untrusted player messages
        if (ctx.isFlag(MessageFlag.PLAYER_MESSAGE)) {
            return event;
        }

        MessageContext updated = ctx;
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
                int online = PulsePlayerLookup.countVisibleOnlineFriends(core, fPlayerService, pulseSocialService, sender);
                return Tag.selfClosingInserting(Component.text(String.valueOf(online)));
            });
            updated = updated.addTagResolver(r);
        }
        if (updated.hasTag("voice_in")) {
            TagResolver r = pipeline.resolver("voice_in", (queue, context) -> {
                boolean inVoice = chatDispatcher.voiceBridge().isPlayerInAnyVoiceGroup(sender.uuid());
                return Tag.selfClosingInserting(Component.text(String.valueOf(inVoice)));
            });
            updated = updated.addTagResolver(r);
        }

        return updated == ctx ? event : event.withContext(updated);
    }

    private String resolveSamePartyText(FPlayer sender, FPlayer receiver) {
        SocialMessageConfig cfg = messageConfigSupplier != null ? messageConfigSupplier.get() : null;
        UUID receiverUuid = (receiver == null || receiver.isUnknown() || receiver.isConsole()) ? null : receiver.uuid();
        return RelationalPlaceholderFormatter.formatSameParty(
                cfg,
                receiverUuid,
                sender.uuid(),
                uuid -> core.parties().getPartyOf(uuid).isPresent(),
                core.parties()::areInSameParty
        );
    }

    private String resolveSameFriendText(FPlayer sender, FPlayer receiver) {
        SocialMessageConfig cfg = messageConfigSupplier != null ? messageConfigSupplier.get() : null;
        UUID receiverUuid = (receiver == null || receiver.isUnknown() || receiver.isConsole()) ? null : receiver.uuid();
        return RelationalPlaceholderFormatter.formatSameFriend(
                cfg,
                receiverUuid,
                sender.uuid(),
                core.friends()::areFriendsCached
        );
    }
}
