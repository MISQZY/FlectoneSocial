package org.misqzy.flectonesocial.addon.config;

import net.flectone.pulse.library.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/**
 * Addon command section registered into FlectonePulse's {@code command.yml} under {@code addons.flectonesocial}.
 */
public record SocialCommandConfig(
        boolean enable,
        @JsonPropertyDescription("Friend management command (/friend)")
        ListCommand friend,
        @JsonPropertyDescription("Party management command (/party)")
        ListCommand party,
        @JsonPropertyDescription("Custom channel management command (/channel)")
        ListCommand channel,
        @JsonPropertyDescription("Admin command (/flectonesocial)")
        SimpleCommand admin
) {

    public record ListCommand(
            List<String> aliases,
            @JsonPropertyDescription("Number of entries displayed per page in paginated lists")
            int perPage
    ) {
        public List<String> safeAliases(List<String> fallback) {
            return (aliases == null || aliases.isEmpty()) ? fallback : aliases;
        }

        public int safePerPage() {
            return perPage > 0 ? perPage : 8;
        }
    }

    public record SimpleCommand(List<String> aliases) {
        public List<String> safeAliases(List<String> fallback) {
            return (aliases == null || aliases.isEmpty()) ? fallback : aliases;
        }
    }

    public ListCommand safeFriend() {
        return friend != null ? friend : new ListCommand(List.of("friend", "friends", "f"), 8);
    }

    public ListCommand safeParty() {
        return party != null ? party : new ListCommand(List.of("party", "p"), 8);
    }

    public ListCommand safeChannel() {
        return channel != null ? channel : new ListCommand(List.of("channel", "ch", "room"), 8);
    }

    public SimpleCommand safeAdmin() {
        return admin != null ? admin : new SimpleCommand(List.of("flectonesocial", "fsocial"));
    }

    public List<String> safeFriendAliases() { return safeFriend().safeAliases(List.of("friend", "friends", "f")); }
    public List<String> safePartyAliases() { return safeParty().safeAliases(List.of("party", "p")); }
    public List<String> safeChannelAliases() { return safeChannel().safeAliases(List.of("channel", "ch", "room")); }
    public List<String> safeAdminAliases() { return safeAdmin().safeAliases(List.of("flectonesocial", "fsocial")); }
}
