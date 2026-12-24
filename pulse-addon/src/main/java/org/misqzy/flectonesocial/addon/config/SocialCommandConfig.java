package org.misqzy.flectonesocial.addon.config;

import java.util.List;

/**
 * Addon command section registered into FlectonePulse's {@code command.yml} under {@code addons.flectonesocial}.
 */
public record SocialCommandConfig(
        boolean enable,
        List<String> friendAliases,
        List<String> friendChatAliases,
        List<String> partyAliases,
        List<String> partyChatAliases,
        List<String> channelAliases,
        List<String> channelChatAliases,
        List<String> adminAliases
) {

    public List<String> safeFriendAliases() { return safe(friendAliases, List.of("friend", "friends", "f")); }
    public List<String> safeFriendChatAliases() { return safe(friendChatAliases, List.of("fc", "fchat")); }
    public List<String> safePartyAliases() { return safe(partyAliases, List.of("party", "p")); }
    public List<String> safePartyChatAliases() { return safe(partyChatAliases, List.of("pc", "pchat")); }
    public List<String> safeChannelAliases() { return safe(channelAliases, List.of("channel", "ch", "room")); }
    public List<String> safeChannelChatAliases() { return safe(channelChatAliases, List.of("cc", "cchat")); }
    public List<String> safeAdminAliases() { return safe(adminAliases, List.of("flectonesocial", "fsocial")); }

    private static List<String> safe(List<String> list, List<String> fallback) {
        return (list == null || list.isEmpty()) ? fallback : list;
    }
}
