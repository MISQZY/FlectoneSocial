package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.model.entity.FPlayer;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.SocialSettings;
import org.misqzy.flectonesocial.common.service.ChannelService;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Handles all {@code /channel} subcommands.
 */
final class ChannelCommandHandler {

    private final SocialCommandSupport support;

    ChannelCommandHandler(SocialCommandSupport support) {
        this.support = support;
    }

    void dispatch(FPlayer actor, String root, String rawAction, String arg1, String arg2, String rest) {
        String action = SocialCommandSupport.lower(rawAction);
        Optional<Integer> directPage = SocialCommandSupport.parsePositiveInt(action);
        if (directPage.isPresent()) {
            handleList(actor, root, directPage.get());
            return;
        }
        switch (action) {
            case "create" -> {
                if (!support.permissionChecker.check(actor, support.permissionConfig.get().safeChannelCreate())) {
                    support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                    return;
                }
                if (arg1 == null) {
                    support.sendUsage(actor, root + " create", root + " create <name> [tag] [password]");
                    return;
                }
                handleCreate(actor, arg1, arg2, SocialCommandSupport.firstToken(rest));
            }
            case "rename" -> {
                if (arg1 == null || arg2 == null) {
                    support.sendUsage(actor, root + " rename", root + " rename <channel> <newName> [newTag]");
                } else {
                    handleRename(actor, arg1, arg2, SocialCommandSupport.firstToken(rest));
                }
            }
            case "join" -> {
                if (arg1 == null) support.sendUsage(actor, root + " join", root + " join <channel> [password]");
                else handleJoin(actor, arg1, arg2);
            }
            case "leave" -> {
                if (arg1 == null) support.sendUsage(actor, root + " leave", root + " leave <channel>");
                else handleLeave(actor, arg1);
            }
            case "delete" -> {
                if (arg1 == null) support.sendUsage(actor, root + " delete", root + " delete <channel>");
                else handleDelete(actor, arg1);
            }
            case "invite" -> {
                if (arg1 == null || arg2 == null) support.sendUsage(actor, root + " invite", root + " invite <channel> <player>");
                else handleInvite(actor, arg1, arg2);
            }
            case "kick" -> {
                if (arg1 == null || arg2 == null) support.sendUsage(actor, root + " kick", root + " kick <channel> <player>");
                else handleKick(actor, arg1, arg2);
            }
            case "mute" -> {
                if (arg1 == null || arg2 == null) support.sendUsage(actor, root + " mute", root + " mute <channel> <player>");
                else handleMute(actor, arg1, arg2);
            }
            case "promote" -> {
                if (arg1 == null || arg2 == null) support.sendUsage(actor, root + " promote", root + " promote <channel> <player>");
                else handleRole(actor, arg1, arg2, ChannelRole.MODERATOR);
            }
            case "demote" -> {
                if (arg1 == null || arg2 == null) support.sendUsage(actor, root + " demote", root + " demote <channel> <player>");
                else handleRole(actor, arg1, arg2, ChannelRole.MEMBER);
            }
            case "transfer" -> {
                if (arg1 == null || arg2 == null) support.sendUsage(actor, root + " transfer", root + " transfer <channel> <player>");
                else handleTransfer(actor, arg1, arg2);
            }
            case "visibility" -> {
                if (arg1 == null) support.sendUsage(actor, root + " visibility", root + " visibility <channel>");
                else handleVisibility(actor, arg1);
            }
            case "password" -> {
                if (arg1 == null) support.sendUsage(actor, root + " password", root + " password <channel> [password]");
                else handlePassword(actor, arg1, arg2);
            }
            case "info" -> {
                if (arg1 == null) support.sendUsage(actor, root + " info", root + " info <channel>");
                else handleInfo(actor, arg1);
            }
            case "chat" -> {
                if (arg1 == null) support.sendUsage(actor, root + " chat", root + " chat <channel> [message]");
                else handleChat(actor, arg1, SocialCommandSupport.joinArgs(arg2, rest));
            }
            case "voice" -> {
                if (arg1 == null) support.sendUsage(actor, root + " voice", root + " voice <channel>");
                else handleVoice(actor, arg1);
            }
            case "list" -> handleList(actor, root, SocialCommandSupport.parsePageOrInvalid(arg1));
            default -> support.sendUsage(actor, root, root + " <create|rename|join|leave|delete|invite|kick|mute|promote|demote|transfer|visibility|password|info|list|chat|voice>");
        }
    }

    private void handleCreate(FPlayer actor, String name, String tag, String password) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            var res = support.core.channels().createChannel(actor.uuid(), actor.name(), name, tag, password, true);
            int maxLen = Math.min(Math.max(2, support.core.featureConfig().maxChannelNameLength()), ChannelService.MAX_SQL_NAME_LENGTH);
            switch (res.status()) {
                case SUCCESS -> {
                    if (support.sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_CHANNEL)) {
                        support.setPulseChatMode(actor, ChatMode.CHANNEL, res.channel().name());
                    }
                    support.sender.sendSystem(actor, loc -> loc.channel().created(),
                            Map.of("channel", res.channel().name(), "tag", res.channel().tag()));
                }
                case INVALID_NAME -> support.sender.sendSystem(actor, loc -> loc.channel().invalidName(),
                        Map.of("max", String.valueOf(maxLen)));
                case ALREADY_EXISTS -> support.sender.sendSystem(actor, loc -> loc.channel().alreadyExists(), Map.of("channel", name));
                case MAX_CHANNELS_OWNED -> support.sender.sendSystem(actor, loc -> loc.channel().limitReached(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleRename(FPlayer actor, String oldName, String newName, String newTag) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            String previousDisplay = support.core.channels().getChannel(oldName)
                    .map(CustomChannel::name)
                    .orElse(oldName);
            var res = support.core.channels().renameChannel(actor.uuid(), oldName, newName, newTag);
            int maxLen = Math.min(Math.max(2, support.core.featureConfig().maxChannelNameLength()), ChannelService.MAX_SQL_NAME_LENGTH);
            switch (res.status()) {
                case SUCCESS -> {
                    support.voiceBridge().onChannelRenamed(res.channel());
                    support.sender.sendSystem(actor, loc -> loc.channel().renamed(),
                            Map.of(
                                    "old_channel", previousDisplay,
                                    "channel", res.channel().name(),
                                    "tag", res.channel().tag()
                            ));
                }
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", oldName));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case INVALID_NAME -> support.sender.sendSystem(actor, loc -> loc.channel().invalidName(),
                        Map.of("max", String.valueOf(maxLen)));
                case ALREADY_EXISTS -> support.sender.sendSystem(actor, loc -> loc.channel().alreadyExists(), Map.of("channel", newName));
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleJoin(FPlayer actor, String name, String password) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            boolean admin = support.permissionChecker.check(actor, support.permissionConfig.get().safeAdmin());
            var res = support.core.channels().joinChannel(actor.uuid(), actor.name(), name, password, admin);
            switch (res.status()) {
                case SUCCESS -> {
                    if (support.sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_CHANNEL)) {
                        support.setPulseChatMode(actor, ChatMode.CHANNEL, res.channel().name());
                    }
                    support.sender.sendSystem(actor, loc -> loc.channel().joined(), Map.of("channel", res.channel().name()));
                }
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case ALREADY_MEMBER -> support.sender.sendSystem(actor, loc -> loc.channel().alreadyMember(), Map.of("channel", name));
                case WRONG_PASSWORD -> support.sender.sendSystem(actor, loc -> loc.channel().wrongPassword(), Map.of("channel", name));
                case PRIVATE_CHANNEL -> support.sender.sendSystem(actor, loc -> loc.channel().privateChannel(), Map.of("channel", name));
                case CHANNEL_FULL -> support.sender.sendSystem(actor, loc -> loc.channel().limitReached(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleLeave(FPlayer actor, String name) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            var res = support.core.channels().leaveChannel(actor.uuid(), name);
            switch (res.status()) {
                case SUCCESS -> {
                    support.clearChannelChatForMember(actor.uuid(), res.channel().name());
                    support.voiceBridge().onChannelMemberRemoved(actor.uuid(), res.channel().id());
                    support.sender.sendSystem(actor, loc -> loc.channel().left(), Map.of("channel", res.channel().name()));
                }
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case NOT_MEMBER -> support.sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", name));
                case OWNER_CANNOT_LEAVE -> support.sender.sendSystem(actor, loc -> loc.channel().ownerCannotLeave(), Map.of("channel", name));
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleDelete(FPlayer actor, String name) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            boolean admin = support.permissionChecker.check(actor, support.permissionConfig.get().safeAdmin());
            var res = support.core.channels().deleteChannel(actor.uuid(), name, admin);
            switch (res.status()) {
                case SUCCESS -> {
                    String deletedName = res.channel().name();
                    for (UUID memberUuid : res.channel().members().keySet()) {
                        support.clearChannelChatForMember(memberUuid, deletedName);
                    }
                    support.voiceBridge().onChannelDeleted(res.channel().id());
                    support.sender.sendSystem(actor, loc -> loc.channel().deleted(), Map.of("channel", deletedName));
                }
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleInvite(FPlayer actor, String channelName, String targetName) {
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
            var res = support.core.channels().inviteMember(actor.uuid(), actor.name(), channelName, target.uuid());
            switch (res.status()) {
                case SUCCESS -> {
                    support.sender.sendSystem(actor, loc -> loc.channel().invited(),
                            Map.of("target", target.name(), "channel", res.channel().name()));
                    if (support.isLocalPlayer(target)) {
                        support.sender.sendNotify(target, loc -> loc.channel().inviteReceived(),
                                Map.of("sender", actor.name(), "channel", res.channel().name()));
                    }
                }
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case ALREADY_MEMBER -> support.sender.sendSystem(actor, loc -> loc.channel().alreadyMember(), Map.of("channel", channelName));
                case CHANNEL_FULL -> support.sender.sendSystem(actor, loc -> loc.channel().limitReached(), Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case FEATURE_DISABLED -> support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                default -> {}
            }
        });
    }

    private void handleKick(FPlayer actor, String channelName, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.channels().kickMember(actor.uuid(), channelName, targetUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    String resolvedName = support.core.friends().resolveName(targetUuid);
                    support.clearChannelChatForMember(targetUuid, res.channel().name());
                    support.voiceBridge().onChannelMemberRemoved(targetUuid, res.channel().id());
                    support.sender.sendSystem(actor, loc -> loc.channel().kicked(),
                            Map.of("target", resolvedName, "channel", res.channel().name()));
                    FPlayer kicked = support.fPlayerService.getFPlayer(targetUuid);
                    if (support.isLocalPlayer(kicked)) {
                        support.sender.sendNotify(kicked, loc -> loc.channel().kicked(),
                                Map.of("target", kicked.name(), "channel", res.channel().name()));
                    }
                }
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> support.sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleMute(FPlayer actor, String channelName, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.channels().toggleMuteMember(actor.uuid(), channelName, targetUuid);
            switch (res.status()) {
                case SUCCESS -> {
                    String resolvedName = support.core.friends().resolveName(targetUuid);
                    if (res.targetMuted()) {
                        support.voiceBridge().onChannelMemberRemoved(targetUuid, res.channel().id());
                    }
                    Function<SocialLocalization, String> msg = res.targetMuted()
                            ? loc -> loc.channel().muted()
                            : loc -> loc.channel().unmuted();
                    Map<String, String> params = Map.of("target", resolvedName, "channel", res.channel().name());
                    support.sender.sendSystem(actor, msg, params);
                    FPlayer target = support.fPlayerService.getFPlayer(targetUuid);
                    if (support.isLocalPlayer(target)) {
                        support.sender.sendNotify(target, msg, params);
                    }
                }
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> support.sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleVisibility(FPlayer actor, String channelName) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            var res = support.core.channels().toggleVisibility(actor.uuid(), channelName);
            switch (res.status()) {
                case SUCCESS -> support.sender.sendSystem(actor,
                        res.channel().isPublic() ? loc -> loc.channel().visibilityPublic() : loc -> loc.channel().visibilityPrivate(),
                        Map.of("channel", res.channel().name()));
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleRole(FPlayer actor, String channelName, String targetName, ChannelRole newRole) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.channels().setMemberRole(actor.uuid(), channelName, targetUuid, newRole);
            switch (res.status()) {
                case SUCCESS -> support.sender.sendSystem(actor,
                        newRole == ChannelRole.MODERATOR ? loc -> loc.channel().promoted() : loc -> loc.channel().demoted(),
                        Map.of("target", support.core.friends().resolveName(targetUuid), "channel", res.channel().name()));
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> support.sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case INVALID_ROLE_CHANGE, SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.party().invalidRoleChange(), Map.of());
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleTransfer(FPlayer actor, String channelName, String targetName) {
        support.withResolvedTarget(actor, targetName, targetUuid -> {
            var res = support.core.channels().transferOwner(actor.uuid(), channelName, targetUuid);
            switch (res.status()) {
                case SUCCESS -> support.sender.sendSystem(actor, loc -> loc.channel().ownerTransferred(),
                        Map.of("target", support.core.friends().resolveName(targetUuid), "channel", res.channel().name()));
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                case NOT_MEMBER -> support.sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channelName));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case MAX_CHANNELS_OWNED -> support.sender.sendSystem(actor, loc -> loc.channel().limitReached(), Map.of());
                case SELF_NOT_ALLOWED -> support.sender.sendSystem(actor, loc -> loc.friend().selfError(), Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleInfo(FPlayer actor, String channelName) {
        support.runAsync(() -> {
            Optional<CustomChannel> opt = support.core.channels().getChannel(channelName);
            if (opt.isEmpty()) {
                support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                return;
            }
            CustomChannel ch = opt.get();
            if (!ch.isPublic() && !ch.isMember(actor.uuid())
                    && !support.permissionChecker.check(actor, support.permissionConfig.get().safeAdmin())) {
                support.sender.sendSystem(actor, loc -> loc.channel().privateChannel(), Map.of("channel", ch.name()));
                return;
            }
            SocialLocalization loc = support.sender.localization(actor);
            String ownerName = ch.member(ch.ownerUuid()).map(ChannelMember::name)
                    .orElseGet(() -> support.core.friends().resolveName(ch.ownerUuid()));
            String visibility = (ch.isPublic() ? loc.labels().visibilityPublic() : loc.labels().visibilityPrivate())
                    + (ch.hasPassword() ? " (" + loc.labels().visibilityPassword() + ")" : "");
            String memberList = ch.members().values().stream()
                    .map(m -> {
                        String safeName = PulseMessageSender.escapeMiniMessage(m.name());
                        String rolePart = m.role() == ChannelRole.MEMBER ? "" : " " + SocialCommandSupport.formatChannelRole(loc, m.role());
                        String mutedPart = m.muted() ? loc.labels().mutedTag() : "";
                        String voicePart = support.voiceBridge().isPlayerInVoiceGroup(m.uuid(), ch.id())
                                && loc.labels().voiceTag() != null
                                ? loc.labels().voiceTag()
                                : "";
                        return "<fcolor:2>" + safeName + rolePart + mutedPart + voicePart;
                    })
                    .collect(Collectors.joining("<fcolor:1>, "));

            String rendered = PulseMessageSender.applyPlaceholders(
                    loc.channel().infoFormat(),
                    Map.of(
                            "channel", ch.name(),
                            "tag", ch.tag(),
                            "owner", ownerName,
                            "visibility", visibility,
                            "size", String.valueOf(ch.members().size())
                    ),
                    Map.of("members", memberList)
            );
            support.sender.sendFormatted(actor, rendered, TagResolver.empty());
        });
    }

    private void handlePassword(FPlayer actor, String name, String password) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            var res = support.core.channels().setPassword(actor.uuid(), name, password);
            switch (res.status()) {
                case SUCCESS -> support.sender.sendSystem(actor, loc -> loc.channel().passwordUpdated(), Map.of("channel", res.channel().name()));
                case NOT_FOUND -> support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", name));
                case NO_PERMISSION -> support.sender.sendSystem(actor, SocialLocalization::noPermission, Map.of());
                case STORAGE_ERROR -> support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                default -> {}
            }
        });
    }

    private void handleList(FPlayer actor, String root, int page) {
        support.runAsync(() -> {
            List<CustomChannel> list = support.core.channels().getPublicChannels();
            if (list.isEmpty()) {
                support.sender.sendSystem(actor, loc -> loc.channel().listEmpty(), Map.of());
                return;
            }
            SocialLocalization loc = support.sender.localization(actor);
            String header = PulseMessageSender.applyPlaceholders(
                    loc.channel().listHeader(),
                    Map.of("count", String.valueOf(list.size()))
            );
            PaginatedListRenderer.send(
                    support, actor, list, page,
                    support.commandConfig.get().safeChannel().safePerPage(),
                    header, loc.channel().listFooter(), "/" + root + " list",
                    (i, ch) -> {
                        String template;
                        if (!actor.isConsole() && ch.isMember(actor.uuid())) {
                            template = loc.channel().listLineJoined();
                        } else if (ch.hasPassword()) {
                            template = loc.channel().listLinePassword();
                        } else {
                            template = loc.channel().listLineJoin();
                        }
                        String line = PulseMessageSender.applyPlaceholders(
                                template,
                                Map.of(
                                        "channel", ch.name(),
                                        "tag", ch.tag(),
                                        "size", String.valueOf(ch.members().size())
                                )
                        );
                        return PaginatedListRenderer.RenderedLine.plain(line);
                    }
            );
        });
    }

    private void handleChat(FPlayer actor, String channelName, String message) {
        if (actor.isConsole()) return;
        if (message == null || message.isBlank()) {
            support.runAsync(() -> {
                Optional<CustomChannel> ch = support.core.channels().getChannel(channelName);
                if (ch.isEmpty()) {
                    support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                    return;
                }
                if (!ch.get().isMember(actor.uuid())) {
                    support.sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", ch.get().name()));
                    return;
                }
                SocialSettings current = support.core.friends().getSettings(actor.uuid(), actor.name());
                boolean alreadySameChannel = support.isPulseChatActive(actor, PulseChatRegistrar.CHAT_CHANNEL,
                        current.chatMode() == ChatMode.CHANNEL)
                        && ch.get().name().equalsIgnoreCase(current.activeChannelName());
                if (!alreadySameChannel
                        && (!support.core.featureConfig().channelsEnabled()
                        || !support.sender.isNativeChatEnabled(PulseChatRegistrar.CHAT_CHANNEL))) {
                    support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                    return;
                }
                ChatMode next = alreadySameChannel ? ChatMode.DEFAULT : ChatMode.CHANNEL;
                support.setPulseChatMode(actor, next, ch.get().name());
                SocialLocalization loc = support.sender.localization(actor);
                support.sender.sendSystem(actor, SocialLocalization::chatModeSet,
                        Map.of("mode", SocialCommandSupport.formatChatMode(loc, next, ch.get().name())));
            });
            return;
        }
        support.runAsync(() -> support.chatDispatcher.sendChannelChat(actor, channelName, message));
    }

    private void handleVoice(FPlayer actor, String channelName) {
        if (actor.isConsole()) return;
        support.runAsync(() -> {
            if (!support.core.featureConfig().channelsEnabled()) {
                support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                return;
            }
            Optional<CustomChannel> chOpt = support.core.channels().getChannel(channelName);
            if (chOpt.isEmpty()) {
                support.sender.sendSystem(actor, loc -> loc.channel().notFound(), Map.of("channel", channelName));
                return;
            }
            CustomChannel channel = chOpt.get();
            ChannelMember membership = channel.member(actor.uuid()).orElse(null);
            if (membership == null) {
                support.sender.sendSystem(actor, loc -> loc.channel().notMember(), Map.of("channel", channel.name()));
                return;
            }
            if (membership.muted()) {
                support.sender.sendSystem(actor, loc -> loc.channel().youAreMuted(), Map.of("channel", channel.name()));
                return;
            }
            switch (support.voiceBridge().toggleChannelVoice(actor.uuid(), channel)) {
                case CONNECTED -> support.sender.sendSystem(actor, loc -> loc.channel().voiceJoined(), Map.of("channel", channel.name()));
                case DISCONNECTED -> support.sender.sendSystem(actor, loc -> loc.channel().voiceLeft(), Map.of("channel", channel.name()));
                case PLAYER_NOT_CONNECTED -> support.sender.sendSystem(actor, SocialLocalization::voiceNotConnected, Map.of());
                case UNAVAILABLE -> support.sender.sendSystem(actor, SocialLocalization::voiceUnavailable, Map.of());
            }
        });
    }
}
