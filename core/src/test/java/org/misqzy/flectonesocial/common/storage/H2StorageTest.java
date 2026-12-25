package org.misqzy.flectonesocial.common.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.common.domain.ChannelMember;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.CustomChannel;
import org.misqzy.flectonesocial.common.domain.FriendRequest;
import org.misqzy.flectonesocial.common.domain.Friendship;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.domain.SocialSettings;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class H2StorageTest {

    @TempDir
    Path tempDir;

    private H2Storage storage;

    @BeforeEach
    void setUp() {
        storage = new H2Storage(Logger.getLogger("H2StorageTest"), tempDir.toFile(),
                "testdb", "fs_", "0.1.0", JdbcDriverProvider.CLASSPATH);
        assertTrue(storage.initialize());
    }

    @AfterEach
    void tearDown() {
        if (storage != null) storage.close();
    }

    @Test
    void settingsCrudAndUsernameLookup() {
        UUID uuid = UUID.randomUUID();
        SocialSettings settings = new SocialSettings(uuid, "Alice", true, false, true, ChatMode.CHANNEL, "builders");
        storage.saveSettings(settings);

        Optional<SocialSettings> loaded = storage.loadSettings(uuid);
        assertTrue(loaded.isPresent());
        assertEquals(settings, loaded.get());
        assertNull(loaded.get().autoJoinVoice());
        assertEquals(Optional.of(uuid), storage.findUuidByName("alice"));
        assertEquals(Optional.of("Alice"), storage.findNameByUuid(uuid));

        storage.saveSettings(settings.withAutoJoinVoice(true));
        assertEquals(Boolean.TRUE, storage.loadSettings(uuid).orElseThrow().autoJoinVoice());
        storage.saveSettings(settings.withAutoJoinVoice(false));
        assertEquals(Boolean.FALSE, storage.loadSettings(uuid).orElseThrow().autoJoinVoice());
    }

    @Test
    void friendshipsAndRequestsRoundTrip() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        long now = System.currentTimeMillis();

        FriendRequest req = new FriendRequest(a, "Alice", b, "Bob", now, now + 60_000L);
        storage.saveFriendRequest(req);

        assertEquals(1, storage.loadIncomingRequests(b, now).size());
        assertEquals(1, storage.loadOutgoingRequests(a, now).size());
        assertTrue(storage.deleteFriendRequest(a, b));
        assertTrue(storage.loadIncomingRequests(b, now).isEmpty());

        Friendship f = Friendship.of(a, b, now);
        assertTrue(storage.saveFriendship(f));
        // Duplicate insert must be ignored (return false) and preserve original created_at
        assertFalse(storage.saveFriendship(Friendship.of(a, b, now + 99_999L)));
        List<Friendship> aFriends = storage.loadFriends(a);
        assertEquals(1, aFriends.size());
        assertEquals(b, aFriends.getFirst().other(a));
        assertEquals(now, aFriends.getFirst().createdAtMillis());

        assertTrue(storage.deleteFriendship(b, a)); // Reverse order should delete canonical row
        assertTrue(storage.loadFriends(a).isEmpty());
    }

    @Test
    void channelsAndMembersCrud() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        long now = System.currentTimeMillis();
        UUID channelId = UUID.randomUUID();

        CustomChannel channel = new CustomChannel(
                channelId, "Builders", "BLD", owner, "salt:hash", true, now,
                Map.of(owner, new ChannelMember(owner, "Alice", ChannelRole.OWNER, false, now))
        );
        storage.saveChannel(channel);
        storage.saveChannelMember(channelId, new ChannelMember(member, "Bob", ChannelRole.MEMBER, false, now));

        Optional<CustomChannel> loaded = storage.loadChannelByName("builders");
        assertTrue(loaded.isPresent());
        assertEquals("Builders", loaded.get().name());
        assertEquals(2, loaded.get().members().size());
        assertTrue(loaded.get().isMember(member));

        assertTrue(storage.deleteChannelMember(channelId, member));
        assertEquals(1, storage.loadChannelByName("builders").orElseThrow().members().size());

        assertTrue(storage.deleteChannel(channelId));
        assertTrue(storage.loadChannelByName("builders").isEmpty());
    }

    @Test
    void partiesPersistCyrillicNamesAndMemberUpdates() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID partyId = UUID.randomUUID();
        long now = System.currentTimeMillis();

        Party party = new Party(
                partyId, "Отряд Уток", leader, true, now,
                Map.of(
                        leader, new PartyMember(leader, "Alice", PartyRole.LEADER, now),
                        member, new PartyMember(member, "Bob", PartyRole.MODERATOR, now + 10)
                )
        );
        assertTrue(storage.saveParty(party));

        List<Party> all = storage.loadAllParties();
        assertEquals(1, all.size());
        assertEquals("Отряд Уток", all.getFirst().name());
        assertTrue(all.getFirst().open());
        assertEquals(2, all.getFirst().size());

        Optional<Party> byMember = storage.loadPartyForPlayer(member);
        assertTrue(byMember.isPresent());
        assertEquals(PartyRole.MODERATOR, byMember.get().member(member).orElseThrow().role());

        // Removing member updates party_members cleanly
        Party shrunk = party.withoutMember(member);
        assertTrue(storage.saveParty(shrunk));
        assertTrue(storage.loadPartyForPlayer(member).isEmpty());
        assertEquals(1, storage.loadPartyForPlayer(leader).orElseThrow().size());

        assertTrue(storage.deleteParty(partyId));
        assertTrue(storage.loadAllParties().isEmpty());
    }

    @Test
    void batchNameLookupAndMetadataOnlyUpdatesWork() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        long now = System.currentTimeMillis();

        storage.saveSettings(SocialSettings.defaults(alice, "Alice"));
        storage.saveSettings(SocialSettings.defaults(bob, "Bob"));

        Map<UUID, String> names = storage.findNamesByUuids(List.of(alice, bob, unknown));
        assertEquals(Map.of(alice, "Alice", bob, "Bob"), names);
        assertEquals(Optional.of(alice), storage.findUuidByName("ALICE"));

        UUID channelId = UUID.randomUUID();
        CustomChannel channel = new CustomChannel(
                channelId, "Builders", "BLD", alice, null, true, now,
                Map.of(
                        alice, new ChannelMember(alice, "Alice", ChannelRole.OWNER, false, now),
                        bob, new ChannelMember(bob, "Bob", ChannelRole.MEMBER, false, now)
                )
        );
        assertTrue(storage.saveChannel(channel));
        CustomChannel updatedChannel = channel.withPublic(false).withNameAndTag("Architects", "ARC");
        assertTrue(storage.saveChannelMetadata(updatedChannel));
        CustomChannel loadedCh = storage.loadChannelByName("architects").orElseThrow();
        assertFalse(loadedCh.isPublic());
        assertEquals("ARC", loadedCh.tag());
        assertEquals(2, loadedCh.members().size());

        UUID partyId = UUID.randomUUID();
        Party party = new Party(
                partyId, "Raid", alice, false, now,
                Map.of(
                        alice, new PartyMember(alice, "Alice", PartyRole.LEADER, now),
                        bob, new PartyMember(bob, "Bob", PartyRole.MEMBER, now)
                )
        );
        assertTrue(storage.saveParty(party));
        assertTrue(storage.savePartyMetadata(party.withName("Mega Raid").withOpen(true)));
        Party loadedParty = storage.loadPartyForPlayer(bob).orElseThrow();
        assertEquals("Mega Raid", loadedParty.name());
        assertTrue(loadedParty.open());
        assertEquals(2, loadedParty.size());
    }

    @Test
    void duplicateChannelNameDoesNotHijackExistingChannelAndMetadataDoesNotResurrectDeleted() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        long now = System.currentTimeMillis();

        CustomChannel first = new CustomChannel(
                UUID.randomUUID(), "General", "GEN", alice, null, true, now,
                Map.of(alice, new ChannelMember(alice, "Alice", ChannelRole.OWNER, false, now))
        );
        assertTrue(storage.saveChannel(first));

        CustomChannel competing = new CustomChannel(
                UUID.randomUUID(), "general", "BOB", bob, null, false, now + 1,
                Map.of(bob, new ChannelMember(bob, "Bob", ChannelRole.OWNER, false, now + 1))
        );
        assertFalse(storage.saveChannel(competing));

        CustomChannel stored = storage.loadChannelByName("general").orElseThrow();
        assertEquals(first.id(), stored.id());
        assertEquals(alice, stored.ownerUuid());

        assertTrue(storage.deleteChannel(first.id()));
        assertFalse(storage.saveChannelMetadata(first.withPublic(false)));
        assertTrue(storage.loadChannelByName("general").isEmpty());
    }

    @Test
    void savePartyClearsStaleMemberRowsFromOtherPartiesAndRejectsUnsafeH2FileName() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        long now = System.currentTimeMillis();

        Party oldParty = new Party(UUID.randomUUID(), "Old", alice, false, now,
                Map.of(alice, new PartyMember(alice, "Alice", PartyRole.LEADER, now)));
        assertTrue(storage.saveParty(oldParty));

        Party newParty = new Party(UUID.randomUUID(), "New", bob, true, now + 10,
                Map.of(
                        bob, new PartyMember(bob, "Bob", PartyRole.LEADER, now + 10),
                        alice, new PartyMember(alice, "Alice", PartyRole.MEMBER, now + 10)
                ));
        assertTrue(storage.saveParty(newParty));

        Party loadedForAlice = storage.loadPartyForPlayer(alice).orElseThrow();
        assertEquals(newParty.id(), loadedForAlice.id());
        assertTrue(storage.loadPartyById(newParty.id()).isPresent());
        assertTrue(storage.deleteParty(newParty.id()));
        assertFalse(storage.savePartyMetadata(newParty.withName("Resurrected")));
        assertTrue(storage.loadPartyById(newParty.id()).isEmpty());

        H2Storage unsafe = new H2Storage(Logger.getLogger("H2StorageTest"), tempDir.toFile(),
                "../evil;INIT=SELECT 1", "fs_", "0.1.0", JdbcDriverProvider.CLASSPATH);
        try {
            assertTrue(unsafe.initialize());
            assertTrue(tempDir.resolve("flectonesocial.mv.db").toFile().exists());
        } finally {
            unsafe.close();
        }
    }
}
