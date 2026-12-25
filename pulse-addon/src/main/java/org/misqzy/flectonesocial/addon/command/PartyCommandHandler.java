package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.model.entity.FPlayer;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.service.PartyService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Handles all {@code /party} subcommands (asynchronously whenever settings/storage may be touched).
 */
final class PartyCommandHandler {

    private final SocialCommandSupport support;

    PartyCommandHandler(SocialCommandSupport support) {
        this.support = support;
    }

    void dispatch(FPlayer actor, String root, String rawAction, String arg1, String rest) {
        String action = SocialCommandSupport.lower(rawAction);
        Optional<Integer> directPage = SocialCommandSupport.parsePositiveInt(action);
        if (directPage.isPresent()) {
            handleList(actor, root, directPage.get());
            return;
        }
        switch (action) {
            case "create" -> handleCreate(actor, SocialCommandSupport.joinArgs(arg1, rest));
            case "rename" -> {
                String newName = SocialCommandSupport.joinArgs(arg1, rest);
                if (newName == null || newName.isBlank()) support.sendUsage(actor, root + " rename", root + " rename <name>");
                else handleRename(actor, newName);
            }
            case "invite" -> {
                if (arg1 == null) support.sendUsage(actor, root + " invite", root + " invite <player>");
                else handleInvite(actor, arg1);
            }
            case "accept" -> handleAccept(actor, arg1);
            case "open" -> handleOpen(actor);
            case "join" -> {
                if (arg1 == null) support.sendUsage(actor, root + " join", root + " join <leader>");
                else handleJoin(actor, arg1);
            }
            case "leave" -> handleLeave(actor);
            case "kick" -> {
                if (arg1 == null) support.sendUsage(actor, root + " kick", root + " kick <player>");
                else handleKick(actor, arg1);
            }
            case "promote" -> {
                if (arg1 == null) support.sendUsage(actor, root + " promote", root + " promote <player>");
                else handleRole(actor, arg1, PartyRole.MODERATOR);
            }
            case "demote" -> {
                if (arg1 == null) support.sendUsage(actor, root + " demote", root + " demote <player>");
                else handleRole(actor, arg1, PartyRole.MEMBER);
            }
            case "transfer" -> {
                if (arg1 == null) support.sendUsage(actor, root + " transfer", root + " transfer <player>");
                else handleTransfer(actor, arg1);
            }
            case "disband" -> handleDisband(actor);
            case "list" -> handleList(actor, root, SocialCommandSupport.parsePageOrInvalid(arg1));
            case "chat" -> handleChat(actor, SocialCommandSupport.joinArgs(arg1, rest));
            case "voice" -> handleVoice(actor);
            default -> support.sendUsage(actor, root, root + " <create|rename|invite|accept|open|join|leave|kick|promote|demote|transfer|disband|list|chat|voice>");
        }
    }

    private void handleCreate(FPlayer actor, String name) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            String resolvedName = (name == null || name.isBlank()) ? support.defaultPartyName(actor) : name;
            var res = support.core.parties().createParty(actor.uuid(), actor.name(), resolvedName);
            switch (res.status()) {
                case SUCCESS -> {
                    support.sender.sendSystem(actor, loc -> loc.party().created(), Map.of("party", res.party().name()));
                    support.voiceBridge().onPartyJoined(actor.uuid(), res.party());
                }
                case ALREADY_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().alreadyInParty(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleRename(FPlayer actor, String newName) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            var res = support.core.parties().renameParty(actor.uuid(), newName);
            switch (res.status()) {
                case SUCCESS -> {
                    support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.RENAMED, res.party().name());
                    support.voiceBridge().onPartyRenamed(res.party());
                }
                case NOT_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleInvite(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            FPlayer target = support.resolveLivePlayer(targetName);
            if (target == null || !target.isOnline() || !support.canSee(actor, target)) {
                support.sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            if (support.isIgnoredBy(target, actor)) {
                support.sender.sendSystem(actor, SocialLocalization::targetIgnoring, Map.of("target", target.name()));
                return;
            }
            boolean wasInParty = support.core.parties().getPartyOf(actor.uuid()).isPresent();
            var res = support.core.parties().invite(actor.uuid(), actor.name(), target.uuid(), target.name(), support.defaultPartyName(actor));
            switch (res.status()) {
                case SUCCESS -> {
                    support.sender.sendSystem(actor, loc -> loc.party().invited(), Map.of("target", target.name()));
                    if (!wasInParty) {
                        support.voiceBridge().onPartyJoined(actor.uuid(), res.party());
                    }
                    if (support.isLocalPlayer(target)) {
                        support.sender.sendNotify(target, loc -> loc.party().inviteReceived(), Map.of("sender", actor.name()));
                    }
                }
                case TARGET_ALREADY_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().targetInParty(), Map.of("target", target.name()));
                case TARGET_INVITES_DISABLED -> support.sender.sendSystem(actor, loc -> loc.party().invitesDisabled(), Map.of("target", target.name()));
                case PARTY_FULL -> support.sender.sendSystem(actor, loc -> loc.party().partyFull(), Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleAccept(FPlayer actor, String inviterName) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            UUID inviterUuid = null;
            if (inviterName != null && !inviterName.isBlank()) {
                inviterUuid = support.resolveUuid(inviterName).orElse(null);
                if (inviterUuid == null) {
                    support.sender.sendSystem(actor, loc -> loc.party().inviteNotFound(), Map.of());
                    return;
                }
            }
            var res = support.core.parties().acceptInvite(actor.uuid(), actor.name(), inviterUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.JOINED, actor.name());
                    support.voiceBridge().onPartyJoined(actor.uuid(), res.party());
                }
                case ALREADY_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().alreadyInParty(), Map.of());
                case PARTY_FULL -> support.sender.sendSystem(actor, loc -> loc.party().partyFull(), Map.of());
                case INVITE_NOT_FOUND, PARTY_NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.party().inviteNotFound(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleOpen(FPlayer actor) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            var res = support.core.parties().toggleOpen(actor.uuid());
            switch (res.status()) {
                case SUCCESS -> {
                    if (res.party().open()) {
                        support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.OPENED, actor.name());
                    } else {
                        support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.CLOSED, "");
                    }
                }
                case NOT_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleJoin(FPlayer actor, String leaderName) {
        support.withResolvedTarget(actor, leaderName, leaderUuid -> {
            var res = support.core.parties().joinOpenParty(actor.uuid(), actor.name(), leaderUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.JOINED, actor.name());
                    support.voiceBridge().onPartyJoined(actor.uuid(), res.party());
                }
                case ALREADY_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().alreadyInParty(), Map.of());
                case PARTY_NOT_OPEN -> support.sender.sendSystem(actor, loc -> loc.party().notOpen(), Map.of());
                case PARTY_FULL -> support.sender.sendSystem(actor, loc -> loc.party().partyFull(), Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case PARTY_NOT_FOUND -> support.sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", leaderName));
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleLeave(FPlayer actor) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            Optional<Party> beforeOpt = support.core.parties().getPartyOf(actor.uuid());
            boolean wasLeader = beforeOpt.map(p -> p.isLeader(actor.uuid())).orElse(false);

            var res = support.core.parties().leave(actor.uuid());
            if (res.status() == PartyService.Status.NOT_IN_PARTY) {
                support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                return;
            }
            support.clearPulseChatIf(actor, PulseChatRegistrar.CHAT_PARTY);
            support.sender.sendSystem(actor, loc -> loc.party().left(), Map.of("player", actor.name()));
            if (res.party() != null && res.party().size() > 0 && !res.party().isMember(actor.uuid())) {
                support.voiceBridge().onPartyMemberLeft(actor.uuid(), res.party().id());
                support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.LEFT, actor.name());
                if (wasLeader) {
                    String newLeaderName = res.party().leader()
                            .map(PartyMember::name)
                            .orElseGet(() -> support.core.friends().resolveName(res.party().leaderUuid()));
                    support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.LEADER_TRANSFERRED, newLeaderName);
                }
            } else if (res.party() != null) {
                support.voiceBridge().onPartyDisbanded(res.party().id());
            }
        });
    }

    private void handleKick(FPlayer actor, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.parties().kick(actor.uuid(), targetUuid);
            String resolvedName = support.core.friends().resolveName(targetUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    FPlayer kicked = support.fPlayerService.getFPlayer(targetUuid);
                    if (!kicked.isUnknown()) {
                        support.clearPulseChatIf(kicked, PulseChatRegistrar.CHAT_PARTY);
                    }
                    support.voiceBridge().onPartyMemberLeft(targetUuid, res.party().id());
                    support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.KICKED, resolvedName, targetUuid);
                }
                case NOT_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case TARGET_NOT_IN_PARTY -> support.sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                default -> {}
            }
        });
    }

    private void handleTransfer(FPlayer actor, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.parties().transferLeader(actor.uuid(), targetUuid);
            if (res.status() == PartyService.Status.SUCCESS) {
                String resolvedName = support.core.friends().resolveName(targetUuid);
                support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.LEADER_TRANSFERRED, resolvedName);
            } else if (res.status() == PartyService.Status.NOT_IN_PARTY) {
                support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            } else if (res.status() == PartyService.Status.TARGET_NOT_IN_PARTY) {
                support.sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
            } else if (res.status() == PartyService.Status.SELF_NOT_ALLOWED) {
                support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
            } else {
                support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
            }
        });
    }

    private void handleRole(FPlayer actor, String targetName, PartyRole newRole) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.parties().setMemberRole(actor.uuid(), targetUuid, newRole);
            switch (res.status()) {
                case SUCCESS -> support.notifyParty(res.party(),
                        newRole == PartyRole.MODERATOR ? SyncMessage.PartyNoticeKind.PROMOTED : SyncMessage.PartyNoticeKind.DEMOTED,
                        support.core.friends().resolveName(targetUuid));
                case NOT_IN_PARTY -> support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                case TARGET_NOT_IN_PARTY -> support.sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                case INVALID_ROLE_CHANGE, SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.party().invalidRoleChange(), Map.of());
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                default -> {}
            }
        });
    }

    private void handleDisband(FPlayer actor) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            var res = support.core.parties().disband(actor.uuid());
            if (res.status() == PartyService.Status.SUCCESS) {
                for (PartyMember member : res.party().memberList()) {
                    FPlayer fp = support.fPlayerService.getFPlayer(member.uuid());
                    if (!fp.isUnknown()) support.clearPulseChatIf(fp, PulseChatRegistrar.CHAT_PARTY);
                }
                support.voiceBridge().onPartyDisbanded(res.party().id());
                support.notifyParty(res.party(), SyncMessage.PartyNoticeKind.DISBANDED, "");
            } else if (res.status() == PartyService.Status.NOT_IN_PARTY) {
                support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
            } else {
                support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
            }
        });
    }

    private void handleList(FPlayer actor, String root, int page) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            Optional<Party> partyOpt = support.core.parties().getPartyOf(actor.uuid());
            if (partyOpt.isEmpty()) {
                support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                return;
            }
            Party p = partyOpt.get();
            List<PartyMember> members = new ArrayList<>(p.memberList());
            SocialLocalization loc = support.sender.localization(actor);
            int max = support.core.limitResolver().maxPartySize(p.leaderUuid(), support.core.featureConfig().maxPartySize());
            String maxLabel = max <= 0 ? "∞" : String.valueOf(max);
            String openTag = p.open() ? loc.labels().partyOpenTag() : "";
            boolean viewerIsLeader = p.isLeader(actor.uuid());

            String header = PulseMessageSender.applyPlaceholders(
                    loc.party().listHeader(),
                    Map.of("party", p.name(), "size", String.valueOf(p.size()), "max", maxLabel),
                    Map.of("open_tag", openTag)
            );
            PaginatedListRenderer.send(
                    support, actor, members, page,
                    support.commandConfig.get().safeParty().safePerPage(),
                    header, loc.party().listFooter(), "/" + root + " list",
                    (i, member) -> {
                        FPlayer fp = support.resolveLivePlayer(member.uuid());
                        boolean isOnline = fp != null && !fp.isUnknown() && fp.isOnline()
                                && (member.uuid().equals(actor.uuid()) || support.canSee(actor, fp));
                        String statusSymbol = isOnline ? loc.labels().onlineSymbol() : loc.labels().offlineSymbol();
                        String roleText = SocialCommandSupport.formatPartyRole(loc, member.role());

                        String template;
                        if (viewerIsLeader && !member.uuid().equals(actor.uuid())) {
                            template = member.role() == PartyRole.MODERATOR
                                    ? loc.party().listLineLeaderDemote()
                                    : loc.party().listLineLeaderPromote();
                        } else {
                            template = loc.party().listLine();
                        }

                        String voiceTag = support.voiceBridge().isPlayerInVoiceGroup(member.uuid(), p.id())
                                && loc.labels().voiceTag() != null
                                ? loc.labels().voiceTag()
                                : "";
                        String line = PulseMessageSender.applyPlaceholders(
                                template,
                                Map.of("name", member.name()),
                                Map.of("status", statusSymbol, "role", roleText, "voice_tag", voiceTag)
                        ).replace("<target", "<target_" + i);
                        return new PaginatedListRenderer.RenderedLine(
                                line, support.targetTagFor(actor, i, member.uuid(), member.name()));
                    }
            );
        });
    }

    private void handleChat(FPlayer actor, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            support.runAsync(() -> {
                SocialSettings s = support.core.friends().getSettings(actor.uuid(), actor.name());
                boolean alreadyParty = support.isPulseChatActive(actor, PulseChatRegistrar.CHAT_PARTY, s.chatMode() == ChatMode.PARTY);
                if (!alreadyParty) {
                    if (!support.core.featureConfig().partiesEnabled()
                            || !support.sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_PARTY)) {
                        support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                        return;
                    }
                    if (support.core.parties().getPartyOf(actor.uuid()).isEmpty()) {
                        support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                        return;
                    }
                }
                ChatMode next = alreadyParty ? ChatMode.DEFAULT : ChatMode.PARTY;
                support.setPulseChatMode(actor, next, s.activeChannelName());
                SocialLocalization loc = support.sender.localization(actor);
                support.sender.sendSystem(actor, SocialLocalization::chatModeSet,
                        Map.of("mode", SocialCommandSupport.formatChatMode(loc, next, s.activeChannelName())));
            });
            return;
        }
        support.runAsync(() -> support.chatDispatcher.sendPartyChat(actor, message));
    }

    private void handleVoice(FPlayer actor) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            if (!support.core.featureConfig().partiesEnabled()) {
                support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                return;
            }
            Optional<Party> partyOpt = support.core.parties().getPartyOf(actor.uuid());
            if (partyOpt.isEmpty()) {
                support.sender.sendSystem(actor, loc -> loc.party().notInParty(), Map.of());
                return;
            }
            Party party = partyOpt.get();
            switch (support.voiceBridge().togglePartyVoice(actor.uuid(), party)) {
                case CONNECTED -> support.sender.sendSystem(actor, loc -> loc.party().voiceJoined(), Map.of("party", party.name()));
                case DISCONNECTED -> support.sender.sendSystem(actor, loc -> loc.party().voiceLeft(), Map.of("party", party.name()));
                case PLAYER_NOT_CONNECTED -> support.sender.sendSystem(actor, SocialLocalization::voiceNotConnected, Map.of());
                case UNAVAILABLE -> support.sender.sendSystem(actor, SocialLocalization::voiceUnavailable, Map.of());
            }
        });
    }
}
