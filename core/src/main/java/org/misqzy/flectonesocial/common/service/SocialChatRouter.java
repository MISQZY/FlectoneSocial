package org.misqzy.flectonesocial.common.service;

import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.SocialSettings;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Resolves whether a raw outgoing chat message should be routed into Party, Friends,
 * or a Custom Channel based on message prefix triggers or the player's toggled {@link ChatMode}.
 *
 * <p>Uses strictly non-blocking cached lookups so chat threads never execute SQL queries.</p>
 */
public final class SocialChatRouter {

    public record RouteDecision(ChatMode targetMode, String channelName, String strippedMessage) {}

    private final Supplier<SocialFeatureConfig> configSupplier;
    private final FriendService friendService;
    private final ChannelService channelService;

    public SocialChatRouter(Supplier<SocialFeatureConfig> configSupplier,
                            FriendService friendService,
                            ChannelService channelService) {
        this.configSupplier = configSupplier;
        this.friendService = friendService;
        this.channelService = channelService;
    }

    /**
     * Resolves explicit prefix triggers ({@code @p}, {@code @f}, {@code #<channel>}) only,
     * ignoring toggled {@link ChatMode}. Used when FlectonePulse already matched a non-social
     * native chat (e.g. {@code global} or {@code local} via {@code /chatsetting}).
     */
    public Optional<RouteDecision> resolveTriggerOnly(String rawMessage) {
        return resolveTriggerOnly(null, rawMessage);
    }

    /**
     * Resolves explicit prefix triggers for {@code senderUuid}. Channel triggers ({@code #<name> <msg>})
     * only match when the channel name immediately follows the trigger (no leading whitespace) and,
     * when {@code senderUuid != null}, the sender is actually a member of that channel.
     */
    public Optional<RouteDecision> resolveTriggerOnly(UUID senderUuid, String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) return Optional.empty();
        SocialFeatureConfig cfg = configSupplier.get();

        String partyTrigger = cfg.partyChatTrigger();
        if (cfg.partiesEnabled() && isNonEmpty(partyTrigger) && startsWithTrigger(rawMessage, partyTrigger)) {
            String stripped = rawMessage.substring(partyTrigger.length()).trim();
            if (!stripped.isEmpty()) {
                return Optional.of(new RouteDecision(ChatMode.PARTY, null, stripped));
            }
        }

        String friendTrigger = cfg.friendChatTrigger();
        if (cfg.friendsEnabled() && isNonEmpty(friendTrigger) && startsWithTrigger(rawMessage, friendTrigger)) {
            String stripped = rawMessage.substring(friendTrigger.length()).trim();
            if (!stripped.isEmpty()) {
                return Optional.of(new RouteDecision(ChatMode.FRIENDS, null, stripped));
            }
        }

        String channelTrigger = cfg.channelChatTrigger();
        if (cfg.channelsEnabled() && isNonEmpty(channelTrigger)
                && rawMessage.startsWith(channelTrigger)
                && rawMessage.length() > channelTrigger.length()
                && !Character.isWhitespace(rawMessage.charAt(channelTrigger.length()))) {
            String rest = rawMessage.substring(channelTrigger.length());
            int spaceIdx = rest.indexOf(' ');
            if (spaceIdx > 0) {
                String maybeChannel = rest.substring(0, spaceIdx).trim();
                String body = rest.substring(spaceIdx + 1).trim();
                // Only hijack #<word> messages if <word> matches a channel the sender actually belongs to
                if (!maybeChannel.isEmpty() && !body.isEmpty()
                        && (channelService == null || channelService.getChannel(maybeChannel)
                                .filter(ch -> senderUuid == null || ch.isMember(senderUuid))
                                .isPresent())) {
                    return Optional.of(new RouteDecision(ChatMode.CHANNEL, maybeChannel, body));
                }
            }
        }

        return Optional.empty();
    }

    public Optional<RouteDecision> resolve(UUID senderUuid, String senderName, String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) return Optional.empty();

        // 1. Explicit prefix triggers take precedence over toggled chat mode
        Optional<RouteDecision> triggerDecision = resolveTriggerOnly(senderUuid, rawMessage);
        if (triggerDecision.isPresent()) {
            return triggerDecision;
        }

        // 2. Fallback to player's cached ChatMode (never hits SQL on chat thread)
        SocialFeatureConfig cfg = configSupplier.get();
        SocialSettings settings = friendService.getCachedSettings(senderUuid).orElse(null);
        if (settings == null) return Optional.empty();

        return switch (settings.chatMode()) {
            case DEFAULT -> Optional.empty();
            case PARTY -> cfg.partiesEnabled()
                    ? Optional.of(new RouteDecision(ChatMode.PARTY, null, rawMessage))
                    : Optional.empty();
            case FRIENDS -> cfg.friendsEnabled()
                    ? Optional.of(new RouteDecision(ChatMode.FRIENDS, null, rawMessage))
                    : Optional.empty();
            case CHANNEL -> (cfg.channelsEnabled() && settings.activeChannelName() != null)
                    ? Optional.of(new RouteDecision(ChatMode.CHANNEL, settings.activeChannelName(), rawMessage))
                    : Optional.empty();
        };
    }

    private static boolean isNonEmpty(String s) {
        return s != null && !s.isBlank();
    }

    private static boolean startsWithTrigger(String message, String trigger) {
        if (!message.startsWith(trigger)) return false;
        return message.length() > trigger.length() && Character.isWhitespace(message.charAt(trigger.length()));
    }
}
