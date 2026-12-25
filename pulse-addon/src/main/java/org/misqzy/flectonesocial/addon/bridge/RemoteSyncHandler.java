package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.constant.SettingText;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.network.SyncMessage;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Handles incoming cross-server {@link SyncMessage} notifications, voice bridge sync,
 * and targeted stale chat-mode cleanup on behalf of {@link SocialChatDispatcher}.
 */
final class RemoteSyncHandler {

    private final SocialCore core;
    private final PulseMessageSender sender;
    private final SocialChatDispatcher dispatcher;

    RemoteSyncHandler(SocialCore core, PulseMessageSender sender, SocialChatDispatcher dispatcher) {
        this.core = core;
        this.sender = sender;
        this.dispatcher = dispatcher;
    }

    void handle(SyncMessage message, Set<UUID> affectedMembers,
                FPlayerService players, SocialService pulseSocial, VoiceBridge voiceBridge,
                NetworkPresenceCache presenceCache) {
        if (message == null || message.originServer().equals(core.platform().serverId())) return;
        if (players == null) return;

        if (message instanceof SyncMessage.PartyChat m) {
            core.parties().getPartyById(m.partyId()).ifPresent(party -> {
                FPlayer author = players.getFPlayer(m.senderUuid());
                dispatcher.deliverPartyChatLocal(party, m.senderUuid(), author.isUnknown() ? null : author, m.senderName(), m.message());
            });
        } else if (message instanceof SyncMessage.FriendChat m) {
            FPlayer author = players.getFPlayer(m.senderUuid());
            dispatcher.deliverFriendChatLocal(m.senderUuid(), author.isUnknown() ? null : author, m.senderName(), m.message());
        } else if (message instanceof SyncMessage.ChannelChat m) {
            core.channels().getChannel(m.channelName()).ifPresent(channel -> {
                FPlayer author = players.getFPlayer(m.senderUuid());
                dispatcher.deliverChannelChatLocal(channel, m.senderUuid(), author.isUnknown() ? null : author, m.senderName(), m.message());
            });
        } else if (message instanceof SyncMessage.FriendPresence m) {
            FPlayer target = players.getFPlayer(m.playerUuid());
            if (presenceCache != null) {
                // Keep snapshot null when target is locally unknown so resolveLivePlayer falls through to
                // FPlayerService#getFPlayerFromDatabase (preserving the player's real DB id for vanish/ignore).
                FPlayer snapshot = (target != null && !target.isUnknown()) ? target.withOnline(m.online()) : null;
                presenceCache.recordPresence(m.playerUuid(), snapshot, m.online());
            }
            boolean vanished = core.featureConfig().respectVanish() && pulseSocial != null
                    && !target.isUnknown() && pulseSocial.isVanished(target);
            dispatcher.deliverPresenceLocal(m.playerUuid(), m.playerName(), target.isUnknown() ? null : target, vanished, m.online());
        } else if (message instanceof SyncMessage.FriendRequestSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (dispatcher.isLocalPlayer(target)) {
                sender.sendNotify(target, loc -> loc.friend().requestReceived(), Map.of("sender", m.senderName()));
            }
        } else if (message instanceof SyncMessage.FriendAccepted m) {
            FPlayer requester = players.getFPlayer(m.requesterUuid());
            if (dispatcher.isLocalPlayer(requester)) {
                sender.sendNotify(requester, loc -> loc.friend().requestAccepted(), Map.of("target", m.accepterName()));
            }
        } else if (message instanceof SyncMessage.PartyInviteSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (dispatcher.isLocalPlayer(target)) {
                sender.sendNotify(target, loc -> loc.party().inviteReceived(), Map.of("sender", m.inviterName()));
            }
        } else if (message instanceof SyncMessage.PartyNotice m) {
            dispatcher.deliverPartyNoticeLocal(m.recipients(), m.kind(), m.subject());
        } else if (message instanceof SyncMessage.PartyUpdated m) {
            voiceBridge.onPartyRenamed(m.party());
            if (affectedMembers != null && !affectedMembers.isEmpty()) {
                clearStalePartyChatAsync(m.party().id(), affectedMembers, true, players, pulseSocial, voiceBridge);
            }
        } else if (message instanceof SyncMessage.PartyDisbanded m) {
            voiceBridge.onPartyDisbanded(m.partyId());
            clearStalePartyChatAsync(m.partyId(), affectedMembers, false, players, pulseSocial, voiceBridge);
        } else if (message instanceof SyncMessage.ChannelInvalidated m) {
            voiceBridge.onChannelInvalidated(m.normalizedChannelName(), m.deleted());
            clearStaleChannelChatAsync(m.normalizedChannelName(), m.deleted(), players, pulseSocial);
        } else if (message instanceof SyncMessage.ChannelRenamed m) {
            core.channels().getChannel(m.newName()).ifPresent(voiceBridge::onChannelRenamed);
        } else if (message instanceof SyncMessage.ChannelInviteSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (dispatcher.isLocalPlayer(target)) {
                sender.sendNotify(target, loc -> loc.channel().inviteReceived(),
                        Map.of("sender", m.inviterName(), "channel", m.channelName()));
            }
        } else if (message instanceof SyncMessage.VoiceState m) {
            voiceBridge.onRemoteVoiceState(m.playerUuid(), m.groupId(), m.party(), m.active());
        }
    }

    private void clearStalePartyChatAsync(UUID affectedPartyId, Set<UUID> affectedMembers, boolean disconnectVoice,
                                          FPlayerService players, SocialService pulseSocial, VoiceBridge voiceBridge) {
        if (core.isClosed()) return;
        Set<UUID> targets = affectedMembers == null ? Set.of() : Set.copyOf(affectedMembers);
        core.platform().scheduler().runAsync(() -> {
            if (core.isClosed()) return;
            if (!targets.isEmpty()) {
                for (UUID memberUuid : targets) {
                    FPlayer local = players.getFPlayer(memberUuid);
                    if (!dispatcher.isLocalPlayer(local)) continue;
                    if (core.parties().getPartyOf(memberUuid).isPresent()) continue;
                    if (disconnectVoice && affectedPartyId != null) {
                        voiceBridge.onPartyMemberLeft(memberUuid, affectedPartyId);
                    }
                    resetPartyChatModeIfActive(local, pulseSocial);
                }
                return;
            }
            for (FPlayer local : players.getPlatformFPlayers()) {
                if (local == null || local.isUnknown() || local.isConsole()) continue;
                if (core.parties().getPartyOf(local.uuid()).isPresent()) continue;
                resetPartyChatModeIfActive(local, pulseSocial);
            }
        });
    }

    private void resetPartyChatModeIfActive(FPlayer local, SocialService pulseSocial) {
        if (pulseSocial != null
                && PulseChatRegistrar.CHAT_PARTY.equalsIgnoreCase(pulseSocial.getSetting(local, SettingText.CHAT_NAME))) {
            pulseSocial.saveSetting(local, SettingText.CHAT_NAME, null);
        }
        SocialSettings cached = core.friends().getCachedSettings(local.uuid()).orElse(null);
        if (cached != null && cached.chatMode() == ChatMode.PARTY) {
            core.friends().setChatMode(local.uuid(), local.name(), ChatMode.DEFAULT, cached.activeChannelName());
        }
    }

    private void clearStaleChannelChatAsync(String normalizedChannelName, boolean deleted,
                                            FPlayerService players, SocialService pulseSocial) {
        if (normalizedChannelName == null || normalizedChannelName.isBlank() || core.isClosed()) return;
        core.platform().scheduler().runAsync(() -> {
            if (core.isClosed()) return;
            Optional<CustomChannel> channelOpt = deleted
                    ? Optional.empty()
                    : core.channels().getChannel(normalizedChannelName);
            for (FPlayer local : players.getPlatformFPlayers()) {
                if (local == null || local.isUnknown() || local.isConsole()) continue;
                SocialSettings cached = core.friends().getCachedSettings(local.uuid()).orElse(null);
                if (cached == null || !normalizedChannelName.equalsIgnoreCase(cached.activeChannelName())) continue;
                if (!deleted && channelOpt.map(c -> c.isMember(local.uuid())).orElse(false)) continue;

                ChatMode nextMode = cached.chatMode() == ChatMode.CHANNEL ? ChatMode.DEFAULT : cached.chatMode();
                core.friends().setChatMode(local.uuid(), local.name(), nextMode, null);
                if (pulseSocial != null
                        && PulseChatRegistrar.CHAT_CHANNEL.equalsIgnoreCase(pulseSocial.getSetting(local, SettingText.CHAT_NAME))) {
                    pulseSocial.saveSetting(local, SettingText.CHAT_NAME, null);
                }
            }
        });
    }
}
