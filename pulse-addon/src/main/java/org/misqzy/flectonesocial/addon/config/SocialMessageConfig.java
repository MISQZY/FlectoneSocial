package org.misqzy.flectonesocial.addon.config;

import net.flectone.pulse.library.jackson.annotation.JsonPropertyDescription;
import net.flectone.pulse.model.value.Destination;

/**
 * Addon message section registered into FlectonePulse's {@code message.yml} under {@code addons.flectonesocial}.
 *
 * <p>Social chat types ({@code party}, {@code friends}, {@code channel}) themselves live natively
 * under {@code message.yml → chat.types}.</p>
 */
public record SocialMessageConfig(
        boolean enable,
        @JsonPropertyDescription("Destination for command responses and lists")
        Destination destination,
        @JsonPropertyDescription("Destination for incoming invites, friend requests, and join/quit notifications")
        Destination notifyDestination,
        @JsonPropertyDescription("Optional relational tags (<same_party>, <same_friend>) and PlaceholderAPI %rel_flectonesocial_*%")
        Placeholders placeholders
) {

    public record Placeholders(
            @JsonPropertyDescription("Shown when sender and viewer are in the same party (supports <fcolor:2>, MiniMessage, or custom text)")
            SameParty sameParty,
            @JsonPropertyDescription("Shown when sender and viewer are friends (supports <fcolor:2>, MiniMessage, or custom text)")
            SameFriend sameFriend
    ) {
        public SameParty safeSameParty() {
            return sameParty != null ? sameParty : new SameParty(false, false, "<fcolor:2>", "");
        }

        public SameFriend safeSameFriend() {
            return sameFriend != null ? sameFriend : new SameFriend(false, "<fcolor:2>", "");
        }
    }

    public record SameParty(
            boolean enable,
            @JsonPropertyDescription("Whether your own messages/name also match <same_party> while in a party")
            boolean includeSelf,
            @JsonPropertyDescription("Text or tag inserted when in the same party (e.g. \"<fcolor:2>\" or \"<fcolor:2>[Группа] \")")
            String inParty,
            @JsonPropertyDescription("Text inserted when NOT in the same party")
            String notInParty
    ) {
        public String safeInParty() { return inParty == null ? "" : inParty; }
        public String safeNotInParty() { return notInParty == null ? "" : notInParty; }
    }

    public record SameFriend(
            boolean enable,
            @JsonPropertyDescription("Text or tag inserted when players are friends")
            String isFriend,
            @JsonPropertyDescription("Text inserted when players are NOT friends")
            String notFriend
    ) {
        public String safeIsFriend() { return isFriend == null ? "" : isFriend; }
        public String safeNotFriend() { return notFriend == null ? "" : notFriend; }
    }

    public Destination safeDestination() {
        return destination != null ? destination : Destination.EMPTY_CHAT;
    }

    public Destination safeNotifyDestination() {
        return notifyDestination != null ? notifyDestination : safeDestination();
    }

    public Placeholders safePlaceholders() {
        return placeholders != null ? placeholders : new Placeholders(null, null);
    }
}
