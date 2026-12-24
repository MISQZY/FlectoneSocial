package org.misqzy.flectonesocial.bukkit;

import org.bukkit.Bukkit;
import org.misqzy.flectonesocial.bukkit.api.event.ChannelMessageEvent;
import org.misqzy.flectonesocial.bukkit.api.event.FriendAddEvent;
import org.misqzy.flectonesocial.bukkit.api.event.FriendRemoveEvent;
import org.misqzy.flectonesocial.bukkit.api.event.PartyCreateEvent;
import org.misqzy.flectonesocial.bukkit.api.event.PartyDisbandEvent;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.event.SocialEventListener;

import java.util.UUID;

/**
 * Bridges {@code core} domain callbacks into Bukkit's {@link org.bukkit.plugin.PluginManager}.
 */
public final class BukkitSocialEventBridge implements SocialEventListener {

    @Override
    public void onFriendAdded(Friendship friendship, UUID actorUuid) {
        Bukkit.getPluginManager().callEvent(new FriendAddEvent(friendship, actorUuid));
    }

    @Override
    public void onFriendRemoved(UUID actorUuid, UUID removedUuid) {
        Bukkit.getPluginManager().callEvent(new FriendRemoveEvent(actorUuid, removedUuid));
    }

    @Override
    public void onPartyCreated(Party party) {
        Bukkit.getPluginManager().callEvent(new PartyCreateEvent(party));
    }

    @Override
    public void onPartyDisbanded(Party party, UUID actorUuid) {
        Bukkit.getPluginManager().callEvent(new PartyDisbandEvent(party, actorUuid));
    }

    @Override
    public void onChannelMessage(CustomChannel channel, UUID senderUuid, String senderName, String message) {
        Bukkit.getPluginManager().callEvent(new ChannelMessageEvent(channel, senderUuid, senderName, message));
    }
}
