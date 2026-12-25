package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.library.cloud.cloud.context.CommandContext;
import net.flectone.pulse.library.cloud.cloud.context.CommandInput;
import net.flectone.pulse.library.cloud.cloud.suggestion.BlockingSuggestionProvider;
import net.flectone.pulse.library.cloud.cloud.suggestion.Suggestion;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.parser.player.PlayerParser;
import org.misqzy.flectonesocial.common.domain.ChannelInvite;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyInvite;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.lower;
import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.matches;
import static org.misqzy.flectonesocial.addon.command.SocialCommandSupport.prefixOf;

/**
 * Cache-only Cloud/Brigadier tab-completion suggestion providers for all FlectoneSocial commands
 * (zero SQL I/O on tab-complete).
 */
final class SocialSuggestionProvider {

    @FunctionalInterface
    interface ActionVisibility {
        boolean isAllowed(FPlayer actor, String action);
    }

    private final SocialCommandSupport support;
    private final PlayerParser playerParser;

    SocialSuggestionProvider(SocialCommandSupport support, PlayerParser playerParser) {
        this.support = support;
        this.playerParser = playerParser;
    }

    BlockingSuggestionProvider<FPlayer> actionSuggestions(List<String> actions, ActionVisibility filter) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            String prefix = prefixOf(input.lastRemainingToken());
            return actions.stream()
                    .filter(a -> filter == null || filter.isAllowed(actor, a))
                    .filter(a -> matches(a, prefix))
                    .map(Suggestion::suggestion)
                    .toList();
        };
    }

    BlockingSuggestionProvider<FPlayer> friendArgs(String typePrompt) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String remaining = input.remainingInput();
            if (remaining.indexOf(' ') >= 0) return List.of();
            String action = lower(ctx.getOrDefault(typePrompt, ""));
            String prefix = prefixOf(remaining);
            List<String> values = switch (action) {
                case "add" -> listOnlinePlayers(ctx, input, actor, prefix);
                case "accept", "deny" -> listIncomingRequestSenders(actor, prefix);
                case "cancel" -> listOutgoingRequestTargets(actor, prefix);
                case "remove" -> listFriendNames(actor, prefix);
                case "toggle" -> List.of("requests", "notify", "party", "voice").stream()
                        .filter(o -> matches(o, prefix)).toList();
                case "list" -> pageSuggestions(support.core.friends().getCachedFriendUuids(actor.uuid()).size(),
                        support.commandConfig.get().safeFriend().safePerPage(), prefix);
                case "requests" -> {
                    int total = support.core.friends().getCachedIncomingRequests(actor.uuid()).size()
                            + support.core.friends().getCachedOutgoingRequests(actor.uuid()).size();
                    yield pageSuggestions(total, support.commandConfig.get().safeFriend().safePerPage(), prefix);
                }
                default -> List.of();
            };
            return toSuggestions(values);
        };
    }

    BlockingSuggestionProvider<FPlayer> partyArgs(String typePrompt) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String remaining = input.remainingInput();
            if (remaining.indexOf(' ') >= 0) return List.of();
            String action = lower(ctx.getOrDefault(typePrompt, ""));
            String prefix = prefixOf(remaining);
            List<String> values = switch (action) {
                case "invite" -> listOnlinePlayers(ctx, input, actor, prefix);
                case "accept" -> listPartyInviters(actor, prefix);
                case "join" -> listOpenPartyLeaders(actor, prefix);
                case "kick", "transfer" -> listPartyMembers(actor, prefix, m -> true);
                case "promote" -> listPartyMembers(actor, prefix, m -> m.role() == PartyRole.MEMBER);
                case "demote" -> listPartyMembers(actor, prefix, m -> m.role() == PartyRole.MODERATOR);
                case "list" -> support.core.parties().getPartyOf(actor.uuid())
                        .map(p -> pageSuggestions(p.size(), support.commandConfig.get().safeParty().safePerPage(), prefix))
                        .orElse(List.of());
                default -> List.of();
            };
            return toSuggestions(values);
        };
    }

    BlockingSuggestionProvider<FPlayer> channelArgs(String typePrompt) {
        return (ctx, input) -> {
            FPlayer actor = ctx.sender();
            if (actor.isConsole()) return List.of();
            String action = lower(ctx.getOrDefault(typePrompt, ""));
            String remaining = input.remainingInput();
            int firstSpace = remaining.indexOf(' ');

            if (firstSpace < 0) {
                String prefix = prefixOf(remaining);
                List<String> values = switch (action) {
                    case "join" -> listJoinableChannels(actor, prefix);
                    case "leave", "chat", "voice" -> listJoinedChannels(actor, prefix);
                    case "info" -> listInfoChannels(actor, prefix);
                    case "delete", "rename", "invite", "kick", "mute", "promote", "demote", "transfer", "visibility", "password" ->
                            listModeratedChannels(actor, prefix);
                    case "list" -> pageSuggestions(support.core.channels().getPublicChannels().size(),
                            support.commandConfig.get().safeChannel().safePerPage(), prefix);
                    default -> List.of();
                };
                return toSuggestions(values);
            }

            String channelName = remaining.substring(0, firstSpace);
            String afterFirst = remaining.substring(firstSpace + 1);
            if (afterFirst.indexOf(' ') >= 0) return List.of();
            String prefix = prefixOf(afterFirst);
            String head = channelName + " ";

            List<String> secondValues = switch (action) {
                case "invite" -> listOnlinePlayers(ctx, input, actor, prefix);
                case "kick", "mute" -> listChannelMembers(actor, channelName, prefix, false, m -> true);
                case "transfer" -> listChannelMembers(actor, channelName, prefix, true, m -> true);
                case "promote" -> listChannelMembers(actor, channelName, prefix, true, m -> m.role() == ChannelRole.MEMBER);
                case "demote" -> listChannelMembers(actor, channelName, prefix, true, m -> m.role() == ChannelRole.MODERATOR);
                default -> List.of();
            };
            return secondValues.stream()
                    .map(candidate -> Suggestion.suggestion(head + candidate))
                    .toList();
        };
    }

    private List<String> listOnlinePlayers(CommandContext<FPlayer> ctx, CommandInput input,
                                           FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        if (playerParser != null) {
            for (String name : playerParser.stringSuggestions(ctx, input)) {
                if (name == null || name.isBlank() || name.equalsIgnoreCase(actor.name())) continue;
                if (matches(name, prefix)) out.add(name);
            }
            return out;
        }
        for (FPlayer fp : support.fPlayerService.getOnlineFPlayers()) {
            if (fp.isUnknown() || fp.isConsole() || fp.uuid().equals(actor.uuid())) continue;
            if (!support.canSee(actor, fp)) continue;
            String name = fp.name();
            if (name != null && matches(name, prefix)) out.add(name);
        }
        return out;
    }

    private List<String> listIncomingRequestSenders(FPlayer actor, String prefix) {
        return support.core.friends().getCachedIncomingRequests(actor.uuid()).stream()
                .map(FriendRequest::senderName)
                .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                .toList();
    }

    private List<String> listOutgoingRequestTargets(FPlayer actor, String prefix) {
        return support.core.friends().getCachedOutgoingRequests(actor.uuid()).stream()
                .map(FriendRequest::targetName)
                .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                .toList();
    }

    private List<String> listFriendNames(FPlayer actor, String prefix) {
        Set<UUID> friendIds = support.core.friends().getCachedFriendUuids(actor.uuid());
        if (friendIds.isEmpty()) return List.of();
        // Pure in-memory lookup (avoid FPlayerService#getFPlayer(offlineUuid) SQL queries on tab-complete)
        Map<UUID, String> onlineNames = new HashMap<>();
        List<FPlayer> online = support.fPlayerService.getOnlineFPlayers();
        if (online != null) {
            for (FPlayer fp : online) {
                if (fp != null && !fp.isUnknown() && fp.name() != null && friendIds.contains(fp.uuid())) {
                    onlineNames.put(fp.uuid(), fp.name());
                }
            }
        }
        List<String> out = new ArrayList<>(friendIds.size());
        for (UUID friendId : friendIds) {
            String name = onlineNames.get(friendId);
            if (name == null || name.isBlank()) {
                name = support.core.friends().resolveCachedName(friendId);
            }
            if (name != null && !name.isBlank() && matches(name, prefix)) out.add(name);
        }
        return out;
    }

    private List<String> listPartyInviters(FPlayer actor, String prefix) {
        return support.core.parties().getInvitesFor(actor.uuid()).stream()
                .map(PartyInvite::inviterName)
                .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                .toList();
    }

    private List<String> listOpenPartyLeaders(FPlayer actor, String prefix) {
        List<String> out = new ArrayList<>();
        for (Party party : support.core.parties().getOpenParties()) {
            if (party.isMember(actor.uuid())) continue;
            String leaderName = party.leader().map(PartyMember::name).orElse(null);
            if (leaderName != null && !leaderName.isBlank() && matches(leaderName, prefix)) {
                out.add(leaderName);
            }
        }
        return out;
    }

    private List<String> listPartyMembers(FPlayer actor, String prefix, Predicate<PartyMember> filter) {
        return support.core.parties().getPartyOf(actor.uuid())
                .map(party -> party.memberList().stream()
                        .filter(m -> !m.uuid().equals(actor.uuid()) && filter.test(m))
                        .map(PartyMember::name)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList())
                .orElse(List.of());
    }

    private List<String> listJoinableChannels(FPlayer actor, String prefix) {
        Set<String> names = new LinkedHashSet<>();
        for (CustomChannel ch : support.core.channels().getPublicChannels()) {
            if (!ch.isMember(actor.uuid()) && matches(ch.name(), prefix)) {
                names.add(ch.name());
            }
        }
        for (ChannelInvite inv : support.core.channels().getInvitesFor(actor.uuid())) {
            if (matches(inv.channelName(), prefix)) {
                names.add(inv.channelName());
            }
        }
        return List.copyOf(names);
    }

    private List<String> listJoinedChannels(FPlayer actor, String prefix) {
        return support.core.channels().getChannelsOf(actor.uuid()).stream()
                .map(CustomChannel::name)
                .filter(n -> matches(n, prefix))
                .toList();
    }

    private List<String> listInfoChannels(FPlayer actor, String prefix) {
        Set<String> names = new LinkedHashSet<>();
        for (CustomChannel ch : support.core.channels().getChannelsOf(actor.uuid())) {
            if (matches(ch.name(), prefix)) names.add(ch.name());
        }
        for (CustomChannel ch : support.core.channels().getPublicChannels()) {
            if (matches(ch.name(), prefix)) names.add(ch.name());
        }
        return List.copyOf(names);
    }

    private List<String> listModeratedChannels(FPlayer actor, String prefix) {
        boolean isAdmin = support.permissionChecker.check(actor, support.permissionConfig.get().safeAdmin());
        Collection<CustomChannel> source = isAdmin
                ? support.core.channels().getAllChannels()
                : support.core.channels().getModeratedChannelsOf(actor.uuid());
        return source.stream()
                .map(CustomChannel::name)
                .filter(name -> matches(name, prefix))
                .toList();
    }

    private List<String> listChannelMembers(FPlayer actor, String channelName, String prefix,
                                            boolean requireOwner, Predicate<ChannelMember> filter) {
        if (channelName == null || channelName.isBlank()) return List.of();
        boolean isAdmin = support.permissionChecker.check(actor, support.permissionConfig.get().safeAdmin());
        return support.core.channels().getChannel(channelName)
                .filter(ch -> {
                    if (isAdmin) return true;
                    if (requireOwner) return ch.isOwner(actor.uuid());
                    return ch.member(actor.uuid()).map(m -> m.role().canModerate()).orElse(false);
                })
                .map(ch -> ch.members().values().stream()
                        .filter(m -> !m.uuid().equals(actor.uuid()) && filter.test(m))
                        .map(ChannelMember::name)
                        .filter(name -> name != null && !name.isBlank() && matches(name, prefix))
                        .toList())
                .orElse(List.of());
    }

    private static List<String> pageSuggestions(int total, int perPage, String prefix) {
        int pages = Math.max(1, (int) Math.ceil((double) total / Math.max(1, perPage)));
        List<String> out = new ArrayList<>(pages);
        for (int i = 1; i <= pages; i++) {
            String s = String.valueOf(i);
            if (matches(s, prefix)) out.add(s);
        }
        return out;
    }

    private static List<Suggestion> toSuggestions(List<String> values) {
        return values.stream().map(Suggestion::suggestion).toList();
    }
}
