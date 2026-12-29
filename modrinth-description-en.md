<div align="center">

# CDisc Music

**Turn any track from the internet into a real music disc that everyone near the jukebox can hear.**

[![Minecraft](https://img.shields.io/badge/Minecraft-1.20+-62B47A?style=for-the-badge&logo=minecraft&logoColor=white)](https://modrinth.com/plugin/cdisc-music/versions)
[![Server](https://img.shields.io/badge/Server-Spigot%20%7C%20Paper%20%7C%20Folia-DBD0B4?style=for-the-badge)](https://papermc.io/software/paper)
[![Java](https://img.shields.io/badge/Java-17+-E76F00?style=for-the-badge&logo=openjdk&logoColor=white)](https://adoptium.net)
[![License: MIT](https://img.shields.io/badge/License-MIT-3DA639?style=for-the-badge)](https://github.com/valkdzx/CDisc-Music/blob/main/LICENSE)

[![Voice](https://img.shields.io/badge/Voice-Simple%20Voice%20Chat%20%7C%20Plasmo%20Voice-555?style=flat-square)](https://modrinth.com/plugin/simple-voice-chat)
[![bStats](https://img.shields.io/bstats/servers/32754?style=flat-square&label=Servers)](https://bstats.org/plugin/bukkit/CDisc%20Music)
[![GitHub](https://img.shields.io/badge/Source-GitHub-555?style=flat-square&logo=github)](https://github.com/valkdzx/CDisc-Music)

[Features](#features) •
[Sources](#sources) •
[Installation](#installation) •
[Commands](#commands) •
[Privacy](#privacy) •
[Configuration](#configuration) •
[How it works](#how-it-works) •
[License](#license)

</div>

---

CDisc is a server plugin for Spigot, Paper and Folia that writes real audio onto music discs. Hold a disc, give it a
YouTube link, a Spotify track, a search or a file from the server's own folder, and put it in a jukebox: the music plays
from the jukebox itself through Simple Voice Chat or Plasmo Voice, in sync for everyone in range and quieter the further
away you stand. **No API keys, no tokens, no accounts**: install it and it plays.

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

1. Install [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) or [Plasmo Voice](https://modrinth.com/plugin/plasmo-voice) on the server. With both installed, CDisc plays through both.
2. Drop the CDisc jar into `plugins/` and restart.
3. *(Optional)* Add [WorldGuard](https://modrinth.com/plugin/worldguard) for region protection and [PlaceholderAPI](https://modrinth.com/plugin/placeholderapi) for placeholders.

Hold any music disc and run `/cdisc create never gonna give you up`, pick a track, and put the disc in a jukebox.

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

## Privacy

CDisc never sends player names, UUIDs or IP addresses anywhere. The server goes online only for:

- **Tracks**: the link or search is sent to the service it belongs to (YouTube, SoundCloud, Spotify and so on).
- **The backend**: when YouTube refuses the server, and for Spotify, Yandex Music and VK links, the link or search goes
  to CDisc's public backend instead. `youtube.fallback-api` in `sources.yml` turns it off for YouTube.
- **YouTube signatures**: when CDisc can't solve one itself, it asks a remote cipher server. Blank
  `youtube.remote-cipher.url` to never ask it.
- **Lyrics**: the track's title and artist are looked up on [LRCLIB](https://lrclib.net) and NetEase Cloud Music.
- **Updates**: Modrinth and GitHub Releases are asked for the newest version. `update-checker.enabled` turns it off.
- **Statistics**: anonymous server-level [bStats](https://bstats.org/plugin/bukkit/CDisc%20Music) counters, never track
  titles or searches. `metrics: false` turns them off.
- **Log upload**: only when an admin runs `/cdisc admin logs`, CDisc's own warnings go to [mclo.gs](https://mclo.gs)
  with keys and tokens hidden. `log-upload: false` turns the command off.

Keys and tokens, if you add any, stay in `tokens.yml` on your server.

## Configuration

Four files in `plugins/CDisc/`, re-read by `/cdisc admin reload`:

| File | What it holds |
| :-- | :-- |
| `config.yml` | How the plugin behaves: voice backend, jukeboxes, lyrics, language. |
| `sources.yml` | Which services it may play from, the backend, `local.download` limits. |
| `tokens.yml` | Optional API keys and tokens. **Treat it as a password.** |
| `permissions.yml` | Who may do what, and the limits on players who aren't staff. |

An upgrade rebuilds each file from the new jar: new settings arrive with their defaults, your changes stay, and the
previous file is kept as `old/<name>.old`.

## How it works

- **Audio**: tracks are decoded on the server and streamed as positional sound at the jukebox through the Simple Voice Chat and Plasmo Voice APIs. CDisc has no sound of its own.
- **YouTube** is read directly first. When it refuses the server's address, CDisc asks its public **backend**, which fetches from its own address and mints its own proof-of-origin token.
- **Spotify** links are matched on their ISRC to the recording the label uploaded; **Yandex Music** and **VK** go through the same backend without tokens.
- **Backend nodes** are pinged at startup and on reload, and the fastest reachable one is used.
- **Lyrics** are timed lines from free lyrics databases, drawn as text displays over the jukebox.
- **Folia**: every change runs on the jukebox's or the player's own region thread.

## License

CDisc Music is released under the [MIT License](https://github.com/valkdzx/CDisc-Music/blob/main/LICENSE).
