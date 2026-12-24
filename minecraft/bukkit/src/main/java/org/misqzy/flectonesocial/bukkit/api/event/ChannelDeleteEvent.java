package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.CustomChannel;

import java.util.UUID;

/**
 * Fired when a custom channel is deleted.
 * <p>May be called asynchronously; inspect {@link #isAsynchronous()} before calling thread-confined Bukkit APIs.</p>
 */
public final class ChannelDeleteEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final CustomChannel channel;
    private final UUID actorUuid;

    public ChannelDeleteEvent(CustomChannel channel, UUID actorUuid) {
        super(!Bukkit.isPrimaryThread());
        this.channel = channel;
        this.actorUuid = actorUuid;
    }

    public CustomChannel getChannel() { return channel; }
    public UUID getActorUuid() { return actorUuid; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
