package org.misqzy.flectonesocial.common.network;

import org.junit.jupiter.api.Test;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SyncMessageCodecTest {

    @Test
    void roundTripsAllTwelveSyncMessageTypes() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        Party party = new Party(id, "Raid Squad", a, true, 123456L, Map.of(
                a, new PartyMember(a, "Alice", PartyRole.LEADER, 123456L),
                b, new PartyMember(b, "Bob", PartyRole.MEMBER, 123457L)
        ));

        List<SyncMessage> all = List.of(
                new SyncMessage.FriendRequestSent("srv-1", a, "Alice", b, "Bob", 99999L),
                new SyncMessage.FriendRequestDenied("srv-1", a, b),
                new SyncMessage.FriendAccepted("srv-1", b, "Bob", a, 88888L),
                new SyncMessage.FriendRemoved("srv-1", a, b),
                new SyncMessage.FriendPresence("srv-1", a, "Alice", true),
                new SyncMessage.FriendChat("srv-1", a, "Alice", "hi friends"),
                new SyncMessage.PartyUpdated("srv-1", party),
                new SyncMessage.PartyDisbanded("srv-1", id, a),
                new SyncMessage.PartyInviteSent("srv-1", id, a, "Alice", b, 77777L),
                new SyncMessage.PartyChat("srv-1", id, a, "Alice", "go go go"),
                new SyncMessage.PartyNotice("srv-1", id, Set.of(a, b), SyncMessage.PartyNoticeKind.RENAMED, "Raid Squad"),
                new SyncMessage.ChannelInvalidated("srv-1", "trade", false),
                new SyncMessage.ChannelRenamed("srv-1", "trade", "Market", "MKT"),
                new SyncMessage.ChannelInviteSent("srv-1", id, "Secret", a, "Alice", b, 66666L),
                new SyncMessage.ChannelChat("srv-1", "Trade", "TRD", a, "Alice", "WTB beacon"),
                new SyncMessage.VoiceState("srv-1", a, id, true, true),
                new SyncMessage.VoiceState("srv-1", b, id, false, false)
        );

        for (SyncMessage original : all) {
            byte[] bytes = SyncMessageCodec.encode(original);
            SyncMessage decoded = SyncMessageCodec.decode(bytes);
            assertEquals(original, decoded, "Round-trip failed for " + original.getClass().getSimpleName());
        }
    }

    @Test
    void rejectsOversizedOrNegativePartyMemberCount() throws Exception {
        for (int badCount : new int[]{-1, SyncMessageCodec.MAX_PARTY_MEMBERS + 1, Integer.MAX_VALUE}) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(baos)) {
                out.writeUTF(SyncMessageCodec.PACKET_HEADER);
                out.writeByte(1);
                out.writeUTF("srv-bad");
                out.writeByte(6); // TYPE_PARTY_UPDATED
                out.writeLong(1L);
                out.writeLong(2L);
                out.writeUTF("BadParty");
                out.writeLong(3L);
                out.writeLong(4L);
                out.writeBoolean(false);
                out.writeLong(100L);
                out.writeInt(badCount);
            }
            assertThrows(IOException.class, () -> SyncMessageCodec.decode(baos.toByteArray()));
        }
    }

    @Test
    void ignoresForeignAddonPayloads() throws Exception {
        byte[] foreign = new byte[]{0, 5, 'O', 'T', 'H', 'E', 'R'};
        assertNull(SyncMessageCodec.decode(foreign));
        // Non-writeUTF JSON/raw binary payloads must also return null instead of throwing EOF/UTFDataFormatException
        byte[] json = "{\"type\":\"other-addon\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertNull(SyncMessageCodec.decode(json));
        byte[] garbage = new byte[]{(byte) 0xFF, (byte) 0xFF, 0x01, 0x02, 0x03};
        assertNull(SyncMessageCodec.decode(garbage));
    }

    @Test
    void handlesUnknownEnumValuesWithoutIllegalArgumentException() throws Exception {
        ByteArrayOutputStream noticeOut = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(noticeOut)) {
            out.writeUTF(SyncMessageCodec.PACKET_HEADER);
            out.writeByte(1);
            out.writeUTF("srv-future");
            out.writeByte(13); // TYPE_PARTY_NOTICE
            out.writeLong(1L);
            out.writeLong(2L);
            out.writeUTF("FUTURE_KIND");
            out.writeUTF("subject");
            out.writeInt(0);
        }
        assertNull(SyncMessageCodec.decode(noticeOut.toByteArray()));

        ByteArrayOutputStream partyOut = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(partyOut)) {
            out.writeUTF(SyncMessageCodec.PACKET_HEADER);
            out.writeByte(1);
            out.writeUTF("srv-bad");
            out.writeByte(6); // TYPE_PARTY_UPDATED
            out.writeLong(1L);
            out.writeLong(2L);
            out.writeUTF("BadParty");
            out.writeLong(3L);
            out.writeLong(4L);
            out.writeBoolean(false);
            out.writeLong(100L);
            out.writeInt(1);
            out.writeLong(3L);
            out.writeLong(4L);
            out.writeUTF("Alice");
            out.writeUTF("INVALID_ROLE");
            out.writeLong(100L);
        }
        assertThrows(IOException.class, () -> SyncMessageCodec.decode(partyOut.toByteArray()));
    }
}
