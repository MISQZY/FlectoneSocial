package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.constant.SettingText;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.module.command.spy.SpyModule;
import net.flectone.pulse.platform.adapter.PlatformPlayerAdapter;
import net.flectone.pulse.platform.sender.MuteSender;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.network.SyncMessage;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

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
    private volatile PlatformPlayerAdapter platformPlayerAdapter;
    private volatile SocialEventListener eventListener = SocialEventListener.NOOP;
    private volatile VoiceBridge voiceBridge = VoiceBridge.NOOP;

    public SocialChatDispatcher(SocialCore core, PulseMessageSender sender) {
        this.core = core;
        this.sender = sender;
    }

    public void attach(FPlayerService fPlayerService, SocialService pulseSocialService,
                       MuteSender muteSender, SpyModule spyModule) {
        attach(fPlayerService, pulseSocialService, muteSender, spyModule, null);
    }

    public void attach(FPlayerService fPlayerService, SocialService pulseSocialService,
                       MuteSender muteSender, SpyModule spyModule,
                       PlatformPlayerAdapter platformPlayerAdapter) {
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.muteSender = muteSender;
        this.spyModule = spyModule;
        this.platformPlayerAdapter = platformPlayerAdapter;
    }

    /** Returns {@code true} only when the player is connected to THIS backend server. */
    public boolean isLocalPlayer(FPlayer player) {
        if (player == null || player.isUnknown()) return false;
        PlatformPlayerAdapter adapter = this.platformPlayerAdapter;
        if (adapter != null) {
            return adapter.isOnline(player.uuid());
        }
        return player.isOnline();
    }

    public void notifyParty(Party party, SyncMessage.PartyNoticeKind kind, String subject) {
        notifyParty(party, kind, subject, null);
    }

    public void notifyParty(Party party, SyncMessage.PartyNoticeKind kind, String subject, UUID extraRecipient) {
        if (party == null || kind == null) return;
        Set<UUID> recipients = new LinkedHashSet<>(party.members().keySet());
        if (extraRecipient != null) recipients.add(extraRecipient);
        if (recipients.isEmpty()) return;

        deliverPartyNoticeLocal(recipients, kind, subject);

        SocialFeatureConfig cfg = core.featureConfig();
        if (cfg.proxySyncEnabled() && core.messenger().isEnabled()) {
            core.messenger().send(new SyncMessage.PartyNotice(
                    core.platform().serverId(), party.id(), recipients, kind, subject));
        }
    }

    public void setEventListener(SocialEventListener listener) {
        this.eventListener = listener == null ? SocialEventListener.NOOP : listener;
    }

    public VoiceBridge voiceBridge() {
        return voiceBridge;
    }

    public void setVoiceBridge(VoiceBridge bridge) {
        this.voiceBridge = bridge == null ? VoiceBridge.NOOP : bridge;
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
            if (isLocalPlayer(target)) {
                sender.sendNotify(target, loc -> loc.friend().requestReceived(), Map.of("sender", m.senderName()));
            }
        } else if (message instanceof SyncMessage.FriendAccepted m) {
            FPlayer requester = players.getFPlayer(m.requesterUuid());
            if (isLocalPlayer(requester)) {
                sender.sendNotify(requester, loc -> loc.friend().requestAccepted(), Map.of("target", m.accepterName()));
            }
        } else if (message instanceof SyncMessage.PartyInviteSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (isLocalPlayer(target)) {
                sender.sendNotify(target, loc -> loc.party().inviteReceived(), Map.of("sender", m.inviterName()));
            }
        } else if (message instanceof SyncMessage.PartyNotice m) {
            deliverPartyNoticeLocal(m.recipients(), m.kind(), m.subject());
            if (m.kind() == SyncMessage.PartyNoticeKind.KICKED
                    || m.kind() == SyncMessage.PartyNoticeKind.DISBANDED) {
                clearStalePartyChatAsync(m.partyId());
            }
        } else if (message instanceof SyncMessage.PartyUpdated m) {
            voiceBridge.onPartyRenamed(m.party());
            clearStalePartyChatAsync(m.party().id());
        } else if (message instanceof SyncMessage.PartyDisbanded m) {
            voiceBridge.onPartyDisbanded(m.partyId());
            clearStalePartyChatAsync(m.partyId());
        } else if (message instanceof SyncMessage.ChannelInvalidated m) {
            voiceBridge.onChannelInvalidated(m.normalizedChannelName(), m.deleted());
            clearStaleChannelChatAsync(m.normalizedChannelName(), m.deleted());
        } else if (message instanceof SyncMessage.ChannelRenamed m) {
            core.channels().getChannel(m.newName()).ifPresent(voiceBridge::onChannelRenamed);
        } else if (message instanceof SyncMessage.ChannelInviteSent m) {
            FPlayer target = players.getFPlayer(m.targetUuid());
            if (isLocalPlayer(target)) {
                sender.sendNotify(target, loc -> loc.channel().inviteReceived(),
                        Map.of("sender", m.inviterName(), "channel", m.channelName()));
            }
        }
    }

    private void deliverPartyNoticeLocal(Set<UUID> recipients, SyncMessage.PartyNoticeKind kind, String subject) {
        FPlayerService players = this.fPlayerService;
        if (players == null || recipients == null || recipients.isEmpty()) return;

        String safeSubject = subject == null ? "" : subject;
        Function<SocialLocalization, String> template = switch (kind) {
            case JOINED -> loc -> loc.party().joined();
            case LEFT -> loc -> loc.party().left();
            case KICKED -> loc -> loc.party().kicked();
            case DISBANDED -> loc -> loc.party().disbanded();
            case LEADER_TRANSFERRED -> loc -> loc.party().leaderTransferred();
            case PROMOTED -> loc -> loc.party().promoted();
            case DEMOTED -> loc -> loc.party().demoted();
            case OPENED -> loc -> loc.party().opened();
            case CLOSED -> loc -> loc.party().closed();
            case RENAMED -> loc -> loc.party().renamed();
        };
        Map<String, String> placeholders = switch (kind) {
            case JOINED, LEFT -> Map.of("player", safeSubject);
            case KICKED, LEADER_TRANSFERRED, PROMOTED, DEMOTED -> Map.of("target", safeSubject);
            case OPENED -> Map.of("leader", safeSubject);
            case RENAMED -> Map.of("party", safeSubject);
            case DISBANDED, CLOSED -> Map.of();
        };

        for (UUID memberUuid : recipients) {
            FPlayer member = players.getFPlayer(memberUuid);
            if (isLocalPlayer(member)) {
                sender.sendNotify(member, template, placeholders);
            }
        }
    }

    private Set<FPlayer> deliverPartyChatLocal(Party party, FPlayer senderPlayer, String senderName, String message) {
        FPlayerService players = this.fPlayerService;
        if (players == null) return Set.of();
        Set<FPlayer> receivers = new LinkedHashSet<>();
        for (UUID memberUuid : party.members().keySet()) {
            FPlayer member = players.getFPlayer(memberUuid);
            if (isLocalPlayer(member) && !isIgnoredBy(member, senderPlayer)) {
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
        Set<FPlayer> receivers = new LinkedHashSet<>();
        if (isLocalPlayer(senderPlayer)) {
            receivers.add(senderPlayer);
        }
        // Check every local player's own loaded friends cache (works even when senderUuid is on another server!)
        for (FPlayer local : players.getPlatformFPlayers()) {
            if (local == null || local.isUnknown() || local.isConsole()) continue;
            if (local.uuid().equals(senderUuid)) {
                receivers.add(local);
            } else if (core.friends().areFriendsCached(local.uuid(), senderUuid) && !isIgnoredBy(local, senderPlayer)) {
                receivers.add(local);
            }
        }
        // Fallback for local sender cache (e.g. single-server or test mocks without getPlatformFPlayers)
        for (UUID friendUuid : core.friends().getCachedFriendUuids(senderUuid)) {
            FPlayer friend = players.getFPlayer(friendUuid);
            if (isLocalPlayer(friend) && !isIgnoredBy(friend, senderPlayer)) {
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
            if (isLocalPlayer(member) && !isIgnoredBy(member, senderPlayer)) {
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

        Set<FPlayer> localFriends = new LinkedHashSet<>();
        // Check every local player's own loaded friends cache (works even when playerUuid is on another server!)
        for (FPlayer local : players.getPlatformFPlayers()) {
            if (local == null || local.isUnknown() || local.isConsole()) continue;
            if (local.uuid().equals(playerUuid)) continue;
            if (core.friends().areFriendsCached(local.uuid(), playerUuid)) {
                localFriends.add(local);
            }
        }
        for (UUID friendUuid : core.friends().getCachedFriendUuids(playerUuid)) {
            FPlayer friend = players.getFPlayer(friendUuid);
            if (isLocalPlayer(friend)) {
                localFriends.add(friend);
            }
        }

        for (FPlayer friend : localFriends) {
            boolean notifyEnabled = core.friends().getCachedSettings(friend.uuid())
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

    private void clearStalePartyChatAsync(UUID affectedPartyId) {
        FPlayerService players = this.fPlayerService;
        if (players == null) return;
        core.platform().scheduler().runAsync(() -> {
            SocialService pulseSocial = this.pulseSocialService;
            for (FPlayer local : players.getPlatformFPlayers()) {
                if (local == null || local.isUnknown() || local.isConsole()) continue;
                if (core.parties().getPartyOf(local.uuid()).isPresent()) continue;

                if (affectedPartyId != null) {
                    voiceBridge.onPartyMemberLeft(local.uuid(), affectedPartyId);
                }
                if (pulseSocial != null
                        && PulseChatRegistrar.CHAT_PARTY.equalsIgnoreCase(pulseSocial.getSetting(local, SettingText.CHAT_NAME))) {
                    pulseSocial.saveSetting(local, SettingText.CHAT_NAME, null);
                }
                SocialSettings cached = core.friends().getCachedSettings(local.uuid()).orElse(null);
                if (cached != null && cached.chatMode() == ChatMode.PARTY) {
                    core.friends().setChatMode(local.uuid(), local.name(), ChatMode.DEFAULT, cached.activeChannelName());
                }
            }
        });
    }

    private void clearStaleChannelChatAsync(String normalizedChannelName, boolean deleted) {
        FPlayerService players = this.fPlayerService;
        if (players == null || normalizedChannelName == null || normalizedChannelName.isBlank()) return;
        core.platform().scheduler().runAsync(() -> {
            SocialService pulseSocial = this.pulseSocialService;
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
