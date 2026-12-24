package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.Party;

import java.util.UUID;

/**
 * Fired when a party is disbanded.
 * <p>May be called either synchronously or asynchronously (e.g. automatic empty-party cleanup); inspect {@link #isAsynchronous()}.</p>
 */
public final class PartyDisbandEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Party party;
    private final UUID actorUuid;

    public PartyDisbandEvent(Party party, UUID actorUuid) {
        super(!Bukkit.isPrimaryThread());
        this.party = party;
        this.actorUuid = actorUuid;
    }

    public Party getParty() { return party; }
    public UUID getActorUuid() { return actorUuid; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
