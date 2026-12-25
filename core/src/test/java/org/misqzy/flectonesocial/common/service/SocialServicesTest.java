package org.misqzy.flectonesocial.common.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.config.StorageConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;
import org.misqzy.flectonesocial.common.platform.Scheduler;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SocialServicesTest {

    @TempDir
    Path tempDir;

    private SocialCore core;

    @BeforeEach
    void setUp() {
        Platform platform = new Platform() {
            @Override public File dataFolder() { return tempDir.toFile(); }
            @Override public Logger logger() { return Logger.getLogger("SocialServicesTest"); }
            @Override public String serverId() { return "test-srv"; }
            @Override public Scheduler scheduler() {
                return new Scheduler() {
                    private ScheduledTask done() {
                        return new ScheduledTask() {
                            private boolean cancelled;
                            @Override public void cancel() { cancelled = true; }
                            @Override public boolean isCancelled() { return cancelled; }
                        };
                    }
                    @Override public ScheduledTask runAsync(Runnable task) { task.run(); return done(); }
                    @Override public ScheduledTask runSync(Runnable task) { task.run(); return done(); }
                    @Override public ScheduledTask runAsyncTimer(Runnable task, long d, long p) { return done(); }
                };
            }
        };
        core = SocialCore.bootstrap(platform, NetworkMessenger.DISABLED,
                StorageConfig.defaultH2(), SocialFeatureConfig.defaults());
    }

    @AfterEach
    void tearDown() {
        if (core != null) core.shutdown();
    }

    @Test
    void friendLifecycleAndAutoAccept() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        var sent = core.friends().sendRequest(alice, "Alice", bob, "Bob");
        assertEquals(FriendService.ActionStatus.SUCCESS, sent.status());
        assertFalse(core.friends().areFriends(alice, bob));

        // Reverse request auto-accepts!
        var reverse = core.friends().sendRequest(bob, "Bob", alice, "Alice");
        assertEquals(FriendService.ActionStatus.AUTO_ACCEPTED, reverse.status());
        assertTrue(core.friends().areFriends(alice, bob));
        assertTrue(core.friends().areFriends(bob, alice));

        var removed = core.friends().removeFriend(alice, bob);
        assertEquals(FriendService.ActionStatus.SUCCESS, removed.status());
        assertFalse(core.friends().areFriends(alice, bob));
    }

    @Test
    void partyInviteAcceptKickAndLeaderTransfer() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        var inv = core.parties().invite(alice, "Alice", bob, "Bob");
        assertEquals(PartyService.Status.SUCCESS, inv.status());
        assertNotNull(inv.party());

        var join = core.parties().acceptInvite(bob, "Bob", alice);
        assertEquals(PartyService.Status.SUCCESS, join.status());
        assertEquals(2, core.parties().getPartyOf(alice).orElseThrow().size());

        var transfer = core.parties().transferLeader(alice, bob);
        assertEquals(PartyService.Status.SUCCESS, transfer.status());
        assertTrue(core.parties().getPartyOf(bob).orElseThrow().isLeader(bob));

        var kick = core.parties().kick(bob, alice);
        assertEquals(PartyService.Status.SUCCESS, kick.status());
        assertTrue(core.parties().getPartyOf(alice).isEmpty());
    }

    @Test
    void customChannelPasswordAndRouting() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        var created = core.channels().createChannel(alice, "Alice", "Trade", "TRD", "secret123", true);
        assertEquals(ChannelService.Status.SUCCESS, created.status());

        assertEquals(ChannelService.Status.WRONG_PASSWORD,
                core.channels().joinChannel(bob, "Bob", "Trade", "wrong", false).status());
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().joinChannel(bob, "Bob", "Trade", "secret123", false).status());

        // Trigger routing
        var routedParty = core.chatRouter().resolve(alice, "Alice", "@p hello team").orElseThrow();
        assertEquals(ChatMode.PARTY, routedParty.targetMode());
        assertEquals("hello team", routedParty.strippedMessage());

        var routedChannel = core.chatRouter().resolve(bob, "Bob", "#Trade selling diamonds").orElseThrow();
        assertEquals(ChatMode.CHANNEL, routedChannel.targetMode());
        assertEquals("Trade", routedChannel.channelName());
        assertEquals("selling diamonds", routedChannel.strippedMessage());

        // Persistent toggled mode
        core.friends().setChatMode(alice, "Alice", ChatMode.CHANNEL, "Trade");
        var toggled = core.chatRouter().resolve(alice, "Alice", "plain message").orElseThrow();
        assertEquals(ChatMode.CHANNEL, toggled.targetMode());
        assertEquals("Trade", toggled.channelName());
    }

    @Test
    void supportsCyrillicChannelNamesAndLookup() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        var created = core.channels().createChannel(alice, "Alice", "Торговля", "ТОРГ", null, true);
        assertEquals(ChannelService.Status.SUCCESS, created.status());
        assertEquals("Торговля", created.channel().name());
        assertEquals("ТОРГ", created.channel().tag());

        assertTrue(core.channels().getChannel("торговля").isPresent());
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().joinChannel(bob, "Bob", "торговля", null, false).status());
    }

    @Test
    void partyOpenToggleAndDirectJoin() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID charlie = UUID.randomUUID();

        core.parties().createParty(alice, "Alice", "Open Raid");
        assertEquals(PartyService.Status.PARTY_NOT_OPEN,
                core.parties().joinOpenParty(bob, "Bob", alice).status());

        var opened = core.parties().toggleOpen(alice);
        assertEquals(PartyService.Status.SUCCESS, opened.status());
        assertTrue(opened.party().open());
        assertEquals(1, core.parties().getOpenParties().size());

        var joined = core.parties().joinOpenParty(bob, "Bob", alice);
        assertEquals(PartyService.Status.SUCCESS, joined.status());
        assertEquals(2, core.parties().getPartyOf(alice).orElseThrow().size());

        // Non-leader cannot toggle open
        assertEquals(PartyService.Status.NO_PERMISSION, core.parties().toggleOpen(bob).status());

        // Closing again prevents new direct joins
        var closed = core.parties().toggleOpen(alice);
        assertFalse(closed.party().open());
        assertEquals(PartyService.Status.PARTY_NOT_OPEN,
                core.parties().joinOpenParty(charlie, "Charlie", alice).status());
    }

    @Test
    void channelInviteBypassMuteKickAndVisibility() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID charlie = UUID.randomUUID();

        core.channels().createChannel(alice, "Alice", "Secret", "SEC", null, false);
        // Private channel blocks uninvited player
        assertEquals(ChannelService.Status.PRIVATE_CHANNEL,
                core.channels().joinChannel(bob, "Bob", "Secret", null, false).status());

        // Owner invites Bob -> Bob joins without password/public flag
        var invited = core.channels().inviteMember(alice, "Alice", "Secret", bob);
        assertEquals(ChannelService.Status.SUCCESS, invited.status());
        assertEquals(1, core.channels().getInvitesFor(bob).size());

        var joined = core.channels().joinChannel(bob, "Bob", "Secret", null, false);
        assertEquals(ChannelService.Status.SUCCESS, joined.status());
        assertTrue(core.channels().getInvitesFor(bob).isEmpty());

        // Mute & unmute Bob
        var muted = core.channels().toggleMuteMember(alice, "Secret", bob);
        assertEquals(ChannelService.Status.SUCCESS, muted.status());
        assertTrue(muted.targetMuted());
        assertTrue(core.channels().getChannel("Secret").orElseThrow().member(bob).orElseThrow().muted());

        var unmuted = core.channels().toggleMuteMember(alice, "Secret", bob);
        assertEquals(ChannelService.Status.SUCCESS, unmuted.status());
        assertFalse(unmuted.targetMuted());

        // Kick Bob
        var kicked = core.channels().kickMember(alice, "Secret", bob);
        assertEquals(ChannelService.Status.SUCCESS, kicked.status());
        assertFalse(core.channels().getChannel("Secret").orElseThrow().isMember(bob));

        // Toggle visibility to public -> Charlie can join directly
        var vis = core.channels().toggleVisibility(alice, "Secret");
        assertTrue(vis.channel().isPublic());
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().joinChannel(charlie, "Charlie", "Secret", null, false).status());

        // Promote / demote / transfer ownership
        var promoted = core.channels().setMemberRole(alice, "Secret", charlie,
                org.misqzy.flectonesocial.common.domain.ChannelRole.MODERATOR);
        assertEquals(ChannelService.Status.SUCCESS, promoted.status());
        assertEquals(org.misqzy.flectonesocial.common.domain.ChannelRole.MODERATOR,
                core.channels().getChannel("Secret").orElseThrow().member(charlie).orElseThrow().role());

        var demoted = core.channels().setMemberRole(alice, "Secret", charlie,
                org.misqzy.flectonesocial.common.domain.ChannelRole.MEMBER);
        assertEquals(ChannelService.Status.SUCCESS, demoted.status());

        var transferred = core.channels().transferOwner(alice, "Secret", charlie);
        assertEquals(ChannelService.Status.SUCCESS, transferred.status());
        assertTrue(core.channels().getChannel("Secret").orElseThrow().isOwner(charlie));
    }

    @Test
    void partyPromoteDemoteAndEmptyAutoDisband() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        core.parties().invite(alice, "Alice", bob, "Bob");
        core.parties().acceptInvite(bob, "Bob", alice);

        var promoted = core.parties().setMemberRole(alice, bob, org.misqzy.flectonesocial.common.domain.PartyRole.MODERATOR);
        assertEquals(PartyService.Status.SUCCESS, promoted.status());
        assertEquals(org.misqzy.flectonesocial.common.domain.PartyRole.MODERATOR,
                core.parties().getPartyOf(bob).orElseThrow().member(bob).orElseThrow().role());

        var demoted = core.parties().setMemberRole(alice, bob, org.misqzy.flectonesocial.common.domain.PartyRole.MEMBER);
        assertEquals(PartyService.Status.SUCCESS, demoted.status());
        assertEquals(org.misqzy.flectonesocial.common.domain.PartyRole.MEMBER,
                core.parties().getPartyOf(bob).orElseThrow().member(bob).orElseThrow().role());

        // Mark all members offline and advance past grace period (default 120s)
        long t0 = 1_000_000L;
        assertEquals(0, core.parties().purgeEmptyParties(uuid -> false, t0));
        assertTrue(core.parties().getPartyOf(alice).isPresent());

        assertEquals(1, core.parties().purgeEmptyParties(uuid -> false, t0 + 125_000L));
        assertTrue(core.parties().getPartyOf(alice).isEmpty());
        assertTrue(core.parties().getPartyOf(bob).isEmpty());
    }

    @Test
    void friendOutgoingRequestsAreTracked() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        core.friends().sendRequest(alice, "Alice", bob, "Bob");
        assertEquals(1, core.friends().getOutgoingRequests(alice).size());
        assertEquals(1, core.friends().getIncomingRequests(bob).size());

        // Cancelling outgoing request removes it from both sender & target caches and storage
        assertEquals(FriendService.ActionStatus.SUCCESS, core.friends().cancelRequest(alice, bob).status());
        assertTrue(core.friends().getOutgoingRequests(alice).isEmpty());
        assertTrue(core.friends().getIncomingRequests(bob).isEmpty());
        assertEquals(FriendService.ActionStatus.REQUEST_NOT_FOUND, core.friends().cancelRequest(alice, bob).status());
    }

    @Test
    void customLimitResolverControlsFriendsPartiesAndChannels() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID charlie = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");
        core.friends().loadPlayer(charlie, "Charlie");

        // Cap Alice to 1 friend, 2 party members, 1 channel
        core.setLimitResolver(new LimitResolver() {
            @Override public int maxFriends(UUID u, int d) { return u.equals(alice) ? 1 : d; }
            @Override public int maxPartySize(UUID u, int d) { return u.equals(alice) ? 2 : d; }
            @Override public int maxChannelsOwned(UUID u, int d) { return u.equals(alice) ? 1 : d; }
        });

        // Friends cap = 1
        core.friends().sendRequest(alice, "Alice", bob, "Bob");
        core.friends().acceptRequest(bob, "Bob", alice);
        assertEquals(FriendService.ActionStatus.MAX_FRIENDS_REACHED,
                core.friends().sendRequest(alice, "Alice", charlie, "Charlie").status());

        // Party size cap = 2
        core.parties().invite(alice, "Alice", bob, "Bob");
        core.parties().acceptInvite(bob, "Bob", alice);
        assertEquals(PartyService.Status.PARTY_FULL,
                core.parties().invite(alice, "Alice", charlie, "Charlie").status());

        // Channel owned cap = 1
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().createChannel(alice, "Alice", "RoomOne", "R1", null, true).status());
        assertEquals(ChannelService.Status.MAX_CHANNELS_OWNED,
                core.channels().createChannel(alice, "Alice", "RoomTwo", "R2", null, true).status());

        // Unlimited (0) lifts all caps
        core.setLimitResolver(new LimitResolver() {
            @Override public int maxFriends(UUID u, int d) { return 0; }
            @Override public int maxPartySize(UUID u, int d) { return 0; }
            @Override public int maxChannelsOwned(UUID u, int d) { return 0; }
        });
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().createChannel(alice, "Alice", "RoomTwo", "R2", null, true).status());
    }

    @Test
    void privateChannelWithPasswordStillRequiresInviteAndPreservesInviteWhenFull() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID charlie = UUID.randomUUID();

        // Create private channel WITH a password
        var created = core.channels().createChannel(alice, "Alice", "Vault", "VLT", "secret", false);
        assertEquals(ChannelService.Status.SUCCESS, created.status());

        // Even with the right password, uninvited Bob must be rejected as PRIVATE_CHANNEL
        assertEquals(ChannelService.Status.PRIVATE_CHANNEL,
                core.channels().joinChannel(bob, "Bob", "Vault", "secret", false).status());

        // Invite Bob, then cap channel size to 1 so join hits CHANNEL_FULL
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().inviteMember(alice, "Alice", "Vault", bob).status());
        SocialFeatureConfig fullCfg = new SocialFeatureConfig(
                true, 50, 120L, true,
                true, 8, 60L, 120L,
                true, 3, 1, 20, 8, 60L,
                "@p", "@f", "#", true, true, true, true, true);
        core.reload(StorageConfig.defaultH2(), fullCfg);
        assertEquals(ChannelService.Status.CHANNEL_FULL,
                core.channels().joinChannel(bob, "Bob", "Vault", null, false).status());
        // Invite must NOT have been consumed on CHANNEL_FULL
        assertEquals(1, core.channels().getInvitesFor(bob).size());

        // Raise cap back -> Bob joins cleanly using preserved invite
        core.reload(StorageConfig.defaultH2(), SocialFeatureConfig.defaults());
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().joinChannel(bob, "Bob", "Vault", null, false).status());
        assertTrue(core.channels().getInvitesFor(bob).isEmpty());
        assertEquals(ChannelService.Status.PRIVATE_CHANNEL,
                core.channels().joinChannel(charlie, "Charlie", "Vault", "secret", false).status());
    }

    @Test
    void channelTagRejectsQuotesAndMiniMessageSyntax() {
        UUID alice = UUID.randomUUID();
        assertEquals(ChannelService.Status.INVALID_NAME,
                core.channels().createChannel(alice, "Alice", "GoodName", "bad\"tag", null, true).status());
        assertEquals(ChannelService.Status.INVALID_NAME,
                core.channels().createChannel(alice, "Alice", "GoodName", "<red>", null, true).status());
    }

    @Test
    void partyInviteDoesNotLeaveOrphanPartyWhenMaxSizeIsOne() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");
        core.setLimitResolver(new LimitResolver() {
            @Override public int maxPartySize(UUID leaderUuid, int fallbackDefault) { return 1; }
        });

        var res = core.parties().invite(alice, "Alice", bob, "Bob");
        assertEquals(PartyService.Status.PARTY_FULL, res.status());
        assertTrue(core.parties().getPartyOf(alice).isEmpty());
    }

    @Test
    void chatRouterIgnoresUnknownHashtagWordsAndRespectsTriggerOnlyMode() {
        UUID alice = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().setChatMode(alice, "Alice", ChatMode.PARTY, null);

        // #123456 is not an existing channel -> must NOT be hijacked
        assertTrue(core.chatRouter().resolveTriggerOnly("#123456 look at this issue").isEmpty());

        // resolveTriggerOnly ignores toggled ChatMode.PARTY so non-social native chats aren't hijacked
        assertTrue(core.chatRouter().resolveTriggerOnly("plain message in global chat").isEmpty());
        assertEquals(ChatMode.FRIENDS,
                core.chatRouter().resolveTriggerOnly("@f explicit trigger").orElseThrow().targetMode());
    }

    @Test
    void partyAndChannelRenamePersistAndUpdateActiveChannelSettings() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        // Party rename (leader succeeds, non-leader rejected, persisted to SQL)
        core.parties().createParty(alice, "Alice", "Old Party");
        core.parties().invite(alice, "Alice", bob, "Bob");
        core.parties().acceptInvite(bob, "Bob", alice);

        assertEquals(PartyService.Status.NO_PERMISSION,
                core.parties().renameParty(bob, "Hijacked").status());
        assertEquals(PartyService.Status.INVALID_NAME,
                core.parties().renameParty(alice, "   ").status());
        var partyRenamed = core.parties().renameParty(alice, "Новая Группа");
        assertEquals(PartyService.Status.SUCCESS, partyRenamed.status());
        assertEquals("Новая Группа", core.parties().getPartyOf(alice).orElseThrow().name());
        assertEquals("Новая Группа", core.storage().loadPartyForPlayer(alice).orElseThrow().name());

        // Channel rename updates DB, cache, default tag, and members' activeChannelName
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().createChannel(alice, "Alice", "Trade", null, null, true).status());
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().createChannel(alice, "Alice", "Taken", "TKN", null, true).status());
        core.friends().setChatMode(alice, "Alice", ChatMode.CHANNEL, "Trade");

        assertEquals(ChannelService.Status.NO_PERMISSION,
                core.channels().renameChannel(bob, "Trade", "Market", null).status());
        assertEquals(ChannelService.Status.ALREADY_EXISTS,
                core.channels().renameChannel(alice, "Trade", "Taken", null).status());

        var chRenamed = core.channels().renameChannel(alice, "Trade", "Рынок", "РНК");
        assertEquals(ChannelService.Status.SUCCESS, chRenamed.status());
        assertTrue(core.channels().getChannel("Trade").isEmpty());
        assertEquals("Рынок", core.channels().getChannel("Рынок").orElseThrow().name());
        assertEquals("РНК", core.channels().getChannel("Рынок").orElseThrow().tag());
        assertEquals("Рынок", core.friends().getCachedSettings(alice).orElseThrow().activeChannelName());
        assertEquals("Рынок", core.storage().loadSettings(alice).orElseThrow().activeChannelName());
    }

    @Test
    void remoteFriendRequestDeniedClearsOutgoingRequestCache() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        core.friends().sendRequest(alice, "Alice", bob, "Bob");
        assertEquals(1, core.friends().getCachedOutgoingRequests(alice).size());

        core.friends().applyRemoteFriendRequestDenied(
                new org.misqzy.flectonesocial.common.network.SyncMessage.FriendRequestDenied("srv-other", alice, bob));
        assertTrue(core.friends().getCachedOutgoingRequests(alice).isEmpty());
    }

    @Test
    void channelMembershipIndexTracksCreateJoinLeaveKickRenameAndDelete() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        core.channels().createChannel(alice, "Alice", "Alpha", "ALP", null, true);
        core.channels().joinChannel(bob, "Bob", "Alpha", null, false);
        assertEquals(1, core.channels().getChannelsOf(alice).size());
        assertEquals(1, core.channels().getChannelsOf(bob).size());

        core.channels().renameChannel(alice, "Alpha", "Beta", "BTA");
        assertEquals(List.of("Beta"), core.channels().getChannelsOf(bob).stream()
                .map(org.misqzy.flectonesocial.common.domain.CustomChannel::name).toList());

        core.channels().kickMember(alice, "Beta", bob);
        assertTrue(core.channels().getChannelsOf(bob).isEmpty());
        assertEquals(1, core.channels().getChannelsOf(alice).size());

        core.channels().deleteChannel(alice, "Beta", false);
        assertTrue(core.channels().getChannelsOf(alice).isEmpty());
    }

    @Test
    void remotePartyDiffReturnsRemovedMembersOnUpdateAndDisband() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        var created = core.parties().createParty(alice, "Alice", "Squad").party();
        core.parties().invite(alice, "Alice", bob, "Bob");
        var withBob = core.parties().acceptInvite(bob, "Bob", alice).party();

        var withoutBob = withBob.withoutMember(bob);
        var removed = core.parties().applyRemotePartyUpdated(
                new org.misqzy.flectonesocial.common.network.SyncMessage.PartyUpdated("srv-other", withoutBob));
        assertEquals(java.util.Set.of(bob), removed);

        var disbandedMembers = core.parties().applyRemotePartyDisbanded(
                new org.misqzy.flectonesocial.common.network.SyncMessage.PartyDisbanded("srv-other", created.id(), alice));
        assertEquals(java.util.Set.of(alice), disbandedMembers);
    }

    @Test
    void transferOwnerEnforcesMaxChannelsOwnedLimit() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.setLimitResolver(new LimitResolver() {
            @Override public int maxFriends(UUID u, int d) { return d; }
            @Override public int maxPartySize(UUID u, int d) { return d; }
            @Override public int maxChannelsOwned(UUID u, int d) { return u.equals(bob) ? 1 : d; }
        });

        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().createChannel(bob, "Bob", "BobRoom", "BOB", null, true).status());
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().createChannel(alice, "Alice", "AliceRoom", "ALC", null, true).status());
        assertEquals(ChannelService.Status.SUCCESS,
                core.channels().joinChannel(bob, "Bob", "AliceRoom", null, false).status());

        assertEquals(ChannelService.Status.MAX_CHANNELS_OWNED,
                core.channels().transferOwner(alice, "AliceRoom", bob).status());
    }

    @Test
    void syncPlayerPartyFromStorageDoesNotDisbandPartyWhenOnlyOneMemberLeft() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        var created = core.parties().createParty(alice, "Alice", "Squad").party();
        core.parties().invite(alice, "Alice", bob, "Bob");
        var withBob = core.parties().acceptInvite(bob, "Bob", alice).party();

        // Simulate Bob leaving on another server (SQL updated without Bob, local cache still has Alice & Bob)
        core.storage().saveParty(withBob.withoutMember(bob));

        core.parties().syncPlayerPartyFromStorage(bob);

        assertTrue(core.parties().getPartyOf(bob).isEmpty());
        assertTrue(core.parties().getPartyOf(alice).isPresent());
        assertEquals(1, core.parties().getPartyOf(alice).orElseThrow().size());
    }

    @Test
    void reverseFriendRequestAutoAcceptsEvenWhenRequesterHasRequestsDisabled() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        core.friends().loadPlayer(alice, "Alice");
        core.friends().loadPlayer(bob, "Bob");

        // Bob disables incoming friend requests, then invites Alice
        core.friends().updateSettings(core.friends().getSettings(bob, "Bob").withFriendRequestsEnabled(false));
        assertEquals(FriendService.ActionStatus.SUCCESS,
                core.friends().sendRequest(bob, "Bob", alice, "Alice").status());

        // Alice sending /friend add Bob must auto-accept Bob's pending request
        assertEquals(FriendService.ActionStatus.AUTO_ACCEPTED,
                core.friends().sendRequest(alice, "Alice", bob, "Bob").status());
        assertTrue(core.friends().areFriends(alice, bob));
    }
}
