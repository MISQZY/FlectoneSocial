package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.CustomChannel;

import java.util.UUID;

/**
 * Fired when a player sends a message in a custom channel.
 * <p>May be called asynchronously on the chat thread; inspect {@link #isAsynchronous()}.</p>
 */
public final class ChannelMessageEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final CustomChannel channel;
    private final UUID senderUuid;
    private final String senderName;
    private final String message;

    public ChannelMessageEvent(CustomChannel channel, UUID senderUuid, String senderName, String message) {
        super(!Bukkit.isPrimaryThread());
        this.channel = channel;
        this.senderUuid = senderUuid;
        this.senderName = senderName;
        this.message = message;
    }

    public CustomChannel getChannel() { return channel; }
    public UUID getSenderUuid() { return senderUuid; }
    public String getSenderName() { return senderName; }
    public String getMessage() { return message; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
