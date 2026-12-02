# HiFi Player

Burn your own music onto Minecraft discs and play them on jukeboxes with real 3D spatial audio.

Built for **Minecraft 1.21** + **Fabric Loader 0.15.11+**.

---

## Features

| | |
|---|---|
| **Custom discs** | Craft a blank disc (8 iron nuggets + 1 paper → 4 discs), right-click a jukebox, pick songs from your own library |
| **Format support** | MP3 and FLAC input, auto-transcoded to **OGG Vorbis 160 kbps** |
| **Bundled ffmpeg** | ffmpeg ships inside the jar — no external tools, no manual setup |
| **Real 3D audio** | True spatial attenuation (8 blocks full volume → 38.4 blocks silent), follows the game's own volume sliders |
| **Multiple jukeboxes** | Each jukebox has its own OpenAL source; several can play different songs at once |
| **Multiplayer sync** | Everyone in range downloads first, then all start together at the same position; late joiners catch up |
| **Bandwidth aware** | Server throttles automatically when ping rises or the player moves, so audio never starves the game |

---

## Requirements

- Minecraft **1.21** (1.21.1 untested)
- Fabric Loader **0.15.11** or newer
- Fabric API **0.102.0+1.21** or newer
- Java **21** or newer

---

## Installation

1. Install Fabric Loader for Minecraft 1.21
2. Drop [Fabric API](https://modrinth.com/mod/fabric-api) into `.minecraft/mods/`
3. Drop `hifiplayer-<version>.jar` into `.minecraft/mods/`
4. **Multiplayer**: install on both client and server

---

## Usage

### 1. Prepare your music

Put MP3 or FLAC files into:

```
.minecraft/HiFi List/
```

### 2. Craft a blank disc

```
I I I
I P I      I = iron nugget
I I I      P = paper
             → 4 blank discs
```

### 3. Burn

Hold a blank disc, right-click a jukebox, pick up to 20 songs, click **Burn**.

Songs are transcoded one by one. On a server they are also uploaded so other players can hear them.

### 4. Play

Put the burned disc into a jukebox. Walk around — the volume follows your distance,
and the sound pans left/right as you move.

### Commands

| Command | Description |
|---|---|
| `/hifiplayer songs` | List files in `HiFi List` |
| `/hifiplayer burn <n>` | Burn the n-th song directly |
| `/hifiplayer cancel` | Cancel all in-progress downloads |
| `/hifiplayer ping` | Show latency and current transfer rate |
| `/hifiplayer stopaudio` | Stop all audio playback |

---

## How it works

```
Burn                          Play
────                          ────
HiFi List/*.flac              <id>.ogg
      │                             │
      ▼ ffmpeg -c:a libvorbis       ▼ ffmpeg → raw PCM (in memory)
  <id>.ogg  160 kbps                    │
      │                                 ▼ downmix to mono
      ├─ songs/<id>.ogg  (local)    OpenAL source @ jukebox position
      │                                 │
      └─ upload → server                ▼ distance-based gain
          audio/<id>.ogg           your ears
          (other players download this)
```

**Notes on the audio pipeline**

- OpenAL only spatializes **mono** buffers, so everything is downmixed before playback.
- `AL_MAX_DISTANCE` has no effect under Minecraft's `AL_INVERSE_DISTANCE` model, so distance gain is computed manually.
- Every jukebox gets its own OpenAL source and its own worker thread.

---

## Building from source

```bash
git clone <this-repo>
cd HiFiPlayer-1.21
./gradlew build
```

Output: `build/libs/hifiplayer-1.0.0.jar`

**Note**: `src/client/resources/ffmpeg/ffmpeg.exe.gz` (~30 MB) is the bundled encoder.
It is committed to the repo so a fresh clone builds without extra steps.

---

## License

MIT — see [LICENSE](LICENSE).

Bundled ffmpeg is distributed under the LGPL v2.1; see the ffmpeg project for details.
