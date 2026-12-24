package org.misqzy.flectonesocial.common.domain;

/**
 * Role inside a player-created custom channel/room.
 */
public enum ChannelRole {
    OWNER(3),
    MODERATOR(2),
    MEMBER(1);

    private final int weight;

    ChannelRole(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }

    public boolean canModerate() {
        return weight >= MODERATOR.weight;
    }

    public boolean canManage(ChannelRole targetRole) {
        return this.weight > targetRole.weight && this.weight >= MODERATOR.weight;
    }
}
