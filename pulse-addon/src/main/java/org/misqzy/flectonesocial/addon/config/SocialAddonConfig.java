package org.misqzy.flectonesocial.addon.config;

import net.flectone.pulse.library.jackson.annotation.JsonPropertyDescription;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;

import java.util.List;

/**
 * Addon config section registered into FlectonePulse's {@code config.yml} under {@code addons.flectonesocial}.
 *
 * <p>Only core engine rules, limits, and moderation hooks live here. Chat definitions
 * (triggers, priorities, cooldowns, sounds, destinations) live natively in FlectonePulse's
 * {@code message.yml → chat.types}, pagination &amp; aliases live in {@code command.yml},
 * and relational message tags live in {@code message.yml}.</p>
 */
public record SocialAddonConfig(
        @JsonPropertyDescription("Master switch for FlectoneSocial")
        boolean enable,
        @JsonPropertyDescription("Synchronize friends, parties, channels, and social chat across servers via FlectonePulse Proxy/Redis")
        boolean proxySync,
        @JsonPropertyDescription("Native FlectonePulse moderation & privacy integrations")
        Moderation moderation,
        @JsonPropertyDescription("Permission-based limit tiers checked for standalone addon mode (flectonesocial.<type>.<N> / .unlimited)")
        Limits limits,
        @JsonPropertyDescription("Friends system limits and notifications")
        Friends friends,
        @JsonPropertyDescription("Party system limits and auto-disband timers")
        Parties parties,
        @JsonPropertyDescription("Player-created custom channels limits")
        Channels channels,
        @JsonPropertyDescription("Optional Simple Voice Chat integration for parties and custom channels")
        Voice voice
) {

    public record Moderation(
            @JsonPropertyDescription("Block muted players from sending party, friend, or channel chat")
            boolean respectMutes,
            @JsonPropertyDescription("Hide social chat messages from players who ignore the sender")
            boolean respectIgnores,
            @JsonPropertyDescription("Respect FlectonePulse vanish in friend lists, tab-complete, and online notifications")
            boolean respectVanish,
            @JsonPropertyDescription("Forward social chat messages to FlectonePulse /spy")
            boolean spySocialChat
    ) {}

    public record Limits(
            @JsonPropertyDescription("Checked via flectonesocial.friends.limit.<N> / .unlimited (Bukkit also reads arbitrary LuckPerms numbers)")
            List<Integer> friendsTiers,
            @JsonPropertyDescription("Checked via flectonesocial.party.size.<N> / .unlimited")
            List<Integer> partySizeTiers,
            @JsonPropertyDescription("Checked via flectonesocial.channels.limit.<N> / .unlimited")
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
            @JsonPropertyDescription("Default maximum friends per player (0 = unlimited)")
            int maxFriends,
            @JsonPropertyDescription("Seconds before an unanswered friend request expires")
            long requestExpireSeconds,
            @JsonPropertyDescription("Notify friends when a friend joins or leaves the server")
            boolean joinQuitNotify
    ) {}

    public record Parties(
            boolean enable,
            @JsonPropertyDescription("Default maximum members in a party (0 = unlimited)")
            int maxSize,
            @JsonPropertyDescription("Seconds before an unanswered party invite expires")
            long inviteExpireSeconds,
            @JsonPropertyDescription("Seconds before an all-offline party is disbanded automatically (-1 = never)")
            long disbandEmptySeconds
    ) {}

    public record Channels(
            boolean enable,
            @JsonPropertyDescription("Default maximum channels owned per player (0 = unlimited)")
            int maxPerPlayer,
            @JsonPropertyDescription("Maximum members allowed in a single channel (0 = unlimited)")
            int maxMembers,
            @JsonPropertyDescription("Maximum length of a channel name")
            int maxNameLength,
            @JsonPropertyDescription("Maximum length of a channel chat tag")
            int maxTagLength,
            @JsonPropertyDescription("Seconds before an unanswered channel invite expires")
            long inviteExpireSeconds
    ) {
        public long safeInviteExpireSeconds() {
            return inviteExpireSeconds > 0 ? inviteExpireSeconds : 60L;
        }
    }

    public record Voice(
            @JsonPropertyDescription("Enable Simple Voice Chat integration when the voicechat plugin is installed")
            boolean enable,
            @JsonPropertyDescription("Automatically connect players to their party voice group on create/join/server-switch")
            boolean autoJoinParty,
            @JsonPropertyDescription("Simple Voice Chat group type for parties and channels: OPEN, NORMAL, or ISOLATED")
            String groupType,
            @JsonPropertyDescription("Hide managed party/channel voice groups from the public Simple Voice Chat group list")
            boolean hiddenGroups
    ) {
        public String safeGroupType() {
            if (groupType == null || groupType.isBlank()) return "OPEN";
            String upper = groupType.trim().toUpperCase(java.util.Locale.ROOT);
            return switch (upper) {
                case "OPEN", "NORMAL", "ISOLATED" -> upper;
                default -> "OPEN";
            };
        }
    }

    public Limits safeLimits() {
        return limits != null ? limits : new Limits(null, null, null);
    }

    public Friends safeFriends() {
        return friends != null ? friends : new Friends(true, 50, 120L, true);
    }

    public Parties safeParties() {
        return parties != null ? parties : new Parties(true, 8, 60L, 120L);
    }

    public Channels safeChannels() {
        return channels != null ? channels : new Channels(true, 3, 50, 20, 8, 60L);
    }

    public Voice safeVoice() {
        return voice != null ? voice : new Voice(true, false, "OPEN", true);
    }

    public SocialFeatureConfig toFeatureConfig(String partyTrigger, String friendTrigger, String channelTrigger) {
        Moderation m = moderation != null ? moderation : new Moderation(true, true, true, true);
        Friends f = safeFriends();
        Parties p = safeParties();
        Channels c = safeChannels();
        return new SocialFeatureConfig(
                f.enable(), f.maxFriends(), f.requestExpireSeconds(), f.joinQuitNotify(),
                p.enable(), p.maxSize(), p.inviteExpireSeconds(), p.disbandEmptySeconds(),
                c.enable(), c.maxPerPlayer(), c.maxMembers(), c.maxNameLength(), c.maxTagLength(),
                c.safeInviteExpireSeconds(),
                partyTrigger == null ? "" : partyTrigger,
                friendTrigger == null ? "" : friendTrigger,
                channelTrigger == null ? "" : channelTrigger,
                proxySync,
                m.respectMutes(), m.respectIgnores(), m.respectVanish(), m.spySocialChat()
        );
    }
}
