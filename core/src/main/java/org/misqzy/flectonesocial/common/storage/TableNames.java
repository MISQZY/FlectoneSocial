package org.misqzy.flectonesocial.common.storage;

import java.util.regex.Pattern;

/**
 * Validated SQL table names with a safe configurable prefix.
 */
public final class TableNames {

    private static final Pattern SAFE_PREFIX = Pattern.compile("^[A-Za-z0-9_]{0,32}$");

    private final String prefix;

    public TableNames(String rawPrefix) {
        String cleaned = rawPrefix == null ? "fs_" : rawPrefix.trim();
        if (!SAFE_PREFIX.matcher(cleaned).matches()) {
            throw new IllegalArgumentException("Invalid table prefix '" + rawPrefix + "' (allowed: [A-Za-z0-9_], max 32 chars)");
        }
        this.prefix = cleaned;
    }

    public String prefix() { return prefix; }
    public String schemaVersion() { return prefix + "schema_version"; }
    public String settings() { return prefix + "player_settings"; }
    public String friends() { return prefix + "friends"; }
    public String friendRequests() { return prefix + "friend_requests"; }
    public String channels() { return prefix + "channels"; }
    public String channelMembers() { return prefix + "channel_members"; }
    public String parties() { return prefix + "parties"; }
    public String partyMembers() { return prefix + "party_members"; }
}
