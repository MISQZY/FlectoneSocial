package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.event.HandlerList;
import org.misqzy.flectonesocial.common.domain.Party;

import java.util.UUID;

/**
 * Fired when a player joins a party.
 * <p>May be called asynchronously; inspect {@link #isAsynchronous()} before calling thread-confined Bukkit APIs.</p>
 */
public final class PartyMemberJoinEvent extends SocialBukkitEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Party party;
    private final UUID memberUuid;

    public PartyMemberJoinEvent(Party party, UUID memberUuid) {
        this.party = party;
        this.memberUuid = memberUuid;
    }

    public Party getParty() { return party; }
    public UUID getMemberUuid() { return memberUuid; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
