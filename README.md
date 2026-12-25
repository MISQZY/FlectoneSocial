<div align="center">
  <h3>
    <a href="README.md">EN</a> |
    <a href="README-RU.md">RU</a>
  </h3>
</div>

<div align="center">
  <img src="assets/logo.png" alt="FlectoneSocial Logo" width="160">

  <h1>FlectoneSocial – Friends, Parties &amp; Custom Channels for FlectonePulse!</h1>

  <p>
    <img src="https://flectone.net/assets/badges/bukkit.webp" alt="bukkit">
    <img src="https://flectone.net/assets/badges/spigot.webp" alt="spigot">
    <img src="https://flectone.net/assets/badges/paper.webp" alt="paper">
    <img src="https://flectone.net/assets/badges/purpur.webp" alt="purpur">
    <img src="https://flectone.net/assets/badges/folia.webp" alt="folia">
    <img src="https://flectone.net/assets/badges/fabric.webp" alt="fabric">
    <img src="https://flectone.net/assets/badges/neoforge.webp" alt="neoforge">
    <img src="https://flectone.net/assets/badges/sponge.webp" alt="sponge">
    <img src="https://flectone.net/assets/badges/hytale.webp" alt="hytale">
    <img src="https://flectone.net/assets/badges/bungeecord.webp" alt="bungeecord">
    <img src="https://flectone.net/assets/badges/velocity.webp" alt="velocity">
  </p>

  <p>
    Native <strong>FlectonePulse 1.16.0+</strong> addon providing dynamic social groups,
    native FlectonePulse chat types (<code>party</code>, <code>friends</code>, <code>channel</code>) integrated into <code>/chatsetting</code>,
    paginated FlectonePulse-styled lists, relational placeholders, dynamic limits, and cross-server sync over Proxy &amp; Redis.
  </p>
</div>

## What is FlectoneSocial?

**FlectoneSocial** extends [FlectonePulse](https://github.com/Flectone/FlectonePulse) with the social layer that core chat plugins leave out: **persistent friends**, **temporary parties**, and **player-created chat channels** (with full Unicode/Cyrillic support) — built on the same asynchronous, modular philosophy as FlectonePulse and `FlectoneGrowth`.

Social chats (`party`, `friends`, `channel`) are registered **directly into FlectonePulse's native `message.yml → chat.types`**, `permission.yml`, `command.yml → chatsetting`, and `localizations/*.yml`, and rendered through `MessagePipeline.messageTag` + `<display_name>` — so triggers, sounds, cooldowns, `<fcolor:N>`, emojis, `%item%`, `%coords%`, per-player localization (`by_player`), mutes, ignores, vanish, and `/spy` work natively out of the box.

### Why FlectoneSocial?

| Feature | FlectoneSocial | Standalone social plugin |
|---|:---:|:---:|
| Native FlectonePulse 1.16.0+ Addon (`@Addon`, `AddonConfigRegistry`, `EnableEvent(INIT)`) | ✅ | ❌ |
| Registers `party`, `friends`, `channel` natively in `message.yml → chat.types` &amp; `/chatsetting` | ✅ | ❌ |
| Fully asynchronous SQL I/O (H2, MySQL, MariaDB via HikariCP + Libby) | ✅ | ⚠️ |
| Cross-server sync via FlectonePulse Proxy &amp; Redis (no extra proxy jar, seamless server switches!) | ✅ | ❌ |
| Works on Paper, Spigot, Folia, Fabric, NeoForge, Sponge &amp; Hytale | ✅ | ❌ |
| Respects FlectonePulse Mute, Ignore, Vanish &amp; `/spy` natively | ✅ | ❌ |
| Optional **Simple Voice Chat** integration for party &amp; channel voice groups | ✅ | ❌ |
| Per-player client language (`en_us` / `ru_ru`) &amp; customizable localized roles | ✅ | ❌ |
| Native FlectonePulse paginated lists (`▋`, `← Page: X/Y →`, `<target>`) &amp; Brigadier tab-complete | ✅ | ⚠️ |
| Relational `<same_party>` / `<same_friend>` tags (supporting `<fcolor:N>`) &amp; PAPI `%rel_*%` | ✅ | ❌ |
| Dynamic permission-based limits (LuckPerms / Vault / PermissionChecker) | ✅ | ⚠️ |
| Atomic hot-reload without leaking DB connection pools | ✅ | ❌ |

---

## 📦 Which build should I download? (`Addon` vs `Bukkit`)

> [!IMPORTANT]
> **Install only ONE of the two JARs — never both on the same server.** Both bundles contain the same core logic and register the `flectonesocial` addon into FlectonePulse. If both are accidentally present, the Bukkit plugin detects the already-registered addon and disables itself safely with a warning.

| Comparison | `FlectoneSocial-Addon-<ver>.jar` | `FlectoneSocial-Bukkit-<ver>.jar` |
|---|:---:|:---:|
| **Install folder** | `FlectonePulse/addons/` | `plugins/` |
| **How it loads** | Discovered by FlectonePulse via `flectonepulse.yml` (`AddonClassLoader`) | Loaded as a Bukkit plugin via `plugin.yml`, hooks early via `EnableEvent(INIT)` + `AddonRegistry.register()` |
| **Supported platforms** | **All** FlectonePulse platforms: Paper, Spigot, Folia, **Fabric, NeoForge, Sponge, Hytale** | **Spigot, Paper, Purpur, Folia** |
| **`storage.yml` &amp; H2 DB location** | `FlectonePulse/addons/flectonesocial/` | `plugins/FlectoneSocial/` |
| **Friends, Parties, Channels, Native Chats, Cross-Server Sync, `<party_name>` / `<same_party>` tags** | ✅ Identical | ✅ Identical |
| **`PlaceholderAPI` (`%flectonesocial_*%` &amp; `%rel_flectonesocial_*%`)** | ❌ Not available | ✅ Built-in |
| **Simple Voice Chat integration (`/party voice`, `/channel voice`, auto-join)** | ❌ Not available | ✅ Built-in (`softdepend`) |
| **Bukkit Public API (`ServicesManager`) &amp; Bukkit Events** | ❌ Not available | ✅ Built-in |
| **Dynamic LuckPerms limits** | Configured tiers in `config.yml` + `.unlimited` | **Any arbitrary number** (`flectonesocial.friends.limit.137`) via `Player#getEffectivePermissions()` |
| **Delayed Pulse startup / runtime restart hook** | Managed directly by FlectonePulse | Safe `FlectonePulseLifecycleHook` (Folia-ready, survives restarts &amp; reloads) |

**Rule of thumb:**
* Running **Paper / Purpur / Spigot / Folia**? → Use **`FlectoneSocial-Bukkit`** (everything from standalone + PlaceholderAPI + relational `%rel_*%` + Bukkit API/Events + arbitrary LuckPerms numeric limits).
* Running **Fabric / NeoForge / Sponge / Hytale** (or want a pure cross-platform jar in `addons/`)? → Use **`FlectoneSocial-Addon`**.

---

## ⚙️ Requirements

* **Java 21+**
* **FlectonePulse 1.16.0+** (with official Addon API)
* *(Optional, Bukkit build)* **PlaceholderAPI 2.12+**, **LuckPerms**, and **Simple Voice Chat 2.6+**

---

## 📁 Configuration &amp; Storage

FlectoneSocial integrates cleanly into FlectonePulse's native files (with auto-generated YAML comments and native `FLogger` output) without duplicating settings:

| File &amp; Section | Purpose |
|---|---|
| `FlectonePulse/config.yml` → `addons.flectonesocial` | Core switches, `proxy_sync`, moderation hooks (`respect_mutes`, `respect_ignores`, `respect_vanish`, `spy_social_chat`), limit tiers, friend/party/channel limits, and `voice` settings (`enable`, `auto_join_party`, `group_type`, `hidden_groups`) |
| `FlectonePulse/message.yml` → `chat.types.{party, friends, channel}` | **Native FlectonePulse chats**: `enable`, `trigger` (`@p`, `@f`, `#`), `priority`, `range`, `destination`, `cooldown`, `sound`, `null_receiver` |
| `FlectonePulse/message.yml` → `addons.flectonesocial` | Command/notification destinations and optional relational tags (`placeholders.same_party`, `placeholders.same_friend`) |
| `FlectonePulse/command.yml` → `addons.flectonesocial` &amp; `chatsetting.menu.chat.types` | Command aliases, `per_page` list sizes, and `/chatsetting` GUI chat entries (`party`, `friends`, `channel`) |
| `FlectonePulse/permission.yml` → `addons.flectonesocial` &amp; `message.chat.types` | Command permissions and native chat permissions (`cooldown_bypass`, `sound`) |
| `FlectonePulse/localizations/*.yml` → `addons.flectonesocial`, `message.chat.types`, `command.chatsetting.menu.chat.types` | Localized messages, paginated list templates, customizable `roles` (`party.*`, `channel.*`), chat formats, and `/chatsetting` descriptions |
| `storage.yml` (in addon/plugin data folder) | SQL backend (`H2`, `MYSQL`, `MARIADB`), table prefix, HikariCP pool settings |

> SQL JDBC drivers (`H2`, `MySQL`, `MariaDB`) are downloaded lazily at runtime into `libs/` with pinned SHA-256 verification inside an isolated classloader (via Libby).

---

## 💬 Commands &amp; Features

All commands use FlectonePulse's native `SingleMessageParser` / `MessageParser` for full **Brigadier tab-completion** (vanish-aware online players, incoming requests, friends, open party leaders, party members, joinable/joined/moderated channels, channel members, and page numbers).

### 🤝 Friends (`/friend`, `/friends`, `/f`)
| Command / Trigger | Description |
|---|---|
| `/friend add <player>` | Send a friend request (mutual requests auto-accept; respects `/ignore`) |
| `/friend accept <player>` / `deny <player>` / `cancel <player>` | Accept or deny an incoming request, or cancel an outgoing request |
| `/friend remove <player>` | Remove a friend |
| `/friend [list] [page]` | Paginated FlectonePulse-style list with native `<target>` display names, `[+Party]`, and `✕` |
| `/friend requests [page]` | Paginated incoming (`[Accept]` / `[Deny]`) and outgoing (`[Cancel]`) requests |
| `/friend toggle <requests\|notify\|party\|voice>` | Toggle incoming friend requests, join/quit notifications, party invites, or personal party voice auto-join |
| `/friend chat [message]` / `@f <msg>` / `/chatsetting` | Send a message to online friends or toggle native `friends` chat |

### 🎉 Parties (`/party`, `/p`)
| Command / Trigger | Description |
|---|---|
| `/party create [name]` | Create a new party (supports Cyrillic/Unicode and multi-word names) |
| `/party rename <name>` | Rename the current party (leader only; syncs across servers &amp; updates voice group) |
| `/party invite <player>` / `accept [sender]` | Invite a player or accept a pending party invite |
| `/party open` / `/party join <leader>` | Toggle open party mode and let players join directly without an invite |
| `/party [list] [page]` | Paginated roster (`size/max`) with localized roles and leader controls (`↑`/`↓`, `★`, `✕`) |
| `/party promote <player>` / `demote <player>` | Promote/demote party moderators |
| `/party kick <player>` / `transfer <player>` | Kick a member or transfer leadership |
| `/party leave` / `disband` | Leave (auto-promotes next leader) or disband the party |
| `/party chat [message]` / `@p <msg>` / `/chatsetting` | Send party chat or toggle native `party` chat |
| `/party voice` | Toggle connection to the party's Simple Voice Chat group (Bukkit build) |

> Active parties are persisted in SQL across proxy server switches (including empty backend servers) and automatically disbanded after `parties.disband_empty_seconds` when all members go offline (checked every 15s).

### 🏠 Custom Channels (`/channel`, `/ch`, `/room`)
| Command / Trigger | Description |
|---|---|
| `/channel create <name> [tag] [password]` | Create a persistent SQL-backed room (supports Latin, Cyrillic &amp; Unicode names, optional PBKDF2-HMAC-SHA256 password) |
| `/channel rename <name> <newName> [newTag]` | Rename a channel and optionally update its tag (owner only; preserves members' active channel) |
| `/channel join <name> [password]` / `leave <name>` | Join or leave a channel (valid invite bypasses private/password restrictions) |
| `/channel [list] [page]` | Paginated list with hover info and clickable `[Join]` / `[Chat]` / `[Info]` |
| `/channel info <name>` | View channel owner, tag, visibility, lock status, and members with localized roles |
| `/channel invite <name> <player>` | Invite a player to a private or locked channel |
| `/channel kick <name> <player>` / `mute <name> <player>` | Kick or toggle mute for a member |
| `/channel promote` / `demote` / `transfer` | Manage channel moderators and ownership |
| `/channel visibility <name>` / `password <name> [pass]` | Toggle public/private visibility or update/remove password |
| `/channel delete <name>` | Delete a channel (owner or `flectonesocial.admin`) |
| `/channel chat <name> [msg]` / `#<name> <msg>` / `/chatsetting` | Send a channel message or toggle native `channel` chat |
| `/channel voice <name>` | Toggle connection to the channel's Simple Voice Chat group (respects membership &amp; channel mute) |

### 🛠️ Admin (`/flectonesocial`, `/fsocial`)
| Command | Description |
|---|---|
| `/flectonesocial reload` | Reload `storage.yml` and feature settings (reuses DB pool if unchanged) |
| `/flectonesocial status` | Live diagnostics: version, DB backend &amp; health, Proxy/Redis status, active parties &amp; channels |

---

## 🔑 Permissions &amp; Dynamic Limits

| Permission | Default | Description |
|---|:---:|---|
| `flectonesocial.friend` | `TRUE` | Access to `/friend` &amp; `friends` chat |
| `flectonesocial.party` | `TRUE` | Access to `/party` &amp; `party` chat |
| `flectonesocial.channel` | `TRUE` | Access to `/channel` &amp; `channel` chat |
| `flectonesocial.channel.create` | `TRUE` | Create custom channels |
| `flectonesocial.admin` | `OP` | `/flectonesocial reload\|status`, bypass channel privacy &amp; admin delete |

### Dynamic Group Limits (LuckPerms / Vault / PermissionChecker)
* `flectonesocial.friends.limit.<N>` or `flectonesocial.friends.limit.unlimited`
* `flectonesocial.party.size.<N>` or `flectonesocial.party.size.unlimited`
* `flectonesocial.channels.limit.<N>` or `flectonesocial.channels.limit.unlimited`

The highest granted numeric node wins over the default in `config.yml`.

---

## 🏷️ Tags, Relational Placeholders &amp; Developer API

### Built-in MiniMessage Tags (all platforms)
Usable anywhere in FlectonePulse (chat format, TAB, sidebar, bubbles, nameplates):
* Standard tags: `<party_name>` · `<party_size>` · `<channel_name>` · `<channel_tag>` · `<friends_online>` · `<voice_in>`
* Optional relational tags (configured in `message.yml → addons.flectonesocial.placeholders`, expanded before `<fcolor:N>`):
  * `<same_party>` — inserts configured `in_party` text/tag (e.g. `"<fcolor:2>"` or `"<fcolor:2>[Party] "`) when sender and viewer are in the same party
  * `<same_friend>` — inserts configured `is_friend` text/tag when sender and viewer are friends

```yaml
# FlectonePulse/message.yml → addons.flectonesocial.placeholders
placeholders:
  same_party:
    enable: true
    include_self: false
    in_party: "<fcolor:2>[Party] "
    not_in_party: ""
  same_friend:
    enable: true
    is_friend: "<fcolor:1>★ "
    not_friend: ""
```

### PlaceholderAPI (Bukkit build)
* Player placeholders:
  * `%flectonesocial_friends_count%` / `%flectonesocial_friends_online%`
  * `%flectonesocial_party_in%` / `%flectonesocial_party_name%` / `%flectonesocial_party_size%` / `%flectonesocial_party_leader%`
  * `%flectonesocial_channel%` / `%flectonesocial_channel_tag%` / `%flectonesocial_chat_mode%` / `%flectonesocial_voice_in%`
* Relational placeholders:
  * `%rel_flectonesocial_same_party%` / `%rel_flectonesocial_same_party_bool%`
  * `%rel_flectonesocial_same_friend%` / `%rel_flectonesocial_same_friend_bool%`

### Bukkit Public API &amp; Events (Bukkit build)
* Service registered in `Bukkit.getServicesManager()`: `org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI`
* Events: `FriendAddEvent`, `FriendRemoveEvent`, `PartyCreateEvent`, `PartyDisbandEvent`, `PartyMemberJoinEvent`, `PartyMemberLeaveEvent`, `ChannelCreateEvent`, `ChannelDeleteEvent`, `ChannelMessageEvent`

### Simple Voice Chat Integration (Bukkit build, optional `softdepend`)
When Simple Voice Chat (`voicechat`) is installed, members can connect to managed voice groups for their party (`/party voice`) or custom channel (`/channel voice <channel>`). Groups are membership-protected (`JoinGroupEvent`), show a live `♪` indicator in `/party list` and `/channel info`, expose `<voice_in>` / `%flectonesocial_voice_in%`, support per-player `/friend toggle voice`, automatically clean up on leave/disconnect/rename/kick/mute/disband/delete, and preserve active party or channel voice connections across proxy server switches (even when `auto_join_party: false`):

```yaml
# FlectonePulse/config.yml → addons.flectonesocial.voice
voice:
  enable: true
  auto_join_party: false
  group_type: OPEN      # OPEN | NORMAL | ISOLATED
  hidden_groups: true
```

---

## 🏗️ Project Architecture &amp; Building

```text
FlectoneSocial/
├── assets/            # Addon logo and visual assets (assets/logo.png)
├── core/              # Pure Java 21 domain, services, SQL storage (H2/MySQL/MariaDB), SyncMessageCodec, SocialCore DI
├── pulse-addon/       # Standalone FlectonePulse 1.16.0 addon (@Addon, AddonInitializer, PulseChatRegistrar, Cloud commands, VoiceBridge, listeners)
└── minecraft/bukkit/  # Bukkit/Paper/Folia wrapper (EarlyInitListener, LifecycleHook, PlaceholderAPI, SimpleVoiceChatHook, LuckPerms resolver, Bukkit API/Events)
```

Requires Java 21 (resolves `net.flectone.pulse:api:1.16.0` automatically from Maven Central):

```bash
./gradlew check assemble
```

Outputs:
* `pulse-addon/build/libs/FlectoneSocial-Addon-<version>.jar`
* `minecraft/bukkit/build/libs/FlectoneSocial-Bukkit-<version>.jar`

---

## 🙏 Acknowledgements

Built with clean architecture patterns inspired by **[FlectonePulse](https://github.com/Flectone/FlectonePulse)** and **[FlectoneGrowth](https://github.com/MISQZY/FlectoneGrowth)**, powered by **HikariCP**, **Libby**, **SnakeYAML**, **Cloud**, and **Adventure**.
