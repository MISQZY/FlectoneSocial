package org.misqzy.flectonesocial.bukkit.integration;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.misqzy.flectonesocial.bukkit.BuildVersion;
import org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * PlaceholderAPI expansion exposing FlectoneSocial state:
 * <ul>
 *     <li>{@code %flectonesocial_friends_count%}</li>
 *     <li>{@code %flectonesocial_friends_online%}</li>
 *     <li>{@code %flectonesocial_party_in%}</li>
 *     <li>{@code %flectonesocial_party_name%}</li>
 *     <li>{@code %flectonesocial_party_size%}</li>
 *     <li>{@code %flectonesocial_party_leader%}</li>
 *     <li>{@code %flectonesocial_channel%}</li>
 *     <li>{@code %flectonesocial_channel_tag%}</li>
 *     <li>{@code %flectonesocial_chat_mode%}</li>
 * </ul>
 */
public final class PlaceholderAPIHook extends PlaceholderExpansion {

    private final FlectoneSocialAPI api;

    public PlaceholderAPIHook(FlectoneSocialAPI api) {
        this.api = api;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "flectonesocial";
    }

    @Override
    public @NotNull String getAuthor() {
        return "MISQZY";
    }

    @Override
    public @NotNull String getVersion() {
        return BuildVersion.VERSION;
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        if (player == null) return "";
        return resolve(player.getUniqueId(), params);
    }

    public String resolve(UUID uuid, String rawParams) {
        if (uuid == null || rawParams == null) return "";
        String key = rawParams.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "friends_count" -> String.valueOf(api.getFriends(uuid).size());
            case "friends_online" -> String.valueOf(api.getOnlineFriendsCount(uuid));
            case "party_in" -> String.valueOf(api.getParty(uuid).isPresent());
            case "party_name" -> api.getParty(uuid).map(Party::name).orElse("");
            case "party_size" -> api.getParty(uuid).map(p -> String.valueOf(p.size())).orElse("0");
            case "party_leader" -> api.getParty(uuid)
                    .flatMap(Party::leader)
                    .map(PartyMember::name)
                    .orElse("");
            case "channel" -> api.getActiveChannelName(uuid).orElse("");
            case "channel_tag" -> api.getActiveChannelName(uuid)
                    .flatMap(api::getChannel)
                    .map(CustomChannel::tag)
                    .orElse("");
            case "chat_mode" -> api.getChatMode(uuid).name();
            default -> null;
        };
    }
}
