package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.Party;

import java.util.UUID;

/**
 * Fired when a player leaves or is kicked from a party.
 * <p>May be called asynchronously; inspect {@link #isAsynchronous()} before calling thread-confined Bukkit APIs.</p>
 */
public final class PartyMemberLeaveEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Party party;
    private final UUID memberUuid;
    private final boolean kicked;

    public PartyMemberLeaveEvent(Party party, UUID memberUuid, boolean kicked) {
        super(!Bukkit.isPrimaryThread());
        this.party = party;
        this.memberUuid = memberUuid;
        this.kicked = kicked;
    }

    public Party getParty() { return party; }
    public UUID getMemberUuid() { return memberUuid; }
    public boolean isKicked() { return kicked; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
