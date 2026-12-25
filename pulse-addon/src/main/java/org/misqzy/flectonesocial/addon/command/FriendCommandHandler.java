package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.model.entity.FPlayer;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.service.FriendService;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Handles all {@code /friend} subcommands.
 */
final class FriendCommandHandler {

    private final SocialCommandSupport support;

    FriendCommandHandler(SocialCommandSupport support) {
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
            case "add" -> {
                if (arg1 == null) support.sendUsage(actor, root + " add", root + " add <player>");
                else handleAdd(actor, arg1);
            }
            case "accept" -> {
                if (arg1 == null) support.sendUsage(actor, root + " accept", root + " accept <player>");
                else handleAccept(actor, arg1);
            }
            case "deny" -> {
                if (arg1 == null) support.sendUsage(actor, root + " deny", root + " deny <player>");
                else handleDeny(actor, arg1);
            }
            case "cancel" -> {
                if (arg1 == null) support.sendUsage(actor, root + " cancel", root + " cancel <player>");
                else handleCancel(actor, arg1);
            }
            case "remove" -> {
                if (arg1 == null) support.sendUsage(actor, root + " remove", root + " remove <player>");
                else handleRemove(actor, arg1);
            }
            case "list" -> handleList(actor, root, SocialCommandSupport.parsePageOrInvalid(arg1));
            case "requests" -> handleRequests(actor, root, SocialCommandSupport.parsePageOrInvalid(arg1));
            case "toggle" -> handleToggle(actor, root, arg1 != null ? arg1 : "requests");
            case "chat" -> handleChat(actor, SocialCommandSupport.joinArgs(arg1, rest));
            default -> support.sendUsage(actor, root, root + " <add|accept|deny|cancel|remove|list|requests|toggle|chat>");
        }
    }

    private void handleAdd(FPlayer actor, String targetName) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            FPlayer target = support.resolveLivePlayer(targetName);
            if (target == null) {
                support.sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            if (support.isIgnoredBy(target, actor)) {
                support.sender.sendSystem(actor, SocialLocalization::targetIgnoring, Map.of("target", target.name()));
                return;
            }
            var res = support.core.friends().sendRequest(actor.uuid(), actor.name(), target.uuid(), target.name());
            switch (res.status()) {
                case SUCCESS -> {
                    support.sender.sendSystem(actor, loc -> loc.friend().requestSent(), Map.of("target", target.name()));
                    if (support.isLocalPlayer(target)) {
                        support.sender.sendNotify(target, loc -> loc.friend().requestReceived(), Map.of("sender", actor.name()));
                    }
                }
                case AUTO_ACCEPTED -> {
                    support.sender.sendSystem(actor, loc -> loc.friend().requestAccepted(), Map.of("target", target.name()));
                    if (support.isLocalPlayer(target)) {
                        support.sender.sendNotify(target, loc -> loc.friend().requestAccepted(), Map.of("target", actor.name()));
                    }
                }
                case ALREADY_FRIENDS -> support.sender.sendSystem(actor, loc -> loc.friend().alreadyFriends(), Map.of("target", target.name()));
                case ALREADY_REQUESTED -> support.sender.sendSystem(actor, loc -> loc.friend().alreadyRequested(), Map.of("target", target.name()));
                case TARGET_REQUESTS_DISABLED -> support.sender.sendSystem(actor, loc -> loc.friend().requestsDisabled(), Map.of("target", target.name()));
                case MAX_FRIENDS_REACHED, TARGET_MAX_FRIENDS_REACHED -> support.sender.sendSystem(actor, loc -> loc.friend().maxReached(), Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleAccept(FPlayer actor, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.friends().acceptRequest(actor.uuid(), actor.name(), targetUuid);
            String resolvedName = support.core.friends().resolveName(targetUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    support.sender.sendSystem(actor, loc -> loc.friend().requestAccepted(), Map.of("target", resolvedName));
                    FPlayer requester = support.fPlayerService.getFPlayer(targetUuid);
                    if (support.isLocalPlayer(requester)) {
                        support.sender.sendNotify(requester, loc -> loc.friend().requestAccepted(), Map.of("target", actor.name()));
                    }
                }
                case ALREADY_FRIENDS -> support.sender.sendSystem(actor, loc -> loc.friend().alreadyFriends(), Map.of("target", resolvedName));
                case REQUEST_NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.friend().requestNotFound(), Map.of("target", resolvedName));
                case MAX_FRIENDS_REACHED, TARGET_MAX_FRIENDS_REACHED -> support.sender.sendSystem(actor, loc -> loc.friend().maxReached(), Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleDeny(FPlayer actor, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            String resolvedName = support.core.friends().resolveName(targetUuid);
            var res = support.core.friends().denyRequest(actor.uuid(), targetUuid);
            if (res.status() == FriendService.ActionStatus.SUCCESS) {
                support.sender.sendSystem(actor, loc -> loc.friend().requestDenied(), Map.of("target", resolvedName));
            } else {
                support.sender.sendSystem(actor, loc -> loc.friend().requestNotFound(), Map.of("target", resolvedName));
            }
        });
    }

    private void handleCancel(FPlayer actor, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            String resolvedName = support.core.friends().resolveName(targetUuid);
            var res = support.core.friends().cancelRequest(actor.uuid(), targetUuid);
            switch (res.status()) {
                case SUCCESS -> support.sender.sendSystem(actor, loc -> loc.friend().requestCancelled(), Map.of("target", resolvedName));
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                default -> support.sender.sendSystem(actor, loc -> loc.friend().requestNotFound(), Map.of("target", resolvedName));
            }
        });
    }

    private void handleRemove(FPlayer actor, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            String resolvedName = support.core.friends().resolveName(targetUuid);
            var res = support.core.friends().removeFriend(actor.uuid(), targetUuid);
            switch (res.status()) {
                case SUCCESS -> support.sender.sendSystem(actor, loc -> loc.friend().removed(), Map.of("target", resolvedName));
                case NOT_FRIENDS -> support.sender.sendSystem(actor, loc -> loc.friend().notFriends(), Map.of("target", resolvedName));
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private record FriendEntry(UUID uuid, String name, boolean online) {}

    private void handleList(FPlayer actor, String root, int page) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            Set<UUID> friendUuids = support.core.friends().getFriendUuids(actor.uuid());
            if (friendUuids.isEmpty()) {
                support.sender.sendSystem(actor, loc -> loc.friend().listEmpty(), Map.of());
                return;
            }
            List<FriendEntry> entries = new ArrayList<>(friendUuids.size());
            int onlineCount = 0;
            for (UUID id : friendUuids) {
                FPlayer fp = support.resolveLivePlayer(id);
                boolean isOnline = fp != null && !fp.isUnknown() && fp.isOnline() && support.canSee(actor, fp);
                String name = (fp != null && !fp.isUnknown() && fp.name() != null) ? fp.name() : support.core.friends().resolveName(id);
                if (isOnline) onlineCount++;
                entries.add(new FriendEntry(id, name, isOnline));
            }
            entries.sort(Comparator.comparing(FriendEntry::online).reversed()
                    .thenComparing(FriendEntry::name, String.CASE_INSENSITIVE_ORDER));

            SocialLocalization loc = support.sender.localization(actor);
            String header = PulseMessageSender.applyPlaceholders(
                    loc.friend().listHeader(),
                    Map.of("online", String.valueOf(onlineCount), "count", String.valueOf(entries.size()))
            );
            PaginatedListRenderer.send(
                    support, actor, entries, page,
                    support.commandConfig.get().safeFriend().safePerPage(),
                    header, loc.friend().listFooter(), "/" + root + " list",
                    (i, entry) -> {
                        String template = entry.online() ? loc.friend().listLineOnline() : loc.friend().listLineOffline();
                        String statusSymbol = entry.online() ? loc.labels().onlineSymbol() : loc.labels().offlineSymbol();
                        String line = PulseMessageSender.applyPlaceholders(
                                template,
                                Map.of("name", entry.name()),
                                Map.of("status", statusSymbol)
                        ).replace("<target", "<target_" + i);
                        return new PaginatedListRenderer.RenderedLine(
                                line, support.targetTagFor(actor, i, entry.uuid(), entry.name()));
                    }
            );
        });
    }

    private record RequestEntry(UUID uuid, String name, boolean incoming) {}

    private void handleRequests(FPlayer actor, String root, int page) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            Collection<FriendRequest> incoming = support.core.friends().getIncomingRequests(actor.uuid());
            Collection<FriendRequest> outgoing = support.core.friends().getOutgoingRequests(actor.uuid());
            if (incoming.isEmpty() && outgoing.isEmpty()) {
                support.sender.sendSystem(actor, loc -> loc.friend().requestsEmpty(), Map.of());
                return;
            }
            List<RequestEntry> entries = new ArrayList<>(incoming.size() + outgoing.size());
            for (FriendRequest r : incoming) {
                entries.add(new RequestEntry(r.senderUuid(), r.senderName(), true));
            }
            for (FriendRequest r : outgoing) {
                entries.add(new RequestEntry(r.targetUuid(), r.targetName(), false));
            }

            SocialLocalization loc = support.sender.localization(actor);
            String header = PulseMessageSender.applyPlaceholders(
                    loc.friend().requestsHeader(),
                    Map.of("count", String.valueOf(entries.size()))
            );
            PaginatedListRenderer.send(
                    support, actor, entries, page,
                    support.commandConfig.get().safeFriend().safePerPage(),
                    header, loc.friend().requestsFooter(), "/" + root + " requests",
                    (i, entry) -> {
                        String template = entry.incoming()
                                ? loc.friend().requestsLineIncoming()
                                : loc.friend().requestsLineOutgoing();
                        String line = PulseMessageSender.applyPlaceholders(
                                template,
                                Map.of("name", entry.name())
                        ).replace("<target", "<target_" + i);
                        return new PaginatedListRenderer.RenderedLine(
                                line, support.targetTagFor(actor, i, entry.uuid(), entry.name()));
                    }
            );
        });
    }

    private void handleToggle(FPlayer actor, String root, String option) {
        if (actor.isConsole()) return;
        String normalizedOption = SocialCommandSupport.lower(option);
        if (!"requests".equals(normalizedOption)
                && !"notify".equals(normalizedOption)
                && !"party".equals(normalizedOption)
                && !"voice".equals(normalizedOption)) {
            support.sendUsage(actor, root + " toggle", root + " toggle <requests|notify|party|voice>");
            return;
        }
        support.runAsync(() -> {
            SocialLocalization loc = support.sender.localization(actor);
            SocialLocalization.Labels labels = loc != null ? loc.labels() : null;
            SocialSettings current = support.core.friends().getSettings(actor.uuid(), actor.name());
            SocialSettings next;
            String settingLabel;
            boolean enabled;
            if ("notify".equals(normalizedOption)) {
                next = current.withFriendNotifyEnabled(!current.friendNotifyEnabled());
                settingLabel = labels != null && labels.settingNotify() != null ? labels.settingNotify() : "notify";
                enabled = next.friendNotifyEnabled();
            } else if ("party".equals(normalizedOption)) {
                next = current.withPartyInvitesEnabled(!current.partyInvitesEnabled());
                settingLabel = labels != null && labels.settingParty() != null ? labels.settingParty() : "party";
                enabled = next.partyInvitesEnabled();
            } else if ("voice".equals(normalizedOption)) {
                boolean serverDefault = support.addonConfig.get().safeVoice().autoJoinParty();
                boolean nextAutoJoin = !current.effectiveAutoJoinVoice(serverDefault);
                next = current.withAutoJoinVoice(nextAutoJoin);
                settingLabel = labels != null && labels.settingVoice() != null ? labels.settingVoice() : "voice";
                enabled = nextAutoJoin;
            } else {
                next = current.withFriendRequestsEnabled(!current.friendRequestsEnabled());
                settingLabel = labels != null && labels.settingRequests() != null ? labels.settingRequests() : "requests";
                enabled = next.friendRequestsEnabled();
            }
            support.core.friends().updateSettings(next);
            String stateText = enabled
                    ? (labels != null && labels.enabled() != null ? labels.enabled() : "on")
                    : (labels != null && labels.disabled() != null ? labels.disabled() : "off");
            support.sender.sendSystem(actor, SocialLocalization::settingUpdated,
                    Map.of("setting", settingLabel),
                    Map.of("state", stateText));
        });
    }

    private void handleChat(FPlayer actor, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            support.runAsync(() -> {
                SocialSettings s = support.core.friends().getSettings(actor.uuid(), actor.name());
                boolean alreadyFriends = support.isPulseChatActive(actor, PulseChatRegistrar.CHAT_FRIENDS, s.chatMode() == ChatMode.FRIENDS);
                if (!alreadyFriends
                        && (!support.core.featureConfig().friendsEnabled()
                        || !support.sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_FRIENDS))) {
                    support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                    return;
                }
                ChatMode next = alreadyFriends ? ChatMode.DEFAULT : ChatMode.FRIENDS;
                support.setPulseChatMode(actor, next, s.activeChannelName());
                SocialLocalization loc = support.sender.localization(actor);
                support.sender.sendSystem(actor, SocialLocalization::chatModeSet,
                        Map.of("mode", SocialCommandSupport.formatChatMode(loc, next, s.activeChannelName())));
            });
            return;
        }
        support.runAsync(() -> support.chatDispatcher.sendFriendChat(actor, message));
    }
}
