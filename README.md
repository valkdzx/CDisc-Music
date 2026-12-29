<div align="center">

# CDisc Music

**Turn any track from the internet into a real music disc that everyone near the jukebox can hear.**

[![Minecraft](https://img.shields.io/badge/Minecraft-1.20+-62B47A?style=for-the-badge&logo=minecraft&logoColor=white)](https://github.com/valkdzx/CDisc-Music)
[![Server](https://img.shields.io/badge/Server-Spigot%20%7C%20Paper%20%7C%20Folia-DBD0B4?style=for-the-badge)](https://github.com/valkdzx/CDisc-Music)
[![Java](https://img.shields.io/badge/Java-17+-E76F00?style=for-the-badge&logo=openjdk&logoColor=white)](https://github.com/valkdzx/CDisc-Music)
[![License: MIT](https://img.shields.io/badge/License-MIT-3DA639?style=for-the-badge)](LICENSE)

[![Voice](https://img.shields.io/badge/Voice-Simple%20Voice%20Chat%20%7C%20Plasmo%20Voice-555?style=flat-square)](https://github.com/valkdzx/CDisc-Music)
[![Modrinth](https://img.shields.io/modrinth/dt/cdisc-music?style=flat-square&logo=modrinth&label=Modrinth)](https://modrinth.com/plugin/cdisc-music)
[![bStats](https://img.shields.io/bstats/servers/32754?style=flat-square&label=Servers)](https://bstats.org/plugin/bukkit/CDisc%20Music)
[![JitPack](https://img.shields.io/jitpack/version/com.github.valkdzx/CDisc-Music?style=flat-square&label=JitPack)](https://jitpack.io/#valkdzx/CDisc-Music)

[Features](#features) •
[Sources](#sources) •
[Installation](#installation) •
[Commands](#commands) •
[Configuration](#configuration) •
[Developer API](#developer-api) •
[How it works](#how-it-works) •
[License](#license)

</div>

---

CDisc is a server plugin for Spigot, Paper and Folia that writes real audio onto music discs. Hold a disc, give it a
YouTube link, a Spotify track, a search or a file from the server's own folder, and put it in a jukebox: the music plays
from the jukebox itself through Simple Voice Chat or Plasmo Voice, in sync for everyone in range and quieter the further
away you stand. **No API keys, no tokens, no accounts** — install it and it plays.

## Features

- **Real proximity audio**: the track comes out of the jukebox and fades with distance, through the voice-chat mod your players already have.
- **Any source**: YouTube, Spotify, SoundCloud, Yandex Music, VK, TikTok, Twitch, Discord attachments, direct links and your own music folder.
- **Player screen**: crouch and right-click a playing jukebox for play / pause, seek, previous / next, repeat and shuffle.
- **A 42-disc queue** per jukebox, with **crossfade** between tracks and a choice of what happens to a finished disc.
- **Nothing is lost**: queues survive restarts and crashes, and a broken jukebox drops as one that still holds every disc.
- **Timed lyrics** float above the jukebox, each player picks their own view and look, and admins can hand out presets.
- **Speaker groups**: link up to 8 jukeboxes into stereo, mono, left or right speakers playing the same track.
- **Beacon boost**: a beacon pyramid under a jukebox adds up to +64 blocks of range.
- **Carry a jukebox** without stopping the music, through portals too, with the lyrics in your sidebar.
- **Live streams** from Twitch and YouTube, with the stream's chat in place of the lyrics.
- **Broadcasts** *(experimental)*: a disc that goes live with up to six microphones instead of music.
- **Goat horns** record a short sound and play it through voice chat when blown.
- **A permission for every action**, WorldGuard regions, an in-game config editor and `/cdisc admin doctor` for diagnostics.
- **Localized** in English, Russian, Ukrainian, German, Spanish, Hebrew and Arabic.

<div align="center">

![Jukebox range growing with a beacon pyramid](https://cdn.modrinth.com/data/cached_images/9615566c277f8ac203e6e4416838e74b38a3415d.gif)

</div>

## Sources

| Source              | Prefix                 | Search | Playlists | Live | Needs |
| :------------------ | :--------------------- | :----: | :-------: | :--: | :---- |
| YouTube             | `yt:` or none          | ✅ | ✅ | ✅ | nothing |
| Spotify             | `sp:`                  | ✅ | ✅ | —  | nothing; keys make search use Spotify itself |
| SoundCloud          | `sc:`                  | ✅ | ✅ | —  | nothing |
| Yandex Music        | `ym:`                  | ✅ | ✅ | —  | nothing |
| VK Music            | `vk:`                  | ✅ | ✅ | —  | nothing |
| TikTok              | links, `tt:`           | —  | —  | —  | nothing |
| Twitch              | links                  | —  | —  | ✅ | nothing |
| Discord attachments | links                  | —  | —  | —  | nothing ⚠️ links expire after about a day |
| Your music folder   | `local:`               | ✅ Tab | —  | —  | nothing |
| Direct audio links  | links                  | —  | —  | —  | `http: true` in `sources.yml` |

Works on Spigot, Paper and Folia 1.20 and newer, with one jar for all three.

## Installation

**Modrinth:** [modrinth.com/plugin/cdisc-music](https://modrinth.com/plugin/cdisc-music).

**Manual:**

1. Install [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) or [Plasmo Voice](https://modrinth.com/plugin/plasmo-voice) on the server. With both installed, CDisc plays through both.
2. Drop the CDisc jar into `plugins/` and restart.
3. *(Optional)* Add [WorldGuard](https://modrinth.com/plugin/worldguard) for region protection and [PlaceholderAPI](https://modrinth.com/plugin/placeholderapi) for placeholders.

Hold any music disc and run `/cdisc create never gonna give you up`, pick a track, and put the disc in a jukebox.

> [!TIP]
> Players need the matching voice-chat **client mod** to hear the music. If a source doesn't play,
> `/cdisc admin doctor` lists every source and says which one is switched off or missing something.

## Commands

| Command | What it does |
| :-- | :-- |
| `/cdisc create <link or search>` | Write a track onto the disc or goat horn in your hand. |
| `/cdisc disc playlist <link>` | Write a playlist onto blank discs. |
| `/cdisc library` | Your liked tracks. |
| `/cdisc player <pause \| play \| next \| seek \| queue \| ...>` | Control the jukebox you're looking at or carrying. |
| `/cdisc lyrics <view>`, `/cdisc preset` | What you see over jukeboxes, and how it looks. |
| `/cdisc pair <create \| add \| channel \| volume \| ...>` | Speaker groups. |
| `/cdisc admin <reload \| doctor \| download \| logs \| config \| presets>` | Server tools, from the console too. |

## Configuration

Four files in `plugins/CDisc/`, re-read by `/cdisc admin reload`:

| File | What it holds |
| :-- | :-- |
| `config.yml` | How the plugin behaves: voice backend, jukeboxes, lyrics, language. |
| `sources.yml` | Which services it may play from, the backend, `local.download` limits. |
| `tokens.yml` | Optional API keys and tokens — **treat it as a password**. |
| `permissions.yml` | Who may do what, and the limits on players who aren't staff. |

An upgrade rebuilds each file from the new jar: new settings arrive with their defaults, your changes stay, and the
previous file is kept as `old/<name>.old`.

## Developer API

Other plugins drive CDisc through `dev.valkdz.cdisc.api`: jukeboxes, their queues, the screens, discs and player
settings. Everything else in the jar is internal and may change in any release.

CDisc is built by [JitPack](https://jitpack.io/#valkdzx/CDisc-Music) straight from this repository. Use a release tag,
or a commit hash for an unreleased build.

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependency>
    <groupId>com.github.valkdzx</groupId>
    <artifactId>CDisc-Music</artifactId>
    <version>2.2.8</version>
    <scope>provided</scope>
</dependency>
```

Gradle: `maven("https://jitpack.io")` and `compileOnly("com.github.valkdzx:CDisc-Music:2.2.8")`. In `plugin.yml`:
`depend: [CDisc]` or `softdepend: [CDisc]`.

```java
// Jukeboxes
JukeboxControl jukebox = CDiscApi.jukebox(block);
jukebox.play("yt:never gonna give you up");
jukebox.skip();
jukebox.repeat(JukeboxControl.Repeat.QUEUE);
jukebox.nowPlaying().ifPresent(np -> player.sendMessage(np.title()));

// The queue: 42 slots, numbered from 0
QueueControl queue = jukebox.queue();
queue.add("https://www.youtube.com/playlist?list=...")      // a playlist fills free slots
        .thenAccept(added -> getLogger().info(added.size() + " queued"));
queue.move(3, 0);
queue.remove(5);
queue.play(0);
queue.afterPlay(QueueControl.AfterPlay.MOVE_TO_END);

// Screens, opened with CDisc's own permission checks
CDiscApi.gui().open(player, GuiControl.Screen.QUEUE, block);
CDiscApi.gui().open(player, GuiControl.Screen.LYRICS_LOOK);

// Discs and player settings
CDiscApi.createDisc("local:intro.ogg").thenAccept(disc -> ...);
CDiscApi.readDisc(item).ifPresent(info -> ...);
CDiscApi.player(player).lyrics("track_lyrics");
```

- **Threads**: methods that change something can be called from any thread; CDisc moves the work to the jukebox's or
  the player's own thread, Folia included. `add`, `remove`, `move` and `clear` return a `CompletableFuture`, and `add`
  fails with a `QueueException` (`NO_MATCH`, `FULL`, ...) when nothing could be queued.
- **Locked discs**: a track a plugin queues plays like any disc but never exists as an item, so it can't be duped.
  `api.allow-discs-in-queue: true` in `config.yml` queues ordinary discs instead.
- **Events**: `TrackStartEvent`, `PlaybackStopEvent` and the cancellable `DiscCreateEvent`, in `dev.valkdz.cdisc.api.event`.

### Placeholders

With [PlaceholderAPI](https://modrinth.com/plugin/placeholderapi), these describe the nearest jukebox the player can
hear (paired speakers count):

| Placeholder | Gives |
| :-- | :-- |
| `%cdisc_title%`, `%cdisc_author%`, `%cdisc_track%` | The track, `%cdisc_track%` as `author - title`. |
| `%cdisc_position%`, `%cdisc_duration%`, `%cdisc_remaining%` | `mm:ss`; duration and remaining are empty for a live stream. |
| `%cdisc_progress%` | 0–100. |
| `%cdisc_listening%`, `%cdisc_playing%`, `%cdisc_paused%`, `%cdisc_live%` | PlaceholderAPI's yes / no. |
| `%cdisc_uri%` | The link the track came from. |
| `%cdisc_jukeboxes%` | How many jukeboxes are playing on the server. |

## Building

Requires JDK 21.

```bash
git clone https://github.com/valkdzx/CDisc-Music.git
cd CDisc-Music
mvn -DskipTests package
```

The jar lands in `target/`.

## How it works

- **Audio**: tracks are decoded on the server and streamed as positional sound at the jukebox through the Simple Voice Chat and Plasmo Voice APIs. CDisc has no sound of its own.
- **YouTube** is read directly first. When it refuses the server's address, CDisc asks its public **backend**, which fetches from its own address and mints its own proof-of-origin token.
- **Spotify** links are matched on their ISRC to the recording the label uploaded; **Yandex Music** and **VK** go through the same backend without tokens.
- **Backend nodes** are pinged at startup and on reload, and the fastest reachable one is used.
- **Lyrics** are timed lines from free lyrics databases, drawn as text displays over the jukebox.
- **Folia**: every change runs on the jukebox's or the player's own region thread.

## License

CDisc Music is released under the [MIT License](LICENSE).

<div align="center">

Made by [valkdz](https://github.com/valkdzx)

</div>
