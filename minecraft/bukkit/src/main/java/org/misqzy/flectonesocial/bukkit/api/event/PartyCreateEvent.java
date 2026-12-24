package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.Party;

/**
 * Fired when a new party is created.
 * <p>May be called either synchronously or asynchronously depending on caller context; inspect {@link #isAsynchronous()}.</p>
 */
public final class PartyCreateEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Party party;

    public PartyCreateEvent(Party party) {
        super(!Bukkit.isPrimaryThread());
        this.party = party;
    }

    public Party getParty() { return party; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
