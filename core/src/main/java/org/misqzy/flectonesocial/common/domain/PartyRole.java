package org.misqzy.flectonesocial.common.domain;

/**
 * Role inside a temporary party.
 */
public enum PartyRole {
    LEADER(3),
    MODERATOR(2),
    MEMBER(1);

    private final int weight;

    PartyRole(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }

    public boolean canInvite() {
        return weight >= MODERATOR.weight;
    }

    public boolean canKick(PartyRole targetRole) {
        return this.weight > targetRole.weight && this.weight >= MODERATOR.weight;
    }
}
