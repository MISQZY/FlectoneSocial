package org.misqzy.flectonesocial.addon.bridge;

import org.misqzy.flectonesocial.addon.config.SocialMessageConfig;

import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Shared formatting logic for relational social placeholders ({@code <same_party>},
 * {@code <same_friend>}, and PlaceholderAPI {@code %rel_flectonesocial_*%}).
 */
public final class RelationalPlaceholderFormatter {

    private RelationalPlaceholderFormatter() {}

    public static String formatSameParty(SocialMessageConfig cfg,
                                         UUID viewer,
                                         UUID target,
                                         Predicate<UUID> hasParty,
                                         BiPredicate<UUID, UUID> areInSameParty) {
        if (cfg == null) return "";
        SocialMessageConfig.SameParty sp = cfg.safePlaceholders().safeSameParty();
        if (!sp.enable()) return "";
        if (viewer == null || target == null) return sp.safeNotInParty();

        boolean matched = viewer.equals(target)
                ? (sp.includeSelf() && hasParty.test(viewer))
                : areInSameParty.test(viewer, target);
        return matched ? sp.safeInParty() : sp.safeNotInParty();
    }

    public static String formatSameFriend(SocialMessageConfig cfg,
                                          UUID viewer,
                                          UUID target,
                                          BiPredicate<UUID, UUID> areFriends) {
        if (cfg == null) return "";
        SocialMessageConfig.SameFriend sf = cfg.safePlaceholders().safeSameFriend();
        if (!sf.enable()) return "";
        if (viewer == null || target == null || viewer.equals(target)) {
            return sf.safeNotFriend();
        }
        return areFriends.test(viewer, target) ? sf.safeIsFriend() : sf.safeNotFriend();
    }
}
