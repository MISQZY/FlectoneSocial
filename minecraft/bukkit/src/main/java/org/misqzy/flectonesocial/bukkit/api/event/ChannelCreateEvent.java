package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.CustomChannel;

/**
 * Fired when a new custom channel is created.
 * <p>May be called asynchronously; inspect {@link #isAsynchronous()} before calling thread-confined Bukkit APIs.</p>
 */
public final class ChannelCreateEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final CustomChannel channel;

    public ChannelCreateEvent(CustomChannel channel) {
        super(!Bukkit.isPrimaryThread());
        this.channel = channel;
    }

    public CustomChannel getChannel() { return channel; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
