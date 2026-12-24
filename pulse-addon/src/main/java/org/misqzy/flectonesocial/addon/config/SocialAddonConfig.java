package org.misqzy.flectonesocial.addon.config;

import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;

import java.util.List;

/**
 * Addon config section registered into FlectonePulse's {@code config.yml} under {@code addons.flectonesocial}.
 */
public record SocialAddonConfig(
        boolean enable,
        boolean proxySync,
        Moderation moderation,
        Limits limits,
        Friends friends,
        Parties parties,
        Channels channels
) {

    public record Moderation(
            boolean respectMutes,
            boolean respectIgnores,
            boolean respectVanish,
            boolean spySocialChat
    ) {}

    public record Limits(
            List<Integer> friendsTiers,
            List<Integer> partySizeTiers,
            List<Integer> channelsTiers
    ) {
        public List<Integer> safeFriendsTiers() {
            return (friendsTiers == null || friendsTiers.isEmpty())
                    ? List.of(10, 25, 50, 75, 100, 150, 200, 300, 500)
                    : friendsTiers;
        }

        public List<Integer> safePartySizeTiers() {
            return (partySizeTiers == null || partySizeTiers.isEmpty())
                    ? List.of(4, 6, 8, 10, 12, 16, 20, 32)
                    : partySizeTiers;
        }

        public List<Integer> safeChannelsTiers() {
            return (channelsTiers == null || channelsTiers.isEmpty())
                    ? List.of(1, 2, 3, 5, 10, 15, 25)
                    : channelsTiers;
        }
    }

    public record Friends(
            boolean enable,
            int maxFriends,
            long requestExpireSeconds,
            boolean joinQuitNotify,
            String chatTrigger
    ) {}

    public record Parties(
            boolean enable,
            int maxSize,
            long inviteExpireSeconds,
            long disbandEmptySeconds,
            String chatTrigger
    ) {}

    public record Channels(
            boolean enable,
            int maxPerPlayer,
            int maxMembers,
            int maxNameLength,
            int maxTagLength,
            String chatTrigger
    ) {}

    public Limits safeLimits() {
        return limits != null ? limits : new Limits(null, null, null);
    }

    public SocialFeatureConfig toFeatureConfig() {
        Moderation m = moderation != null ? moderation : new Moderation(true, true, true, true);
        Friends f = friends != null ? friends : new Friends(true, 50, 120L, true, "@f");
        Parties p = parties != null ? parties : new Parties(true, 8, 60L, 120L, "@p");
        Channels c = channels != null ? channels : new Channels(true, 3, 50, 20, 8, "#");
        return new SocialFeatureConfig(
                f.enable(), f.maxFriends(), f.requestExpireSeconds(), f.joinQuitNotify(),
                p.enable(), p.maxSize(), p.inviteExpireSeconds(), p.disbandEmptySeconds(),
                c.enable(), c.maxPerPlayer(), c.maxMembers(), c.maxNameLength(), c.maxTagLength(),
                p.chatTrigger(), f.chatTrigger(), c.chatTrigger(),
                proxySync,
                m.respectMutes(), m.respectIgnores(), m.respectVanish(), m.spySocialChat()
        );
    }
}
