package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.module.command.spy.SpyModule;
import net.flectone.pulse.platform.sender.MuteSender;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.network.SyncMessage;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Coordinates local and cross-server delivery of Friend, Party, and Custom Channel
 * chat messages and social notifications through {@link PulseMessageSender}, while
 * respecting FlectonePulse's native Mute, Ignore, Vanish, and /spy systems.
 */
public final class SocialChatDispatcher {

    private final SocialCore core;
    private final PulseMessageSender sender;
    private volatile FPlayerService fPlayerService;
    private volatile SocialService pulseSocialService;
    private volatile MuteSender muteSender;
    private volatile SpyModule spyModule;
    private volatile SocialEventListener eventListener = SocialEventListener.NOOP;

    public SocialChatDispatcher(SocialCore core, PulseMessageSender sender) {
        this.core = core;
        this.sender = sender;
    }

    public void attach(FPlayerService fPlayerService, SocialService pulseSocialService,
                       MuteSender muteSender, SpyModule spyModule) {
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.muteSender = muteSender;
        this.spyModule = spyModule;
    }

    public void setEventListener(SocialEventListener listener) {
        this.eventListener = listener == null ? SocialEventListener.NOOP : listener;
    }

    public boolean sendPartyChat(FPlayer author, String message) {
        return sendPartyChat(author, message, true);
    }

    public boolean sendPartyChat(FPlayer author, String message, boolean reportSpy) {
        SocialFeatureConfig cfg = core.featureConfig();
        if (!cfg.partiesEnabled() || !sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_PARTY)) {
            sender.sendSystem(author, SocialLocalization::featureDisabled, Map.of());
            return false;
        }
        if (isMuted(author, cfg)) return false;

        Optional<Party> partyOpt = core.parties().getPartyOf(author.uuid());
        if (partyOpt.isEmpty()) {
            sender.sendSystem(author, loc -> loc.party().notInParty(), Map.of());
            return false;
        }
        Party party = partyOpt.get();
        Set<FPlayer> delivered = deliverPartyChatLocal(party, author, author.name(), message);
        if (reportSpy) {
            reportToSpy(author, PulseChatRegistrar.CHAT_PARTY, message, delivered, cfg);
        }

        if (cfg.proxySyncEnabled() && core.messenger().isEnabled()) {
            core.messenger().send(new SyncMessage.PartyChat(
                    core.platform().serverId(), party.id(), author.uuid(), author.name(), message));
        }
        return true;
    }

    public boolean sendFriendChat(FPlayer author, String message) {
        return sendFriendChat(author, message, true);
    }

    public boolean sendFriendChat(FPlayer author, String message, boolean reportSpy) {
        SocialFeatureConfig cfg = core.featureConfig();
        if (!cfg.friendsEnabled() || !sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_FRIENDS)) {
            sender.sendSystem(author, SocialLocalization::featureDisabled, Map.of());
            return false;
        }
        if (isMuted(author, cfg)) return false;

        Set<FPlayer> delivered = deliverFriendChatLocal(author.uuid(), author, author.name(), message);
        if (reportSpy) {
            reportToSpy(author, PulseChatRegistrar.CHAT_FRIENDS, message, delivered, cfg);
        }

        if (cfg.proxySyncEnabled() && core.messenger().isEnabled()) {
            core.messenger().send(new SyncMessage.FriendChat(
                    core.platform().serverId(), author.uuid(), author.name(), message));
        }
        return true;
    }

    public boolean sendChannelChat(FPlayer author, String channelName, String message) {
        return sendChannelChat(author, channelName, message, true);
    }

    public boolean sendChannelChat(FPlayer author, String channelName, String message, boolean reportSpy) {
        SocialFeatureConfig cfg = core.featureConfig();
        if (!cfg.channelsEnabled() || !sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_CHANNEL)) {
            sender.sendSystem(author, SocialLocalization::featureDisabled, Map.of());
            return false;
        }
        if (isMuted(author, cfg)) return false;

        Optional<CustomChannel> channelOpt = core.channels().getChannel(channelName);
        if (channelOpt.isEmpty()) {
            sender.sendSystem(author, loc -> loc.channel().notFound(), Map.of("channel", channelName));
            return false;
        }
        CustomChannel channel = channelOpt.get();
        ChannelMember membership = channel.member(author.uuid()).orElse(null);
        if (membership == null) {
            sender.sendSystem(author, loc -> loc.channel().notMember(), Map.of("channel", channel.name()));
            return false;
        }
        if (membership.muted()) {
            sender.sendSystem(author, loc -> loc.channel().youAreMuted(), Map.of("channel", channel.name()));
            return false;
        }

        Set<FPlayer> delivered = deliverChannelChatLocal(channel, author, author.name(), message);
        if (reportSpy) {
            reportToSpy(author, PulseChatRegistrar.CHAT_CHANNEL + ":" + channel.name(), message, delivered, cfg);
        }
        eventListener.onChannelMessage(channel, author.uuid(), author.name(), message);

        if (cfg.proxySyncEnabled() && core.messenger().isEnabled()) {
            core.messenger().send(new SyncMessage.ChannelChat(
                    core.platform().serverId(), channel.name(), channel.tag(), author.uuid(), author.name(), message));
        }
        return true;
    }

    public void notifyFriendsPresence(FPlayer player, boolean online, boolean broadcastToProxy) {
        if (player == null || player.isUnknown()) return;
        SocialFeatureConfig cfg = core.featureConfig();
        if (!cfg.friendsEnabled() || !cfg.friendJoinQuitNotify()) return;

        SocialService pulseSocial = this.pulseSocialService;
        boolean vanished = cfg.respectVanish() && pulseSocial != null && pulseSocial.isVanished(player);

        deliverPresenceLocal(player.uuid(), player.name(), player, vanished, online);

        // Do not broadcast remote presence when the player is vanished to prevent leaking vanish across servers
        if (!vanished && broadcastToProxy && cfg.proxySyncEnabled() && core.messenger().isEnabled()) {
            core.messenger().send(new SyncMessage.FriendPresence(
                    core.platform().serverId(), player.uuid(), player.name(), online));
        }
    }

    public void handleRemoteSync(SyncMessage message) {
        if (message.originServer().equals(core.platform().serverId())) return;
        FPlayerService players = this.fPlayerService;
        if (players == null) return;

        if (message instanceof SyncMessage.PartyChat m) {
            core.parties().getPartyById(m.partyId()).ifPresent(party -> {
                FPlayer author = players.getFPlayer(m.senderUuid());
                deliverPartyChatLocal(party, author.isUnknown() ? null : author, m.senderName(), m.message());
            });
        } else if (message instanceof SyncMessage.FriendChat m) {
            FPlayer author = players.getFPlayer(m.senderUuid());
            deliverFriendChatLocal(m.senderUuid(), author.isUnknown() ? null : author, m.senderName(), m.message());
        } else if (message instanceof SyncMessage.ChannelChat m) {
            core.channels().getChannel(m.channelName()).ifPresent(channel -> {
                FPlayer author = players.getFPlayer(m.senderUuid());
                deliverChannelChatLocal(channel, author.isUnknown() ? null : author, m.senderName(), m.message());
            });
        } else if (message instanceof SyncMessage.FriendPresence m) {
            FPlayer target = players.getFPlayer(m.playerUuid());
            SocialService pulseSocial = this.pulseSocialService;
            boolean vanished = core.featureConfig().respectVanish() && pulseSocial != null
                    && !target.isUnknown() && pulseSocial.isVanished(target);
            deliverPresenceLocal(m.playerUuid(), m.playerName(), target.isUnknown() ? null : target, vanished, m.online());
        } else if (message instanceof SyncMessage.FriendRequestSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (!target.isUnknown() && target.isOnline()) {
                sender.sendNotify(target, loc -> loc.friend().requestReceived(), Map.of("sender", m.senderName()));
            }
        } else if (message instanceof SyncMessage.FriendAccepted m) {
            FPlayer requester = players.getFPlayer(m.requesterUuid());
            if (!requester.isUnknown() && requester.isOnline()) {
                sender.sendNotify(requester, loc -> loc.friend().requestAccepted(), Map.of("target", m.accepterName()));
            }
        } else if (message instanceof SyncMessage.PartyInviteSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (!target.isUnknown() && target.isOnline()) {
                sender.sendNotify(target, loc -> loc.party().inviteReceived(), Map.of("sender", m.inviterName()));
            }
        } else if (message instanceof SyncMessage.ChannelInviteSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (!target.isUnknown() && target.isOnline()) {
                sender.sendNotify(target, loc -> loc.channel().inviteReceived(),
                        Map.of("sender", m.inviterName(), "channel", m.channelName()));
            }
        }
    }

    private Set<FPlayer> deliverPartyChatLocal(Party party, FPlayer senderPlayer, String senderName, String message) {
        FPlayerService players = this.fPlayerService;
        if (players == null) return Set.of();
        Set<FPlayer> receivers = new LinkedHashSet<>();
        for (UUID memberUuid : party.members().keySet()) {
            FPlayer member = players.getFPlayer(memberUuid);
            if (!member.isUnknown() && member.isOnline() && !isIgnoredBy(member, senderPlayer)) {
                receivers.add(member);
            }
        }
        sender.sendChat(senderPlayer, senderName, receivers, PulseChatRegistrar.CHAT_PARTY,
                Map.of("sender", senderName, "party", party.name()), message);
        return receivers;
    }

    private Set<FPlayer> deliverFriendChatLocal(UUID senderUuid, FPlayer senderPlayer, String senderName, String message) {
        FPlayerService players = this.fPlayerService;
        if (players == null) return Set.of();
        Set<UUID> friendUuids = core.friends().getCachedFriendUuids(senderUuid);
        Set<FPlayer> receivers = new LinkedHashSet<>();
        if (senderPlayer != null && !senderPlayer.isUnknown() && senderPlayer.isOnline()) {
            receivers.add(senderPlayer);
        }
        for (UUID friendUuid : friendUuids) {
            FPlayer friend = players.getFPlayer(friendUuid);
            if (!friend.isUnknown() && friend.isOnline() && !isIgnoredBy(friend, senderPlayer)) {
                receivers.add(friend);
            }
        }
        sender.sendChat(senderPlayer, senderName, receivers, PulseChatRegistrar.CHAT_FRIENDS,
                Map.of("sender", senderName), message);
        return receivers;
    }

    private Set<FPlayer> deliverChannelChatLocal(CustomChannel channel, FPlayer senderPlayer, String senderName, String message) {
        FPlayerService players = this.fPlayerService;
        if (players == null) return Set.of();
        Set<FPlayer> receivers = new LinkedHashSet<>();
        for (UUID memberUuid : channel.members().keySet()) {
            FPlayer member = players.getFPlayer(memberUuid);
            if (!member.isUnknown() && member.isOnline() && !isIgnoredBy(member, senderPlayer)) {
                receivers.add(member);
            }
        }
        sender.sendChat(senderPlayer, senderName, receivers, PulseChatRegistrar.CHAT_CHANNEL,
                Map.of("sender", senderName, "channel", channel.name(), "tag", channel.tag()), message);
        return receivers;
    }

    private void deliverPresenceLocal(UUID playerUuid, String playerName, FPlayer targetPlayer,
                                      boolean targetVanished, boolean online) {
        FPlayerService players = this.fPlayerService;
        if (players == null) return;
        SocialService pulseSocial = this.pulseSocialService;
        boolean respectVanish = core.featureConfig().respectVanish();

        Set<UUID> friends = core.friends().getCachedFriendUuids(playerUuid);
        for (UUID friendUuid : friends) {
            FPlayer friend = players.getFPlayer(friendUuid);
            if (friend.isUnknown() || !friend.isOnline()) continue;
            boolean notifyEnabled = core.friends().getCachedSettings(friendUuid)
                    .map(s -> s.friendNotifyEnabled())
                    .orElse(true);
            if (!notifyEnabled) continue;
            if (respectVanish && targetVanished) {
                if (pulseSocial == null || targetPlayer == null || !pulseSocial.canSeeVanished(targetPlayer, friend, true)) {
                    continue;
                }
            }
            sender.sendNotify(friend,
                    online ? loc -> loc.friend().joinNotify() : loc -> loc.friend().quitNotify(),
                    Map.of("player", playerName));
        }
    }

    private boolean isMuted(FPlayer author, SocialFeatureConfig cfg) {
        MuteSender mute = this.muteSender;
        return cfg.respectMutes() && mute != null && author != null && mute.sendIfMuted(author);
    }

    private boolean isIgnoredBy(FPlayer receiver, FPlayer senderPlayer) {
        if (!core.featureConfig().respectIgnores() || senderPlayer == null || receiver == null) return false;
        if (receiver.uuid().equals(senderPlayer.uuid())) return false;
        SocialService pulseSocial = this.pulseSocialService;
        return pulseSocial != null && pulseSocial.isIgnored(receiver, senderPlayer);
    }

    private void reportToSpy(FPlayer author, String chatName, String message, Set<FPlayer> receivers, SocialFeatureConfig cfg) {
        SpyModule spy = this.spyModule;
        if (!cfg.spySocialChat() || spy == null || author == null) return;
        Set<FPlayer> seen = new LinkedHashSet<>(receivers);
        seen.add(author);
        spy.checkChat(author, chatName, message, seen);
    }
}
