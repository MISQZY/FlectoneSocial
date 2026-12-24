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
        assertEquals(Optional.of(uuid), storage.findUuidByName("alice"));
        assertEquals(Optional.of("Alice"), storage.findNameByUuid(uuid));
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
}
