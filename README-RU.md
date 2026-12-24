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

  <h1>FlectoneSocial – Друзья, пати и пользовательские каналы для FlectonePulse!</h1>

  <p>
    Нативный аддон для <strong>FlectonePulse 1.16.0+</strong>, добавляющий динамические социальные группы,
    интерактивные списки MiniMessage, динамические лимиты по правам и межсерверную синхронизацию через встроенную шину Proxy &amp; Redis.
  </p>
</div>

## Что такое FlectoneSocial?

**FlectoneSocial** дополняет [FlectonePulse](https://github.com/Flectone/FlectonePulse) социальным слоем, которого нет в ядре: **друзья**, **временные пати** и **создаваемые игроками чат-комнаты** — в единой асинхронной модульной архитектуре в стиле FlectonePulse и `FlectoneGrowth`.

Все сообщения проходят через родной `MessageDispatcher` и `MessagePipeline` FlectonePulse — поэтому цвета `<fcolor:N>`, MiniMessage, язык клиента каждого игрока (`by_player`), муты, игнор, ваниш и `/spy` работают из коробки.

### Почему FlectoneSocial?

| Возможность | FlectoneSocial | Отдельный социальный плагин |
|---|:---:|:---:|
| Нативный аддон FlectonePulse 1.16.0+ (`@Addon`, `AddonConfigRegistry`) | ✅ | ❌ |
| Полностью асинхронный SQL (H2, MySQL, MariaDB через HikariCP + Libby) | ✅ | ⚠️ |
| Межсерверная синхронизация через Proxy/Redis FlectonePulse (без доп. плагина на прокси!) | ✅ | ❌ |
| Работает на Paper, Spigot, Folia, Fabric, NeoForge, Sponge и Hytale | ✅ | ❌ |
| Из коробки уважает Mute, Ignore, Vanish и `/spy` из FlectonePulse | ✅ | ❌ |
| Локализация под язык игрока (`en_us` / `ru_ru` в `localizations/*.yml`) | ✅ | ❌ |
| Интерактивные списки MiniMessage (`<click>`, `<hover>`) и умный Tab-Complete | ✅ | ⚠️ |
| Динамические лимиты по правам (LuckPerms / Vault / PermissionChecker) | ✅ | ⚠️ |
| Атомарный hot-reload без утечки пулов соединений БД | ✅ | ❌ |

---

## 📦 Какую сборку выбрать? (`Addon` vs `Bukkit`)

> [!IMPORTANT]
> **Устанавливайте только ОДИН из двух JAR-файлов — нельзя ставить оба одновременно!** Обе сборки содержат одинаковое ядро и регистрируют аддон `flectonesocial` в FlectonePulse.

| Параметр | `FlectoneSocial-Addon-<ver>.jar` | `FlectoneSocial-Bukkit-<ver>.jar` |
|---|:---:|:---:|
| **Куда класть** | `FlectonePulse/addons/` | `plugins/` (как обычный плагин) |
| **Способ загрузки** | Загружается самим FlectonePulse через `flectonepulse.yml` (`AddonClassLoader`) | Загружается Bukkit через `plugin.yml`, подключается через `AddonRegistry.register()` |
| **Платформы** | **Все** платформы FlectonePulse: Paper, Spigot, Folia, **Fabric, NeoForge, Sponge, Hytale** | **Spigot, Paper, Purpur, Folia** |
| **Где лежат `storage.yml` и БД H2** | `FlectonePulse/addons/flectonesocial/` | `plugins/FlectoneSocial/` |
| **Друзья, пати, каналы, кросс-сервер, теги `<party_name>` и т.д.** | ✅ Полностью идентично | ✅ Полностью идентично |
| **`PlaceholderAPI` (`%flectonesocial_*%`)** | ❌ Нет (не зависит от Bukkit) | ✅ Есть |
| **Bukkit Public API (`ServicesManager`) и Bukkit-события** | ❌ Нет | ✅ Есть (для интеграции с другими плагинами) |
| **Динамические лимиты LuckPerms** | По заданным ступеням в `config.yml` + `.unlimited` | **Любое произвольное число** (`flectonesocial.friends.limit.137`) через `Player#getEffectivePermissions()` |
| **Ожидание позднего старта / перезапуска Pulse** | Управляется напрямую FlectonePulse | Надёжный `FlectonePulseLifecycleHook` (Folia-ready, переживает рестарты и релоады) |

**Коротко:**
* Сервер на **Paper / Purpur / Spigot / Folia**? → Ставьте **`FlectoneSocial-Bukkit`** (всё из standalone + PlaceholderAPI + Bukkit API/Events + любые числовые лимиты LuckPerms).
* Сервер на **Fabric / NeoForge / Sponge / Hytale** (или нужен чистый кроссплатформенный аддон в `addons/`)? → Ставьте **`FlectoneSocial-Addon`**.

---

## ⚙️ Требования

* **Java 21+**
* **FlectonePulse 1.16.0+** (с официальным Addon API)
* *(Опционально для Bukkit-сборки)* **PlaceholderAPI 2.12+** и **LuckPerms**

---

## 📁 Конфигурация и хранилище

FlectoneSocial использует **гибридную схему конфигов**:

| Файл | Управляется | Назначение |
|---|---|---|
| `FlectonePulse/config.yml` (`addons.flectonesocial`) | `AddonConfigRegistry` | Включение модулей, триггеры (`@f`, `@p`, `#`), хуки модерации (`respect_mutes`, `respect_ignores`, `respect_vanish`, `spy_social_chat`), ступени лимитов |
| `FlectonePulse/message.yml` (`addons.flectonesocial`) | `AddonConfigRegistry` | Назначение отправки сообщений и уведомлений (`CHAT`, `ACTION_BAR` и т.д.) |
| `FlectonePulse/command.yml` (`addons.flectonesocial`) | `AddonConfigRegistry` | Алиасы команд |
| `FlectonePulse/permission.yml` (`addons.flectonesocial`) | `AddonConfigRegistry` | Базовые права и их значения по умолчанию |
| `FlectonePulse/localizations/ru_ru.yml`, `en_us.yml` | `AddonConfigRegistry` | Полная кастомизация текстов, `<hover>` и кликабельных кнопок |
| `storage.yml` (в папке данных аддона/плагина) | FlectoneSocial | Тип БД (`H2`, `MYSQL`, `MARIADB`), префикс таблиц, настройки пула HikariCP |

> JDBC-драйверы (`H2`, `MySQL`, `MariaDB`) не зашиты в JAR — нужный драйвер скачивается лениво в `libs/` с проверкой SHA-256 в изолированный classloader (через Libby), поэтому вес JAR составляет ~870 КБ.

---

## 💬 Команды и возможности

Все команды зарегистрированы через Cloud `CommandRegistry` FlectonePulse с **контекстным автодополнением** (онлайн-игроки с учётом ваниша, входящие заявки, друзья, лидеры открытых пати, участники пати, доступные/свои/модерируемые каналы и их участники).

### 🤝 Друзья (`/friend`, `/friends`, `/f`)
| Команда / триггер | Описание |
|---|---|
| `/friend add <игрок>` | Отправить заявку в друзья (встречные заявки принимаются автоматически) |
| `/friend accept <игрок>` / `deny <игрок>` | Принять или отклонить входящую заявку |
| `/friend remove <игрок>` | Удалить игрока из друзей |
| `/friend list` | Интерактивный список со статусом, `<hover>` и кнопками `[✉]`, `[+Пати]`, `[✕]` |
| `/friend requests` | Список входящих (с кнопками `[Принять]` / `[Отклонить]`) и исходящих заявок |
| `/friend toggle <requests\|notify\|party>` | Переключить приём заявок, уведомления о входе/выходе или инвайты в пати |
| `/friend chat [текст]` / `/fc [текст]` / `@f <текст>` | Отправить сообщение друзьям или переключить режим чата друзей |

### 🎉 Пати (`/party`, `/p`)
| Команда / триггер | Описание |
|---|---|
| `/party create [название]` | Создать временную пати |
| `/party invite <игрок>` / `accept [игрок]` | Пригласить игрока или принять приглашение |
| `/party open` / `/party join <лидер>` | Открыть/закрыть свободный вход в пати без приглашения |
| `/party list` | Интерактивный состав (`size/max`) с кнопками управления для лидера (`[↑]`/`[↓]`, `[★]`, `[✕]`) |
| `/party promote <игрок>` / `demote <игрок>` | Назначить или снять модератора пати |
| `/party kick <игрок>` / `transfer <игрок>` | Исключить участника или передать лидерство |
| `/party leave` / `disband` | Покинуть пати (лидер передаётся автоматически) или распустить её |
| `/party chat [текст]` / `/pc [текст]` / `@p <текст>` | Написать в пати-чат или переключить режим пати-чата |

> Пустые оффлайн-пати автоматически распускаются спустя `parties.disband_empty_seconds` (проверка каждые 15 сек).

### 🏠 Пользовательские каналы (`/channel`, `/ch`, `/room`)
| Команда / триггер | Описание |
|---|---|
| `/channel create <имя> [тег] [пароль]` | Создать постоянную комнату в БД (опционально с паролем SHA-256 + соль) |
| `/channel join <имя> [пароль]` / `leave <имя>` | Войти или выйти из канала (инвайт позволяет войти в приватный/запароленный канал) |
| `/channel list` | Интерактивный список публичных каналов с `[Войти]` / `[Чат]` / `[Инфо]` |
| `/channel info <имя>` | Показать владельца, тег, приватность, пароль и список участников с ролями |
| `/channel invite <имя> <игрок>` | Пригласить игрока в приватный или запароленный канал |
| `/channel kick <имя> <игрок>` / `mute <имя> <игрок>` | Исключить или замутить/размутить участника внутри канала |
| `/channel promote` / `demote` / `transfer` | Управление модераторами и передача владения каналом |
| `/channel visibility <имя>` / `password <имя> [пароль]` | Переключить публичность или изменить/снять пароль |
| `/channel chat <имя> [текст]` / `/cc [текст]` / `#<имя> <текст>` | Написать в канал или переключить активный режим чата |

### 🛠️ Администрирование (`/flectonesocial`, `/fsocial`)
| Команда | Описание |
|---|---|
| `/flectonesocial reload` | Перезагрузить `storage.yml` и конфиг (пул БД не рвётся, если настройки не менялись) |
| `/flectonesocial status` | Диагностика: версия, тип и статус БД, состояние Proxy/Redis, число активных пати и каналов |

---

## 🔑 Права и динамические лимиты

| Право | По умолчанию | Описание |
|---|:---:|---|
| `flectonesocial.friend` | `TRUE` | Доступ к `/friend` и `/fc` |
| `flectonesocial.party` | `TRUE` | Доступ к `/party` и `/pc` |
| `flectonesocial.channel` | `TRUE` | Доступ к `/channel` и `/cc` |
| `flectonesocial.channel.create` | `TRUE` | Создание собственных каналов |
| `flectonesocial.admin` | `OP` | `/flectonesocial reload\|status`, обход приватности и удаление чужих каналов |

### Динамические лимиты для групп (LuckPerms / Vault / PermissionChecker)
* `flectonesocial.friends.limit.<N>` или `flectonesocial.friends.limit.unlimited`
* `flectonesocial.party.size.<N>` или `flectonesocial.party.size.unlimited`
* `flectonesocial.channels.limit.<N>` или `flectonesocial.channels.limit.unlimited`

Побеждает наибольшее выданное игроку числовое право (или безлимит при `.unlimited`).

---

## 🏷️ Теги, плейсхолдеры и Developer API

### Встроенные теги MiniMessage (на всех платформах)
Работают в любом модуле FlectonePulse (чат, TAB, sidebar, баблы, nameplates):
`<party_name>` · `<party_size>` · `<channel_name>` · `<channel_tag>` · `<friends_online>`

### PlaceholderAPI (Bukkit-сборка)
* `%flectonesocial_friends_count%` / `%flectonesocial_friends_online%`
* `%flectonesocial_party_in%` / `%flectonesocial_party_name%` / `%flectonesocial_party_size%` / `%flectonesocial_party_leader%`
* `%flectonesocial_channel%` / `%flectonesocial_channel_tag%` / `%flectonesocial_chat_mode%`

### Bukkit Public API и события (Bukkit-сборка)
* Сервис в `Bukkit.getServicesManager()`: `org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI`
* События: `FriendAddEvent`, `FriendRemoveEvent`, `PartyCreateEvent`, `PartyDisbandEvent`, `ChannelMessageEvent`

---

## 🏗️ Архитектура и сборка

```text
FlectoneSocial/
├── core/              # Чистая Java 21 библиотека: домены, сервисы, SQL (H2/MySQL/MariaDB), SyncMessageCodec, SocialCore DI
├── pulse-addon/       # Standalone-аддон FlectonePulse 1.16.0 (@Addon, AddonInitializer, Cloud-команды, слушатели)
└── minecraft/bukkit/  # Bukkit/Paper/Folia-обёртка (LifecycleHook, PlaceholderAPI, LuckPerms resolver, Bukkit API/Events)
```

Требуется Java 21 и `net.flectone.pulse:api:1.16.0` (из `mavenLocal()` до публикации 1.16.0 в Maven Central):

```bash
./gradlew check assemble
```

Итоговые артефакты:
* `pulse-addon/build/libs/FlectoneSocial-Addon-<version>.jar`
* `minecraft/bukkit/build/libs/FlectoneSocial-Bukkit-<version>.jar`

---

## 🙏 Благодарности

Построен на архитектурных принципах **[FlectonePulse](https://github.com/Flectone/FlectonePulse)** и **[FlectoneGrowth](https://github.com/MISQZY/FlectoneGrowth)** с использованием **HikariCP**, **Libby**, **SnakeYAML**, **Cloud** и **Adventure**.
