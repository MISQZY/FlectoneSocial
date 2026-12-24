package org.misqzy.flectonesocial.bukkit.integration;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import me.clip.placeholderapi.expansion.Relational;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;
import org.misqzy.flectonesocial.bukkit.BuildVersion;
import org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * PlaceholderAPI expansion exposing FlectoneSocial state and relational placeholders:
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
 *     <li>{@code %rel_flectonesocial_same_party%} (configurable via {@code placeholders.same_party})</li>
 *     <li>{@code %rel_flectonesocial_same_party_bool%}</li>
 *     <li>{@code %rel_flectonesocial_same_friend%} (configurable via {@code placeholders.same_friend})</li>
 *     <li>{@code %rel_flectonesocial_same_friend_bool%}</li>
 * </ul>
 */
public final class PlaceholderAPIHook extends PlaceholderExpansion implements Relational {

    private final FlectoneSocialAPI api;
    private final Supplier<SocialMessageConfig> messageConfigSupplier;

    public PlaceholderAPIHook(FlectoneSocialAPI api) {
        this(api, () -> null);
    }

    public PlaceholderAPIHook(FlectoneSocialAPI api, Supplier<SocialMessageConfig> messageConfigSupplier) {
        this.api = api;
        this.messageConfigSupplier = messageConfigSupplier == null ? () -> null : messageConfigSupplier;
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

    @Override
    public @Nullable String onPlaceholderRequest(Player one, Player two, String identifier) {
        if (one == null || two == null) return "";
        return resolveRelational(one.getUniqueId(), two.getUniqueId(), identifier);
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

    public String resolveRelational(UUID viewer, UUID target, String rawIdentifier) {
        if (viewer == null || target == null || rawIdentifier == null) return "";
        String key = rawIdentifier.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "same_party" -> resolveSameParty(viewer, target);
            case "same_party_bool" -> String.valueOf(!viewer.equals(target) && api.areInSameParty(viewer, target));
            case "same_friend" -> resolveSameFriend(viewer, target);
            case "same_friend_bool" -> String.valueOf(!viewer.equals(target) && api.areFriends(viewer, target));
            default -> null;
        };
    }

    private String resolveSameParty(UUID viewer, UUID target) {
        SocialMessageConfig cfg = messageConfigSupplier.get();
        if (cfg == null) return "";
        SocialMessageConfig.SameParty sp = cfg.safePlaceholders().safeSameParty();
        if (!sp.enable()) return "";
        boolean matched = viewer.equals(target)
                ? (sp.includeSelf() && api.getParty(viewer).isPresent())
                : api.areInSameParty(viewer, target);
        return matched ? sp.safeInParty() : sp.safeNotInParty();
    }

    private String resolveSameFriend(UUID viewer, UUID target) {
        SocialMessageConfig cfg = messageConfigSupplier.get();
        if (cfg == null) return "";
        SocialMessageConfig.SameFriend sf = cfg.safePlaceholders().safeSameFriend();
        if (!sf.enable()) return "";
        boolean matched = !viewer.equals(target) && api.areFriends(viewer, target);
        return matched ? sf.safeIsFriend() : sf.safeNotFriend();
    }
}
