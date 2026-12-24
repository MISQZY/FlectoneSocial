package org.misqzy.flectonesocial.common.network;

import org.junit.jupiter.api.Test;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SyncMessageCodecTest {

    @Test
    void roundTripsPartyUpdatedAndChats() throws Exception {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        Party party = new Party(UUID.randomUUID(), "Raid Squad", leader, false, 123456L, Map.of(
                leader, new PartyMember(leader, "Alice", PartyRole.LEADER, 123456L),
                member, new PartyMember(member, "Bob", PartyRole.MEMBER, 123457L)
        ));

        SyncMessage original = new SyncMessage.PartyUpdated("survival-1", party);
        byte[] bytes = SyncMessageCodec.encode(original);
        SyncMessage decoded = SyncMessageCodec.decode(bytes);
        assertEquals(original, decoded);

        SyncMessage chat = new SyncMessage.ChannelChat("lobby-1", "Trade", "TRD", leader, "Alice", "WTB beacon");
        assertEquals(chat, SyncMessageCodec.decode(SyncMessageCodec.encode(chat)));

        SyncMessage invite = new SyncMessage.ChannelInviteSent("lobby-1", UUID.randomUUID(), "Secret", leader, "Alice", member, 999999L);
        assertEquals(invite, SyncMessageCodec.decode(SyncMessageCodec.encode(invite)));
    }

    @Test
    void ignoresForeignAddonPayloads() throws Exception {
        byte[] foreign = new byte[]{0, 5, 'O', 'T', 'H', 'E', 'R'};
        assertNull(SyncMessageCodec.decode(foreign));
    }
}
