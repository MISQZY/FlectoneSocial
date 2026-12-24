package org.misqzy.flectonesocial.common.config;

/**
 * Feature limits, chat triggers, and moderation/privacy hooks synchronized from
 * FlectonePulse's {@code config.yml} ({@code addons.flectonesocial}).
 */
public record SocialFeatureConfig(
        boolean friendsEnabled,
        int maxFriends,
        long friendRequestExpireSeconds,
        boolean friendJoinQuitNotify,
        boolean partiesEnabled,
        int maxPartySize,
        long partyInviteExpireSeconds,
        long partyDisbandEmptySeconds,
        boolean channelsEnabled,
        int maxChannelsPerPlayer,
        int maxChannelMembers,
        int maxChannelNameLength,
        int maxChannelTagLength,
        long channelInviteExpireSeconds,
        String partyChatTrigger,
        String friendChatTrigger,
        String channelChatTrigger,
        boolean proxySyncEnabled,
        boolean respectMutes,
        boolean respectIgnores,
        boolean respectVanish,
        boolean spySocialChat
) {

    public static SocialFeatureConfig defaults() {
        return new SocialFeatureConfig(
                true, 50, 120L, true,
                true, 8, 60L, 120L,
                true, 3, 50, 20, 8, 60L,
                "@p", "@f", "#",
                true,
                true, true, true, true
        );
    }
}
