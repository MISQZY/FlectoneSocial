<div align="center">
  <h3>
    <a href="README.md">EN</a> |
    <a href="README-RU.md">RU</a>
  </h3>
</div>

<div align="center">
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

  <h1>FlectoneSocial – Friends, Parties & Custom Channels for FlectonePulse!</h1>

  <p>
    Official-style <strong>FlectonePulse 1.16.0+</strong> addon providing dynamic social groups,
    interactive MiniMessage lists, permission-based limits, and cross-server sync over FlectonePulse's native Proxy &amp; Redis bus.
  </p>
</div>

## What is FlectoneSocial?

**FlectoneSocial** extends [FlectonePulse](https://github.com/Flectone/FlectonePulse) with the social layer that core chat plugins leave out: **persistent friends**, **temporary parties**, and **player-created chat channels** — built on the same asynchronous, modular philosophy as FlectonePulse and `FlectoneGrowth`.

Every message flows through FlectonePulse's native `MessageDispatcher` and `MessagePipeline`, so `<fcolor:N>`, MiniMessage, per-player client localization (`by_player`), mutes, ignores, vanish, and `/spy` work out of the box.

### Why FlectoneSocial?

| Feature | FlectoneSocial | Standalone social plugin |
|---|:---:|:---:|
| Native FlectonePulse 1.16.0+ Addon (`@Addon`, `AddonConfigRegistry`) | ✅ | ❌ |
| Fully asynchronous SQL I/O (H2, MySQL, MariaDB via HikariCP + Libby) | ✅ | ⚠️ |
| Cross-server sync via FlectonePulse Proxy &amp; Redis (no extra proxy jar!) | ✅ | ❌ |
| Works on Paper, Spigot, Folia, Fabric, NeoForge, Sponge &amp; Hytale | ✅ | ❌ |
| Respects FlectonePulse Mute, Ignore, Vanish &amp; `/spy` natively | ✅ | ❌ |
| Per-player client language (`en_us` / `ru_ru` in `localizations/*.yml`) | ✅ | ❌ |
| Interactive MiniMessage lists (`<click>`, `<hover>`) &amp; Cloud tab-completion | ✅ | ⚠️ |
| Dynamic permission-based limits (LuckPerms / Vault / PermissionChecker) | ✅ | ⚠️ |
| Atomic hot-reload without leaking DB connection pools | ✅ | ❌ |

---

## 📦 Which build should I download? (`Addon` vs `Bukkit`)

> [!IMPORTANT]
> **Install only ONE of the two JARs — never both on the same server.** Both bundles contain the same core logic and register the `flectonesocial` addon into FlectonePulse.

| Comparison | `FlectoneSocial-Addon-<ver>.jar` | `FlectoneSocial-Bukkit-<ver>.jar` |
|---|:---:|:---:|
| **Install folder** | `FlectonePulse/addons/` | `plugins/` |
| **How it loads** | Discovered by FlectonePulse via `flectonepulse.yml` (`AddonClassLoader`) | Loaded as a Bukkit plugin via `plugin.yml`, hooks via `AddonRegistry.register()` |
| **Supported platforms** | **All** FlectonePulse platforms: Paper, Spigot, Folia, **Fabric, NeoForge, Sponge, Hytale** | **Spigot, Paper, Purpur, Folia** |
| **`storage.yml` &amp; H2 DB location** | `FlectonePulse/addons/flectonesocial/` | `plugins/FlectoneSocial/` |
| **Friends, Parties, Channels, Cross-Server Sync, `<party_name>` tags** | ✅ Identical | ✅ Identical |
| **`PlaceholderAPI` (`%flectonesocial_*%`)** | ❌ Not available | ✅ Built-in |
| **Bukkit Public API (`ServicesManager`) &amp; Bukkit Events** | ❌ Not available | ✅ Built-in |
| **Dynamic LuckPerms limits** | Configured tiers in `config.yml` + `.unlimited` | **Any arbitrary number** (`flectonesocial.friends.limit.137`) via `Player#getEffectivePermissions()` |
| **Delayed Pulse startup / runtime restart hook** | Managed directly by FlectonePulse | Safe `FlectonePulseLifecycleHook` (Folia-ready, survives restarts &amp; reloads) |

**Rule of thumb:**
* Running **Paper / Purpur / Spigot / Folia**? → Use **`FlectoneSocial-Bukkit`** (everything from standalone + PlaceholderAPI + Bukkit API/Events + arbitrary LuckPerms numeric limits).
* Running **Fabric / NeoForge / Sponge / Hytale** (or want a pure cross-platform jar in `addons/`)? → Use **`FlectoneSocial-Addon`**.

---

## ⚙️ Requirements

* **Java 21+**
* **FlectonePulse 1.16.0+** (with official Addon API)
* *(Optional, Bukkit build)* **PlaceholderAPI 2.12+** and **LuckPerms**

---

## 📁 Configuration &amp; Storage

FlectoneSocial uses a **hybrid configuration layout**:

| File | Managed by | Purpose |
|---|---|---|
| `FlectonePulse/config.yml` (`addons.flectonesocial`) | FlectonePulse `AddonConfigRegistry` | Feature toggles, triggers (`@f`, `@p`, `#`), moderation hooks (`respect_mutes`, `respect_ignores`, `respect_vanish`, `spy_social_chat`), limit tiers |
| `FlectonePulse/message.yml` (`addons.flectonesocial`) | FlectonePulse `AddonConfigRegistry` | Chat &amp; notification destinations (`CHAT`, `ACTION_BAR`, etc.) |
| `FlectonePulse/command.yml` (`addons.flectonesocial`) | FlectonePulse `AddonConfigRegistry` | Command aliases |
| `FlectonePulse/permission.yml` (`addons.flectonesocial`) | FlectonePulse `AddonConfigRegistry` | Base permission nodes &amp; defaults |
| `FlectonePulse/localizations/en_us.yml`, `ru_ru.yml` | FlectonePulse `AddonConfigRegistry` | Fully customizable MiniMessage templates &amp; interactive buttons |
| `storage.yml` (in addon/plugin data folder) | FlectoneSocial | SQL backend (`H2`, `MYSQL`, `MARIADB`), table prefix, HikariCP pool settings |

> SQL JDBC drivers (`H2`, `MySQL`, `MariaDB`) are downloaded lazily at runtime into `libs/` with pinned SHA-256 verification inside an isolated classloader (via Libby), keeping the JAR lean (~870 KB).

---

## 💬 Commands &amp; Features

All commands are registered via FlectonePulse's Cloud `CommandRegistry` with **context-aware tab-completion** (online vanish-aware players, incoming requests, friends, open party leaders, party members, joinable/joined/moderated channels, and channel members).

### 🤝 Friends (`/friend`, `/friends`, `/f`)
| Command / Trigger | Description |
|---|---|
| `/friend add <player>` | Send a friend request (mutual requests auto-accept) |
| `/friend accept <player>` / `deny <player>` | Accept or deny an incoming friend request |
| `/friend remove <player>` | Remove a friend |
| `/friend list` | Interactive list with online status, hover tooltips &amp; clickable `[✉]`, `[+Party]`, `[✕]` |
| `/friend requests` | View incoming (clickable `[Accept]` / `[Deny]`) and outgoing requests |
| `/friend toggle <requests\|notify\|party>` | Toggle incoming friend requests, join/quit notifications, or party invites |
| `/friend chat [message]` / `/fc [message]` / `@f <msg>` | Send a message to online friends or toggle persistent Friends chat mode |

### 🎉 Parties (`/party`, `/p`)
| Command / Trigger | Description |
|---|---|
| `/party create [name]` | Create a new temporary party |
| `/party invite <player>` / `accept [sender]` | Invite a player or accept a pending party invite |
| `/party open` / `/party join <leader>` | Toggle open party mode and let players join directly without an invite |
| `/party list` | Interactive roster (`size/max`) with leader controls (`[↑]`/`[↓]`, `[★]`, `[✕]`) |
| `/party promote <player>` / `demote <player>` | Promote/demote party moderators |
| `/party kick <player>` / `transfer <player>` | Kick a member or transfer leadership |
| `/party leave` / `disband` | Leave (auto-promotes next leader) or disband the party |
| `/party chat [message]` / `/pc [message]` / `@p <msg>` | Send party chat or toggle persistent Party chat mode |

> Offline parties are automatically disbanded after `parties.disband_empty_seconds` (checked every 15s).

### 🏠 Custom Channels (`/channel`, `/ch`, `/room`)
| Command / Trigger | Description |
|---|---|
| `/channel create <name> [tag] [password]` | Create a persistent SQL-backed room with optional salted SHA-256 password |
| `/channel join <name> [password]` / `leave <name>` | Join or leave a channel (valid invite bypasses private/password restrictions) |
| `/channel list` | Interactive list with hover info and clickable `[Join]` / `[Chat]` / `[Info]` |
| `/channel info <name>` | View channel owner, tag, visibility, lock status, and members with roles |
| `/channel invite <name> <player>` | Invite a player to a private or locked channel |
| `/channel kick <name> <player>` / `mute <name> <player>` | Kick or toggle mute for a member |
| `/channel promote` / `demote` / `transfer` | Manage channel moderators and ownership |
| `/channel visibility <name>` / `password <name> [pass]` | Toggle public/private visibility or update/remove password |
| `/channel chat <name> [msg]` / `/cc [msg]` / `#<name> <msg>` | Send a channel message or toggle persistent Channel chat mode |

### 🛠️ Admin (`/flectonesocial`, `/fsocial`)
| Command | Description |
|---|---|
| `/flectonesocial reload` | Reload `storage.yml` and feature settings (reuses DB pool if unchanged) |
| `/flectonesocial status` | Live diagnostics: version, DB backend &amp; health, Proxy/Redis status, active parties &amp; channels |

---

## 🔑 Permissions &amp; Dynamic Limits

| Permission | Default | Description |
|---|:---:|---|
| `flectonesocial.friend` | `TRUE` | Access to `/friend` &amp; `/fc` |
| `flectonesocial.party` | `TRUE` | Access to `/party` &amp; `/pc` |
| `flectonesocial.channel` | `TRUE` | Access to `/channel` &amp; `/cc` |
| `flectonesocial.channel.create` | `TRUE` | Create custom channels |
| `flectonesocial.admin` | `OP` | `/flectonesocial reload\|status`, bypass channel privacy &amp; admin delete |

### Dynamic Group Limits (LuckPerms / Vault / PermissionChecker)
* `flectonesocial.friends.limit.<N>` or `flectonesocial.friends.limit.unlimited`
* `flectonesocial.party.size.<N>` or `flectonesocial.party.size.unlimited`
* `flectonesocial.channels.limit.<N>` or `flectonesocial.channels.limit.unlimited`

The highest granted numeric node wins over the default in `config.yml`.

---

## 🏷️ Tags, Placeholders &amp; Developer API

### Built-in MiniMessage Tags (all platforms)
Usable anywhere in FlectonePulse (chat format, TAB, sidebar, bubbles, nameplates):
`<party_name>` · `<party_size>` · `<channel_name>` · `<channel_tag>` · `<friends_online>`

### PlaceholderAPI (Bukkit build)
* `%flectonesocial_friends_count%` / `%flectonesocial_friends_online%`
* `%flectonesocial_party_in%` / `%flectonesocial_party_name%` / `%flectonesocial_party_size%` / `%flectonesocial_party_leader%`
* `%flectonesocial_channel%` / `%flectonesocial_channel_tag%` / `%flectonesocial_chat_mode%`

### Bukkit Public API &amp; Events (Bukkit build)
* Service registered in `Bukkit.getServicesManager()`: `org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI`
* Events: `FriendAddEvent`, `FriendRemoveEvent`, `PartyCreateEvent`, `PartyDisbandEvent`, `ChannelMessageEvent`

---

## 🏗️ Project Architecture &amp; Building

```text
FlectoneSocial/
├── core/              # Pure Java 21 domain, services, SQL storage (H2/MySQL/MariaDB), SyncMessageCodec, SocialCore DI
├── pulse-addon/       # Standalone FlectonePulse 1.16.0 addon (@Addon, AddonInitializer, Cloud commands, listeners)
└── minecraft/bukkit/  # Bukkit/Paper/Folia wrapper (LifecycleHook, PlaceholderAPI, LuckPerms resolver, Bukkit API/Events)
```

Requires Java 21 and `net.flectone.pulse:api:1.16.0` (published in `mavenLocal()` until 1.16.0 lands on Maven Central):

```bash
./gradlew check assemble
```

Outputs:
* `pulse-addon/build/libs/FlectoneSocial-Addon-<version>.jar`
* `minecraft/bukkit/build/libs/FlectoneSocial-Bukkit-<version>.jar`

---

## 🙏 Acknowledgements

Built with clean architecture patterns inspired by **[FlectonePulse](https://github.com/Flectone/FlectonePulse)** and **[FlectoneGrowth](https://github.com/MISQZY/FlectoneGrowth)**, powered by **HikariCP**, **Libby**, **SnakeYAML**, **Cloud**, and **Adventure**.
