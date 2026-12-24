package org.misqzy.flectonesocial.common.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Symmetric friendship between two players, canonically ordered ({@code playerA < playerB})
 * so duplicate reverse rows cannot exist.
 */
public record Friendship(
        UUID playerA,
        UUID playerB,
        long createdAtMillis
) {

    public Friendship {
        Objects.requireNonNull(playerA, "playerA");
        Objects.requireNonNull(playerB, "playerB");
        if (playerA.equals(playerB)) {
            throw new IllegalArgumentException("A player cannot be friends with themselves");
        }
        if (playerA.compareTo(playerB) > 0) {
            UUID tmp = playerA;
            playerA = playerB;
            playerB = tmp;
        }
    }

    public static Friendship of(UUID first, UUID second, long createdAtMillis) {
        return new Friendship(first, second, createdAtMillis);
    }

    public UUID other(UUID self) {
        if (playerA.equals(self)) return playerB;
        if (playerB.equals(self)) return playerA;
        throw new IllegalArgumentException("Player " + self + " is not part of this friendship");
    }

    public boolean involves(UUID uuid) {
        return playerA.equals(uuid) || playerB.equals(uuid);
    }
}
