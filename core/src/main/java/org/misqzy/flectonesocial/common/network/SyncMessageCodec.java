package org.misqzy.flectonesocial.common.network;

import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Compact binary codec for {@link SyncMessage}, prefixed with a magic header so our
 * {@code ModuleName.ADDON} proxy packets never collide with any other addon.
 */
public final class SyncMessageCodec {

    public static final String PACKET_HEADER = "FSOCIAL_V1";
    private static final byte[] PACKET_HEADER_UTF_BYTES = buildUtfHeaderBytes(PACKET_HEADER);
    private static final int PROTOCOL_VERSION = 1;
    static final int MAX_PARTY_MEMBERS = 4096;

    private static final byte TYPE_FRIEND_REQUEST = 1;
    private static final byte TYPE_FRIEND_ACCEPTED = 2;
    private static final byte TYPE_FRIEND_REMOVED = 3;
    private static final byte TYPE_FRIEND_PRESENCE = 4;
    private static final byte TYPE_FRIEND_CHAT = 5;
    private static final byte TYPE_PARTY_UPDATED = 6;
    private static final byte TYPE_PARTY_DISBANDED = 7;
    private static final byte TYPE_PARTY_INVITE = 8;
    private static final byte TYPE_PARTY_CHAT = 9;
    private static final byte TYPE_CHANNEL_INVALIDATED = 10;
    private static final byte TYPE_CHANNEL_CHAT = 11;
    private static final byte TYPE_CHANNEL_INVITE = 12;
    private static final byte TYPE_PARTY_NOTICE = 13;
    private static final byte TYPE_FRIEND_REQUEST_DENIED = 14;
    private static final byte TYPE_CHANNEL_RENAMED = 15;
    private static final byte TYPE_VOICE_STATE = 16;

    private SyncMessageCodec() {}

    public static byte[] encode(SyncMessage message) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            writeTo(message, out);
        }
        return baos.toByteArray();
    }

    public static void writeTo(SyncMessage message, DataOutputStream out) throws IOException {
        out.writeUTF(PACKET_HEADER);
        out.writeByte(PROTOCOL_VERSION);
        out.writeUTF(safe(message.originServer()));

        if (message instanceof SyncMessage.FriendRequestSent m) {
            out.writeByte(TYPE_FRIEND_REQUEST);
            writeUuid(out, m.senderUuid());
            out.writeUTF(safe(m.senderName()));
            writeUuid(out, m.targetUuid());
            out.writeUTF(safe(m.targetName()));
            out.writeLong(m.expiresAtMillis());
        } else if (message instanceof SyncMessage.FriendRequestDenied m) {
            out.writeByte(TYPE_FRIEND_REQUEST_DENIED);
            writeUuid(out, m.requesterUuid());
            writeUuid(out, m.targetUuid());
        } else if (message instanceof SyncMessage.FriendAccepted m) {
            out.writeByte(TYPE_FRIEND_ACCEPTED);
            writeUuid(out, m.accepterUuid());
            out.writeUTF(safe(m.accepterName()));
            writeUuid(out, m.requesterUuid());
            out.writeLong(m.createdAtMillis());
        } else if (message instanceof SyncMessage.FriendRemoved m) {
            out.writeByte(TYPE_FRIEND_REMOVED);
            writeUuid(out, m.actorUuid());
            writeUuid(out, m.targetUuid());
        } else if (message instanceof SyncMessage.FriendPresence m) {
            out.writeByte(TYPE_FRIEND_PRESENCE);
            writeUuid(out, m.playerUuid());
            out.writeUTF(safe(m.playerName()));
            out.writeBoolean(m.online());
        } else if (message instanceof SyncMessage.FriendChat m) {
            out.writeByte(TYPE_FRIEND_CHAT);
            writeUuid(out, m.senderUuid());
            out.writeUTF(safe(m.senderName()));
            out.writeUTF(safe(m.message()));
        } else if (message instanceof SyncMessage.PartyUpdated m) {
            out.writeByte(TYPE_PARTY_UPDATED);
            Party p = m.party();
            writeUuid(out, p.id());
            out.writeUTF(safe(p.name()));
            writeUuid(out, p.leaderUuid());
            out.writeBoolean(p.open());
            out.writeLong(p.createdAtMillis());
            out.writeInt(p.members().size());
            for (PartyMember member : p.members().values()) {
                writeUuid(out, member.uuid());
                out.writeUTF(safe(member.name()));
                out.writeUTF(member.role().name());
                out.writeLong(member.joinedAtMillis());
            }
        } else if (message instanceof SyncMessage.PartyDisbanded m) {
            out.writeByte(TYPE_PARTY_DISBANDED);
            writeUuid(out, m.partyId());
            writeUuid(out, m.actorUuid());
        } else if (message instanceof SyncMessage.PartyInviteSent m) {
            out.writeByte(TYPE_PARTY_INVITE);
            writeUuid(out, m.partyId());
            writeUuid(out, m.inviterUuid());
            out.writeUTF(safe(m.inviterName()));
            writeUuid(out, m.targetUuid());
            out.writeLong(m.expiresAtMillis());
        } else if (message instanceof SyncMessage.PartyChat m) {
            out.writeByte(TYPE_PARTY_CHAT);
            writeUuid(out, m.partyId());
            writeUuid(out, m.senderUuid());
            out.writeUTF(safe(m.senderName()));
            out.writeUTF(safe(m.message()));
        } else if (message instanceof SyncMessage.PartyNotice m) {
            out.writeByte(TYPE_PARTY_NOTICE);
            writeUuid(out, m.partyId());
            out.writeUTF(m.kind().name());
            out.writeUTF(safe(m.subject()));
            out.writeInt(m.recipients().size());
            for (UUID recipient : m.recipients()) {
                writeUuid(out, recipient);
            }
        } else if (message instanceof SyncMessage.ChannelInvalidated m) {
            out.writeByte(TYPE_CHANNEL_INVALIDATED);
            out.writeUTF(safe(m.normalizedChannelName()));
            out.writeBoolean(m.deleted());
        } else if (message instanceof SyncMessage.ChannelRenamed m) {
            out.writeByte(TYPE_CHANNEL_RENAMED);
            out.writeUTF(safe(m.oldNormalizedName()));
            out.writeUTF(safe(m.newName()));
            out.writeUTF(safe(m.newTag()));
        } else if (message instanceof SyncMessage.ChannelInviteSent m) {
            out.writeByte(TYPE_CHANNEL_INVITE);
            writeUuid(out, m.channelId());
            out.writeUTF(safe(m.channelName()));
            writeUuid(out, m.inviterUuid());
            out.writeUTF(safe(m.inviterName()));
            writeUuid(out, m.targetUuid());
            out.writeLong(m.expiresAtMillis());
        } else if (message instanceof SyncMessage.ChannelChat m) {
            out.writeByte(TYPE_CHANNEL_CHAT);
            out.writeUTF(safe(m.channelName()));
            out.writeUTF(safe(m.channelTag()));
            writeUuid(out, m.senderUuid());
            out.writeUTF(safe(m.senderName()));
            out.writeUTF(safe(m.message()));
        } else if (message instanceof SyncMessage.VoiceState m) {
            out.writeByte(TYPE_VOICE_STATE);
            writeUuid(out, m.playerUuid());
            writeUuid(out, m.groupId());
            out.writeBoolean(m.party());
            out.writeBoolean(m.active());
        }
    }

    /**
     * Decodes a payload; returns {@code null} if the packet does not belong to FlectoneSocial.
     */
    public static SyncMessage decode(byte[] data) throws IOException {
        if (data == null || data.length < PACKET_HEADER_UTF_BYTES.length + 1) return null;
        if (!Arrays.equals(data, 0, PACKET_HEADER_UTF_BYTES.length,
                PACKET_HEADER_UTF_BYTES, 0, PACKET_HEADER_UTF_BYTES.length)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            String header = in.readUTF();
            if (!PACKET_HEADER.equals(header)) return null;
            int version = in.readByte();
            if (version != PROTOCOL_VERSION) return null;

            String origin = in.readUTF();
            byte type = in.readByte();
            return switch (type) {
                case TYPE_FRIEND_REQUEST -> new SyncMessage.FriendRequestSent(
                        origin, readUuid(in), in.readUTF(), readUuid(in), in.readUTF(), in.readLong());
                case TYPE_FRIEND_REQUEST_DENIED -> new SyncMessage.FriendRequestDenied(
                        origin, readUuid(in), readUuid(in));
                case TYPE_FRIEND_ACCEPTED -> new SyncMessage.FriendAccepted(
                        origin, readUuid(in), in.readUTF(), readUuid(in), in.readLong());
                case TYPE_FRIEND_REMOVED -> new SyncMessage.FriendRemoved(
                        origin, readUuid(in), readUuid(in));
                case TYPE_FRIEND_PRESENCE -> new SyncMessage.FriendPresence(
                        origin, readUuid(in), in.readUTF(), in.readBoolean());
                case TYPE_FRIEND_CHAT -> new SyncMessage.FriendChat(
                        origin, readUuid(in), in.readUTF(), in.readUTF());
                case TYPE_PARTY_UPDATED -> {
                    UUID partyId = readUuid(in);
                    String name = in.readUTF();
                    UUID leader = readUuid(in);
                    boolean open = in.readBoolean();
                    long created = in.readLong();
                    int count = in.readInt();
                    if (count < 0 || count > MAX_PARTY_MEMBERS) {
                        throw new IOException("Invalid party member count in sync packet: " + count);
                    }
                    Map<UUID, PartyMember> members = new LinkedHashMap<>(count);
                    for (int i = 0; i < count; i++) {
                        UUID mUuid = readUuid(in);
                        String mName = in.readUTF();
                        String rawRole = in.readUTF();
                        PartyRole role;
                        try {
                            role = PartyRole.valueOf(rawRole);
                        } catch (IllegalArgumentException e) {
                            throw new IOException("Invalid party role in sync packet: " + rawRole, e);
                        }
                        long joined = in.readLong();
                        members.put(mUuid, new PartyMember(mUuid, mName, role, joined));
                    }
                    yield new SyncMessage.PartyUpdated(origin, new Party(partyId, name, leader, open, created, members));
                }
                case TYPE_PARTY_DISBANDED -> new SyncMessage.PartyDisbanded(origin, readUuid(in), readUuid(in));
                case TYPE_PARTY_INVITE -> new SyncMessage.PartyInviteSent(
                        origin, readUuid(in), readUuid(in), in.readUTF(), readUuid(in), in.readLong());
                case TYPE_PARTY_CHAT -> new SyncMessage.PartyChat(
                        origin, readUuid(in), readUuid(in), in.readUTF(), in.readUTF());
                case TYPE_PARTY_NOTICE -> {
                    UUID partyId = readUuid(in);
                    String rawKind = in.readUTF();
                    SyncMessage.PartyNoticeKind kind;
                    try {
                        kind = SyncMessage.PartyNoticeKind.valueOf(rawKind);
                    } catch (IllegalArgumentException e) {
                        yield null;
                    }
                    String subject = in.readUTF();
                    int count = in.readInt();
                    if (count < 0 || count > MAX_PARTY_MEMBERS) {
                        throw new IOException("Invalid party notice recipient count in sync packet: " + count);
                    }
                    Set<UUID> recipients = new LinkedHashSet<>(count);
                    for (int i = 0; i < count; i++) {
                        recipients.add(readUuid(in));
                    }
                    yield new SyncMessage.PartyNotice(origin, partyId, recipients, kind, subject);
                }
                case TYPE_CHANNEL_INVALIDATED -> new SyncMessage.ChannelInvalidated(
                        origin, in.readUTF(), in.readBoolean());
                case TYPE_CHANNEL_RENAMED -> new SyncMessage.ChannelRenamed(
                        origin, in.readUTF(), in.readUTF(), in.readUTF());
                case TYPE_CHANNEL_INVITE -> new SyncMessage.ChannelInviteSent(
                        origin, readUuid(in), in.readUTF(), readUuid(in), in.readUTF(), readUuid(in), in.readLong());
                case TYPE_CHANNEL_CHAT -> new SyncMessage.ChannelChat(
                        origin, in.readUTF(), in.readUTF(), readUuid(in), in.readUTF(), in.readUTF());
                case TYPE_VOICE_STATE -> new SyncMessage.VoiceState(
                        origin, readUuid(in), readUuid(in), in.readBoolean(), in.readBoolean());
                default -> null;
            };
        }
    }

    private static void writeUuid(DataOutputStream out, UUID uuid) throws IOException {
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static byte[] buildUtfHeaderBytes(String header) {
        byte[] ascii = header.getBytes(StandardCharsets.UTF_8);
        byte[] prefixed = new byte[ascii.length + 2];
        prefixed[0] = (byte) ((ascii.length >>> 8) & 0xFF);
        prefixed[1] = (byte) (ascii.length & 0xFF);
        System.arraycopy(ascii, 0, prefixed, 2, ascii.length);
        return prefixed;
    }
}
