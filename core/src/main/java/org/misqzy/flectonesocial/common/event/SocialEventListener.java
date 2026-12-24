package org.misqzy.flectonesocial.common.event;

import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.domain.Party;

import java.util.UUID;

/**
 * Core domain event callback bridge (implemented by platform adapters such as Bukkit).
 */
public interface SocialEventListener {

    SocialEventListener NOOP = new SocialEventListener() {};

    default void onFriendAdded(Friendship friendship, UUID actorUuid) {}

    default void onFriendRemoved(UUID actorUuid, UUID removedUuid) {}

    default void onPartyCreated(Party party) {}

    default void onPartyDisbanded(Party party, UUID actorUuid) {}

    default void onPartyMemberJoined(Party party, UUID memberUuid) {}

    default void onPartyMemberLeft(Party party, UUID memberUuid, boolean kicked) {}

    default void onChannelCreated(CustomChannel channel) {}

    default void onChannelDeleted(CustomChannel channel, UUID actorUuid) {}

    default void onChannelMessage(CustomChannel channel, UUID senderUuid, String senderName, String message) {}
}
