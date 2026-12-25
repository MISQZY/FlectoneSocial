package org.misqzy.flectonesocial.common.service;

import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyInvite;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.storage.Storage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Manages ephemeral parties, invitations, roles, and cross-server party state sync.
 */
public final class PartyService {

    public enum Status {
        SUCCESS,
        FEATURE_DISABLED,
        ALREADY_IN_PARTY,
        NOT_IN_PARTY,
        TARGET_ALREADY_IN_PARTY,
        TARGET_NOT_IN_PARTY,
        TARGET_INVITES_DISABLED,
        NO_PERMISSION,
        PARTY_FULL,
        INVITE_NOT_FOUND,
        SELF_NOT_ALLOWED,
        PARTY_NOT_FOUND,
        PARTY_NOT_OPEN,
        INVALID_ROLE_CHANGE,
        INVALID_NAME
    }

    public record PartyResult(Status status, Party party, PartyInvite invite) {
        public static PartyResult of(Status status) {
            return new PartyResult(status, null, null);
        }

        public static PartyResult ok(Party party) {
            return new PartyResult(Status.SUCCESS, party, null);
        }
    }

    public static final int MAX_PARTY_NAME_LENGTH = 48;

    private final Platform platform;
    private final NetworkMessenger messenger;
    private final Supplier<Storage> storageSupplier;
    private final Supplier<SocialFeatureConfig> configSupplier;
    private final FriendService friendService;
    private volatile LimitResolver limitResolver = LimitResolver.DEFAULT;
    private volatile SocialEventListener eventListener = SocialEventListener.NOOP;

    private static final int PERSISTENCE_STRIPES = 32;
    private static final long TOMBSTONE_RETENTION_MS = 60_000L;

    private record PersistedState(long lastVersion, long lastFullVersion, boolean disbanded, long updatedAtMillis) {}

    private final Map<UUID, Party> partiesById = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> partyIdByPlayer = new ConcurrentHashMap<>();
    private final ExpiringInviteStore<UUID, PartyInvite> inviteStore = new ExpiringInviteStore<>();
    private final Map<UUID, Long> emptySinceByParty = new ConcurrentHashMap<>();
    private final Map<UUID, PersistedState> persistedStateByParty = new ConcurrentHashMap<>();
    private final AtomicLong mutationSequence = new AtomicLong();
    private final Object partyLock = new Object();
    private final Object[] persistenceLocks = createPersistenceLocks();

    private static Object[] createPersistenceLocks() {
        Object[] locks = new Object[PERSISTENCE_STRIPES];
        for (int i = 0; i < PERSISTENCE_STRIPES; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    private Object persistenceLockFor(UUID partyId) {
        return persistenceLocks[Math.floorMod(partyId.hashCode(), PERSISTENCE_STRIPES)];
    }

    private Party partyOfActorLocked(UUID actorUuid) {
        UUID partyId = partyIdByPlayer.get(actorUuid);
        return partyId == null ? null : partiesById.get(partyId);
    }

    public PartyService(Platform platform, NetworkMessenger messenger,
                        Supplier<SocialFeatureConfig> configSupplier, FriendService friendService) {
        this(platform, messenger, null, configSupplier, friendService);
    }

    public PartyService(Platform platform, NetworkMessenger messenger, Supplier<Storage> storageSupplier,
                        Supplier<SocialFeatureConfig> configSupplier, FriendService friendService) {
        this.platform = platform;
        this.messenger = messenger;
        this.storageSupplier = storageSupplier;
        this.configSupplier = configSupplier;
        this.friendService = friendService;
    }

    public void loadAllFromStorage() {
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        if (storage == null) return;
        List<Party> loaded = storage.loadAllParties();
        Map<UUID, Party> freshParties = new LinkedHashMap<>(loaded.size());
        Map<UUID, UUID> freshByPlayer = new LinkedHashMap<>();
        for (Party p : loaded) {
            freshParties.put(p.id(), p);
            for (UUID memberUuid : p.members().keySet()) {
                freshByPlayer.put(memberUuid, p.id());
            }
        }
        synchronized (partyLock) {
            partiesById.putAll(freshParties);
            partiesById.keySet().retainAll(freshParties.keySet());
            partyIdByPlayer.putAll(freshByPlayer);
            partyIdByPlayer.keySet().retainAll(freshByPlayer.keySet());
            emptySinceByParty.keySet().retainAll(freshParties.keySet());
            persistedStateByParty.clear();
        }
    }

    /**
     * Synchronizes a joining/switching player's party from shared SQL storage so switching to
     * a server that was empty (and missed Velocity plugin-message broadcasts) preserves the party.
     */
    public void syncPlayerPartyFromStorage(UUID playerUuid) {
        if (playerUuid == null) return;
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        if (storage == null) return;
        long startSeq = mutationSequence.get();
        Optional<Party> loadedOpt = storage.loadPartyForPlayer(playerUuid);
        if (loadedOpt.isPresent()) {
            Party incoming = loadedOpt.get();
            synchronized (partyLock) {
                // If any local or remote party mutation occurred while SQL was in flight, do not overwrite with a stale SQL snapshot
                if (mutationSequence.get() != startSeq) {
                    return;
                }
                PersistedState state = persistedStateByParty.get(incoming.id());
                if (state != null && state.disbanded()) {
                    return;
                }
                applyStoragePartySnapshotLocked(incoming);
            }
            return;
        }

        UUID cachedPartyId;
        synchronized (partyLock) {
            if (mutationSequence.get() != startSeq) {
                return;
            }
            cachedPartyId = partyIdByPlayer.get(playerUuid);
        }
        if (cachedPartyId == null) return;

        // Player is not in a party in SQL: check whether the whole party was disbanded or only this player left/was kicked
        Optional<Party> remainingPartyOpt = storage.loadPartyById(cachedPartyId);
        synchronized (partyLock) {
            if (mutationSequence.get() != startSeq) {
                return;
            }
            if (!cachedPartyId.equals(partyIdByPlayer.get(playerUuid))) {
                return;
            }
            if (remainingPartyOpt.isPresent()) {
                PersistedState state = persistedStateByParty.get(cachedPartyId);
                if (state != null && state.disbanded()) {
                    removePartyLocked(cachedPartyId);
                } else {
                    applyStoragePartySnapshotLocked(remainingPartyOpt.get());
                }
            } else {
                removePartyLocked(cachedPartyId);
            }
        }
    }

    private void applyStoragePartySnapshotLocked(Party incoming) {
        Party old = partiesById.put(incoming.id(), incoming);
        if (old != null) {
            for (UUID oldMember : old.members().keySet()) {
                if (!incoming.isMember(oldMember)) {
                    partyIdByPlayer.remove(oldMember, incoming.id());
                }
            }
        }
        for (UUID member : incoming.members().keySet()) {
            UUID prevPartyId = partyIdByPlayer.put(member, incoming.id());
            if (prevPartyId != null && !prevPartyId.equals(incoming.id())) {
                detachMemberFromPartyLocked(prevPartyId, member);
            }
        }
        emptySinceByParty.remove(incoming.id());
    }

    private void detachMemberFromPartyLocked(UUID partyId, UUID memberUuid) {
        Party prevParty = partiesById.get(partyId);
        if (prevParty == null || !prevParty.isMember(memberUuid)) return;
        Party shrunk = prevParty.withoutMember(memberUuid);
        if (shrunk.size() == 0) {
            partiesById.remove(partyId);
            emptySinceByParty.remove(partyId);
        } else {
            if (shrunk.isLeader(memberUuid)) {
                shrunk = shrunk.withLeader(pickNextLeader(shrunk));
            }
            partiesById.put(partyId, shrunk);
        }
    }

    public void setEventListener(SocialEventListener listener) {
        this.eventListener = listener == null ? SocialEventListener.NOOP : listener;
    }

    public void setLimitResolver(LimitResolver limitResolver) {
        this.limitResolver = limitResolver == null ? LimitResolver.DEFAULT : limitResolver;
    }

    public Optional<Party> getPartyOf(UUID playerUuid) {
        if (playerUuid == null) return Optional.empty();
        UUID partyId = partyIdByPlayer.get(playerUuid);
        return partyId == null ? Optional.empty() : Optional.ofNullable(partiesById.get(partyId));
    }

    public Optional<Party> getPartyById(UUID partyId) {
        return partyId == null ? Optional.empty() : Optional.ofNullable(partiesById.get(partyId));
    }

    public boolean areInSameParty(UUID first, UUID second) {
        if (first == null || second == null) return false;
        UUID firstParty = partyIdByPlayer.get(first);
        return firstParty != null && firstParty.equals(partyIdByPlayer.get(second));
    }

    public Collection<Party> allParties() {
        return List.copyOf(partiesById.values());
    }

    public List<Party> getOpenParties() {
        return partiesById.values().stream()
                .filter(Party::open)
                .toList();
    }

    public List<PartyInvite> getInvitesFor(UUID targetUuid) {
        long now = System.currentTimeMillis();
        return inviteStore.getAllValid(
                targetUuid,
                now,
                i -> i.isExpired(now),
                i -> partiesById.containsKey(i.partyId()));
    }

    public PartyResult createParty(UUID leaderUuid, String leaderName, String customName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);

        Party created;
        long seq;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(leaderUuid)) {
                return PartyResult.of(Status.ALREADY_IN_PARTY);
            }
            long now = System.currentTimeMillis();
            UUID partyId = UUID.randomUUID();
            String name = sanitizePartyName(customName, leaderName);
            Map<UUID, PartyMember> members = new LinkedHashMap<>();
            members.put(leaderUuid, new PartyMember(leaderUuid, leaderName, PartyRole.LEADER, now));
            created = new Party(partyId, name, leaderUuid, false, now, members);
            partiesById.put(partyId, created);
            partyIdByPlayer.put(leaderUuid, partyId);
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(created, seq, false);
        eventListener.onPartyCreated(created);
        return PartyResult.ok(created);
    }

    public PartyResult invite(UUID inviterUuid, String inviterName, UUID targetUuid, String targetName) {
        return invite(inviterUuid, inviterName, targetUuid, targetName, null);
    }

    public PartyResult invite(UUID inviterUuid, String inviterName, UUID targetUuid, String targetName,
                              String defaultPartyName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);
        if (inviterUuid.equals(targetUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        if (!friendService.getSettings(targetUuid, targetName).partyInvitesEnabled()) {
            return PartyResult.of(Status.TARGET_INVITES_DISABLED);
        }

        Party party;
        PartyInvite invite;
        boolean newlyCreated = false;
        long seq = 0L;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(targetUuid)) {
                return PartyResult.of(Status.TARGET_ALREADY_IN_PARTY);
            }
            UUID existingId = partyIdByPlayer.get(inviterUuid);
            if (existingId == null) {
                int maxSize = limitResolver.maxPartySize(inviterUuid, cfg.maxPartySize());
                if (maxSize > 0 && maxSize <= 1) {
                    return PartyResult.of(Status.PARTY_FULL);
                }
                long now = System.currentTimeMillis();
                UUID partyId = UUID.randomUUID();
                Map<UUID, PartyMember> members = new LinkedHashMap<>();
                members.put(inviterUuid, new PartyMember(inviterUuid, inviterName, PartyRole.LEADER, now));
                String resolvedName = sanitizePartyName(defaultPartyName, inviterName);
                party = new Party(partyId, resolvedName, inviterUuid, false, now, members);
                partiesById.put(partyId, party);
                partyIdByPlayer.put(inviterUuid, partyId);
                newlyCreated = true;
                seq = mutationSequence.incrementAndGet();
            } else {
                party = partiesById.get(existingId);
                if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
                PartyMember inviterMember = party.member(inviterUuid).orElse(null);
                if (inviterMember == null || !inviterMember.role().canInvite()) {
                    return PartyResult.of(Status.NO_PERMISSION);
                }
                int maxSize = limitResolver.maxPartySize(party.leaderUuid(), cfg.maxPartySize());
                if (maxSize > 0 && party.size() >= maxSize) {
                    return PartyResult.of(Status.PARTY_FULL);
                }
            }
            long expiresAt = System.currentTimeMillis() + Math.max(10L, cfg.partyInviteExpireSeconds()) * 1_000L;
            invite = new PartyInvite(party.id(), inviterUuid, inviterName, targetUuid, expiresAt);
            inviteStore.put(targetUuid, party.id(), invite);
        }

        if (newlyCreated) {
            broadcastPartyUpdated(party, seq, false);
            eventListener.onPartyCreated(party);
        }
        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.PartyInviteSent(
                    platform.serverId(), party.id(), inviterUuid, inviterName, targetUuid, invite.expiresAtMillis()));
        }
        return new PartyResult(Status.SUCCESS, party, invite);
    }

    public PartyResult acceptInvite(UUID playerUuid, String playerName, UUID inviterOrPartyUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);

        Party updated;
        long seq;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(playerUuid)) {
                return PartyResult.of(Status.ALREADY_IN_PARTY);
            }
            long now = System.currentTimeMillis();
            PartyInvite chosen = inviteStore.findFirst(
                    playerUuid,
                    now,
                    i -> i.isExpired(now),
                    inv -> inviterOrPartyUuid == null
                            || inv.partyId().equals(inviterOrPartyUuid)
                            || inv.inviterUuid().equals(inviterOrPartyUuid));
            if (chosen == null) return PartyResult.of(Status.INVITE_NOT_FOUND);

            Party party = partiesById.get(chosen.partyId());
            if (party == null) {
                inviteStore.remove(playerUuid, chosen.partyId());
                return PartyResult.of(Status.PARTY_NOT_FOUND);
            }
            int maxSize = limitResolver.maxPartySize(party.leaderUuid(), cfg.maxPartySize());
            if (maxSize > 0 && party.size() >= maxSize) {
                return PartyResult.of(Status.PARTY_FULL);
            }
            updated = party.withMember(new PartyMember(playerUuid, playerName, PartyRole.MEMBER, now));
            partiesById.put(updated.id(), updated);
            partyIdByPlayer.put(playerUuid, updated.id());
            inviteStore.remove(playerUuid, chosen.partyId());
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(updated, seq, false);
        eventListener.onPartyMemberJoined(updated, playerUuid);
        return PartyResult.ok(updated);
    }

    public PartyResult leave(UUID playerUuid) {
        Party previous;
        Party updated = null;
        boolean disbanded = false;
        long seq;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.remove(playerUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            previous = partiesById.get(partyId);
            if (previous == null) return PartyResult.of(Status.NOT_IN_PARTY);

            Party remaining = previous.withoutMember(playerUuid);
            if (remaining.size() == 0) {
                partiesById.remove(partyId);
                emptySinceByParty.remove(partyId);
                disbanded = true;
            } else {
                if (remaining.isLeader(playerUuid)) {
                    UUID nextLeader = pickNextLeader(remaining);
                    remaining = remaining.withLeader(nextLeader);
                }
                partiesById.put(partyId, remaining);
                updated = remaining;
            }
            seq = mutationSequence.incrementAndGet();
        }

        eventListener.onPartyMemberLeft(previous, playerUuid, false);
        if (disbanded) {
            broadcastPartyDisbanded(previous.id(), playerUuid, seq);
            eventListener.onPartyDisbanded(previous, playerUuid);
            return PartyResult.ok(previous);
        }
        broadcastPartyUpdated(updated, seq, false);
        return PartyResult.ok(updated);
    }

    public PartyResult kick(UUID actorUuid, UUID targetUuid) {
        if (actorUuid.equals(targetUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        Party updated;
        long seq;
        synchronized (partyLock) {
            Party party = partyOfActorLocked(actorUuid);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);

            PartyMember actor = party.member(actorUuid).orElse(null);
            PartyMember target = party.member(targetUuid).orElse(null);
            if (target == null) return PartyResult.of(Status.TARGET_NOT_IN_PARTY);
            if (actor == null || !actor.role().canKick(target.role())) {
                return PartyResult.of(Status.NO_PERMISSION);
            }

            updated = party.withoutMember(targetUuid);
            partiesById.put(party.id(), updated);
            partyIdByPlayer.remove(targetUuid);
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(updated, seq, false);
        eventListener.onPartyMemberLeft(updated, targetUuid, true);
        return PartyResult.ok(updated);
    }

    public PartyResult transferLeader(UUID actorUuid, UUID newLeaderUuid) {
        if (actorUuid.equals(newLeaderUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        Party updated;
        long seq;
        synchronized (partyLock) {
            Party party = partyOfActorLocked(actorUuid);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);
            if (!party.isMember(newLeaderUuid)) return PartyResult.of(Status.TARGET_NOT_IN_PARTY);

            updated = party.withLeader(newLeaderUuid);
            partiesById.put(party.id(), updated);
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(updated, seq, false);
        return PartyResult.ok(updated);
    }

    public PartyResult setMemberRole(UUID actorUuid, UUID targetUuid, PartyRole newRole) {
        if (actorUuid.equals(targetUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);
        if (newRole == null || newRole == PartyRole.LEADER) return PartyResult.of(Status.INVALID_ROLE_CHANGE);

        Party updated;
        long seq;
        synchronized (partyLock) {
            Party party = partyOfActorLocked(actorUuid);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            PartyMember target = party.member(targetUuid).orElse(null);
            if (target == null) return PartyResult.of(Status.TARGET_NOT_IN_PARTY);
            if (target.role() == newRole) return PartyResult.of(Status.INVALID_ROLE_CHANGE);

            updated = party.withMember(target.withRole(newRole));
            partiesById.put(party.id(), updated);
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(updated, seq, false);
        return PartyResult.ok(updated);
    }

    public void onPlayerOnline(UUID playerUuid) {
        if (playerUuid == null) return;
        UUID partyId = partyIdByPlayer.get(playerUuid);
        if (partyId != null) {
            emptySinceByParty.remove(partyId);
        }
    }

    public void onPlayerOffline(UUID playerUuid, Predicate<UUID> isOnline) {
        if (playerUuid == null) return;
        long now = System.currentTimeMillis();
        Party disbanded = null;
        long disbandSeq = 0L;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(playerUuid);
            if (partyId == null) return;
            Party party = partiesById.get(partyId);
            if (party == null) return;

            boolean anyOtherOnline = party.members().keySet().stream()
                    .anyMatch(id -> !id.equals(playerUuid) && isOnline.test(id));
            if (!anyOtherOnline) {
                SocialFeatureConfig cfg = configSupplier.get();
                long graceSeconds = cfg.partyDisbandEmptySeconds();
                // On proxy networks, avoid instant disband on server switch even when graceSeconds == 0
                boolean proxyActive = cfg.proxySyncEnabled() && messenger.isEnabled();
                if (graceSeconds == 0 && !proxyActive) {
                    disbanded = removePartyLocked(partyId);
                    disbandSeq = mutationSequence.incrementAndGet();
                } else if (graceSeconds >= 0) {
                    emptySinceByParty.putIfAbsent(partyId, now);
                }
            }
        }
        if (disbanded != null) {
            broadcastPartyDisbanded(disbanded.id(), disbanded.leaderUuid(), disbandSeq);
            eventListener.onPartyDisbanded(disbanded, disbanded.leaderUuid());
        }
    }

    public int purgeEmptyParties(Predicate<UUID> isOnline, long nowMillis) {
        SocialFeatureConfig cfg = configSupplier.get();
        long graceSeconds = cfg.partyDisbandEmptySeconds();
        if (graceSeconds < 0) return 0;
        boolean proxyActive = cfg.proxySyncEnabled() && messenger.isEnabled();
        // Enforce a minimum 15s grace window on proxy networks so cross-server switches never disband active parties
        long effectiveGraceSeconds = (proxyActive && graceSeconds < 15L) ? 15L : graceSeconds;
        long graceMillis = effectiveGraceSeconds * 1_000L;

        List<Party> toDisband = new ArrayList<>();
        long disbandSeq = 0L;
        synchronized (partyLock) {
            for (Party party : new ArrayList<>(partiesById.values())) {
                boolean anyOnline = party.members().keySet().stream().anyMatch(isOnline);
                if (anyOnline) {
                    emptySinceByParty.remove(party.id());
                } else {
                    Long since = emptySinceByParty.putIfAbsent(party.id(), nowMillis);
                    if (since != null && (nowMillis - since) >= graceMillis) {
                        Party removed = removePartyLocked(party.id());
                        if (removed != null) toDisband.add(removed);
                    } else if (since == null && graceMillis == 0L) {
                        Party removed = removePartyLocked(party.id());
                        if (removed != null) toDisband.add(removed);
                    }
                }
            }
            if (!toDisband.isEmpty()) {
                disbandSeq = mutationSequence.incrementAndGet();
            }
        }
        for (Party p : toDisband) {
            broadcastPartyDisbanded(p.id(), p.leaderUuid(), disbandSeq);
            eventListener.onPartyDisbanded(p, p.leaderUuid());
        }
        return toDisband.size();
    }

    private Party removePartyLocked(UUID partyId) {
        emptySinceByParty.remove(partyId);
        Party removed = partiesById.remove(partyId);
        if (removed != null) {
            for (UUID memberUuid : removed.members().keySet()) {
                partyIdByPlayer.remove(memberUuid, partyId);
            }
        }
        return removed;
    }

    public PartyResult renameParty(UUID actorUuid, String rawNewName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);
        if (rawNewName == null || rawNewName.isBlank()) return PartyResult.of(Status.INVALID_NAME);

        String trimmed = rawNewName.trim();
        if (trimmed.length() > MAX_PARTY_NAME_LENGTH) {
            trimmed = trimmed.substring(0, MAX_PARTY_NAME_LENGTH).trim();
        }
        if (trimmed.isEmpty()) return PartyResult.of(Status.INVALID_NAME);

        Party updated;
        long seq;
        synchronized (partyLock) {
            Party party = partyOfActorLocked(actorUuid);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            updated = party.withName(trimmed);
            partiesById.put(party.id(), updated);
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(updated, seq, true);
        return PartyResult.ok(updated);
    }

    public PartyResult toggleOpen(UUID actorUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);

        Party updated;
        long seq;
        synchronized (partyLock) {
            Party party = partyOfActorLocked(actorUuid);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            updated = party.withOpen(!party.open());
            partiesById.put(party.id(), updated);
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(updated, seq, true);
        return PartyResult.ok(updated);
    }

    public PartyResult joinOpenParty(UUID playerUuid, String playerName, UUID leaderUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);
        if (playerUuid.equals(leaderUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        Party updated;
        long seq;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(playerUuid)) {
                return PartyResult.of(Status.ALREADY_IN_PARTY);
            }
            Party party = partyOfActorLocked(leaderUuid);
            if (party == null) return PartyResult.of(Status.PARTY_NOT_FOUND);
            if (!party.open()) return PartyResult.of(Status.PARTY_NOT_OPEN);
            int maxSize = limitResolver.maxPartySize(party.leaderUuid(), cfg.maxPartySize());
            if (maxSize > 0 && party.size() >= maxSize) {
                return PartyResult.of(Status.PARTY_FULL);
            }

            updated = party.withMember(new PartyMember(playerUuid, playerName, PartyRole.MEMBER, System.currentTimeMillis()));
            partiesById.put(party.id(), updated);
            partyIdByPlayer.put(playerUuid, party.id());
            inviteStore.remove(playerUuid, party.id());
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyUpdated(updated, seq, false);
        eventListener.onPartyMemberJoined(updated, playerUuid);
        return PartyResult.ok(updated);
    }

    public PartyResult disband(UUID actorUuid) {
        Party removed;
        long seq;
        synchronized (partyLock) {
            Party party = partyOfActorLocked(actorUuid);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            removed = removePartyLocked(party.id());
            seq = mutationSequence.incrementAndGet();
        }

        broadcastPartyDisbanded(removed.id(), actorUuid, seq);
        eventListener.onPartyDisbanded(removed, actorUuid);
        return PartyResult.ok(removed);
    }

    /** Applies a remote party snapshot and returns the UUIDs of members removed from the party. */
    public Set<UUID> applyRemotePartyUpdated(SyncMessage.PartyUpdated msg) {
        if (msg.originServer().equals(platform.serverId())) return Set.of();
        Party incoming = msg.party();
        Set<UUID> removedMembers = new LinkedHashSet<>();
        synchronized (partyLock) {
            Party old = partiesById.put(incoming.id(), incoming);
            if (old != null) {
                for (UUID oldMember : old.members().keySet()) {
                    if (!incoming.isMember(oldMember)) {
                        partyIdByPlayer.remove(oldMember, incoming.id());
                        removedMembers.add(oldMember);
                    }
                }
            }
            for (UUID member : incoming.members().keySet()) {
                UUID prevPartyId = partyIdByPlayer.put(member, incoming.id());
                if (prevPartyId != null && !prevPartyId.equals(incoming.id())) {
                    detachMemberFromPartyLocked(prevPartyId, member);
                }
            }
            mutationSequence.incrementAndGet();
        }
        return removedMembers;
    }

    /** Applies a remote party disband and returns the UUIDs of former party members. */
    public Set<UUID> applyRemotePartyDisbanded(SyncMessage.PartyDisbanded msg) {
        if (msg.originServer().equals(platform.serverId())) return Set.of();
        Set<UUID> formerMembers;
        synchronized (partyLock) {
            Party removed = removePartyLocked(msg.partyId());
            formerMembers = removed != null ? Set.copyOf(removed.members().keySet()) : Set.of();
            mutationSequence.incrementAndGet();
        }
        synchronized (persistenceLockFor(msg.partyId())) {
            PersistedState prev = persistedStateByParty.get(msg.partyId());
            long version = prev != null ? prev.lastVersion() : 0L;
            persistedStateByParty.put(msg.partyId(),
                    new PersistedState(version, Long.MAX_VALUE, true, System.currentTimeMillis()));
        }
        return formerMembers;
    }

    public void applyRemotePartyInvite(SyncMessage.PartyInviteSent msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        PartyInvite invite = new PartyInvite(
                msg.partyId(), msg.inviterUuid(), msg.inviterName(), msg.targetUuid(), msg.expiresAtMillis());
        inviteStore.put(msg.targetUuid(), msg.partyId(), invite);
    }

    public void purgeExpiredInvites() {
        long now = System.currentTimeMillis();
        inviteStore.purgeExpired(
                i -> i.isExpired(now),
                i -> partiesById.containsKey(i.partyId()));
        persistedStateByParty.entrySet().removeIf(entry -> {
            PersistedState st = entry.getValue();
            return (st.disbanded() || !partiesById.containsKey(entry.getKey()))
                    && (now - st.updatedAtMillis()) >= TOMBSTONE_RETENTION_MS;
        });
    }

    private static UUID pickNextLeader(Party party) {
        List<PartyMember> members = new ArrayList<>(party.memberList());
        for (PartyMember m : members) {
            if (m.role() == PartyRole.MODERATOR) return m.uuid();
        }
        return members.getFirst().uuid();
    }

    private void broadcastPartyUpdated(Party party, long version, boolean metadataOnly) {
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        boolean proxyEnabled = configSupplier.get().proxySyncEnabled() && messenger.isEnabled();
        synchronized (persistenceLockFor(party.id())) {
            PersistedState prev = persistedStateByParty.get(party.id());
            if (prev != null && prev.disbanded()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (prev != null && version <= prev.lastVersion()) {
                if (metadataOnly || version <= prev.lastFullVersion()) {
                    return;
                }
                // A newer metadataOnly update ran ahead of this full member write; persist the latest live snapshot
                Party latest = partiesById.get(party.id());
                if (latest == null) {
                    return;
                }
                if (storage != null) {
                    storage.saveParty(latest);
                }
                persistedStateByParty.put(party.id(),
                        new PersistedState(prev.lastVersion(), prev.lastVersion(), false, now));
                if (proxyEnabled) {
                    messenger.send(new SyncMessage.PartyUpdated(platform.serverId(), latest));
                }
                return;
            }

            boolean canUseMetadataOnly = metadataOnly
                    && prev != null
                    && prev.lastFullVersion() == prev.lastVersion();
            if (storage != null) {
                if (canUseMetadataOnly) {
                    storage.savePartyMetadata(party);
                } else {
                    storage.saveParty(party);
                }
            }
            long nextFullVersion = canUseMetadataOnly ? prev.lastFullVersion() : version;
            persistedStateByParty.put(party.id(), new PersistedState(version, nextFullVersion, false, now));
            if (proxyEnabled) {
                messenger.send(new SyncMessage.PartyUpdated(platform.serverId(), party));
            }
        }
    }

    private void broadcastPartyDisbanded(UUID partyId, UUID actorUuid, long version) {
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        boolean proxyEnabled = configSupplier.get().proxySyncEnabled() && messenger.isEnabled();
        synchronized (persistenceLockFor(partyId)) {
            PersistedState prev = persistedStateByParty.get(partyId);
            if (prev != null && prev.disbanded()) {
                return;
            }
            if (storage != null) {
                storage.deleteParty(partyId);
            }
            long effectiveVersion = prev != null ? Math.max(version, prev.lastVersion()) : version;
            persistedStateByParty.put(partyId,
                    new PersistedState(effectiveVersion, Long.MAX_VALUE, true, System.currentTimeMillis()));
            if (proxyEnabled) {
                messenger.send(new SyncMessage.PartyDisbanded(platform.serverId(), partyId, actorUuid));
            }
        }
    }

    private static String sanitizePartyName(String raw, String leaderName) {
        String candidate = (raw == null || raw.isBlank()) ? leaderName + "'s Party" : raw.trim();
        if (candidate.length() > MAX_PARTY_NAME_LENGTH) {
            candidate = candidate.substring(0, MAX_PARTY_NAME_LENGTH).trim();
        }
        return candidate.isEmpty() ? leaderName + "'s Party" : candidate;
    }
}
