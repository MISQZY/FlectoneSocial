package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.Friendship;

import java.util.UUID;

/**
 * Fired when two players become friends.
 * <p>May be called asynchronously; inspect {@link #isAsynchronous()} before calling thread-confined Bukkit APIs.</p>
 */
public final class FriendAddEvent extends SocialBukkitEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Friendship friendship;
    private final UUID actorUuid;

    public FriendAddEvent(Friendship friendship, UUID actorUuid) {
        this.friendship = friendship;
        this.actorUuid = actorUuid;
    }

    public Friendship getFriendship() { return friendship; }
    public UUID getActorUuid() { return actorUuid; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
