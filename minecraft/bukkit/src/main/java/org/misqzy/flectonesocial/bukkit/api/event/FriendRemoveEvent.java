package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * Fired when a friendship is removed.
 * <p>May be called asynchronously; inspect {@link #isAsynchronous()} before calling thread-confined Bukkit APIs.</p>
 */
public final class FriendRemoveEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID actorUuid;
    private final UUID removedUuid;

    public FriendRemoveEvent(UUID actorUuid, UUID removedUuid) {
        super(!Bukkit.isPrimaryThread());
        this.actorUuid = actorUuid;
        this.removedUuid = removedUuid;
    }

    public UUID getActorUuid() { return actorUuid; }
    public UUID getRemovedUuid() { return removedUuid; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
