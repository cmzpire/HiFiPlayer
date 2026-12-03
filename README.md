# HiFi Player

**English** · [简体中文](#简体中文)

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

**Download**: [Latest release](https://github.com/cmzpire/HiFiPlayer/releases/latest)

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

<p align="center">
  <img src="docs/crafting.png" alt="8 iron nuggets + 1 paper -> 4 blank discs" width="460">
</p>

8 iron nuggets around 1 paper in the center → 4 blank discs.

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
git clone https://github.com/cmzpire/HiFiPlayer.git
cd HiFiPlayer
./gradlew build --no-configuration-cache
```

Output: `build/libs/hifiplayer-1.0.0.jar`

**Note**: `src/client/resources/ffmpeg/ffmpeg.exe.gz` (~30 MB) is the bundled encoder.
It is committed to the repo so a fresh clone builds without extra steps.

**Requires JDK 25** on the Gradle runtime (fabric-loom requires it). Set `JAVA_HOME` accordingly —
`gradle.properties` no longer pins a hardcoded path.

---

## License

MIT — see [LICENSE](LICENSE).

Bundled ffmpeg is distributed under the LGPL v2.1; see the ffmpeg project for details.

---
---

# 简体中文

[English](#hifi-player) · **简体中文**

把本地音乐刻录成唱片，放进唱片机播放，带真正的 3D 空间音频。

适用于 **Minecraft 1.21** + **Fabric Loader 0.15.11+**。

---

## 功能

| | |
|---|---|
| **自定义唱片** | 用 8 铁粒 + 1 纸合成 4 张空白唱片，右键唱片机打开选歌界面，从自己的曲库挑歌 |
| **格式支持** | 输入 MP3 / FLAC，自动转码成 **OGG Vorbis 160 kbps** |
| **内置 ffmpeg** | ffmpeg 直接打包在 jar 里，不需要装任何外部程序 |
| **真正的 3D 音频** | 距离衰减（8 格满音量 → 38.4 格外静音），跟随游戏自带的音量设置 |
| **多台唱片机** | 每台唱片机独立音源，可以同时播放不同的歌 |
| **多人同步** | 范围内所有人先下完，再统一时刻一起开始；中途进入的会追到当前进度 |
| **带宽友好** | ping 上升或玩家移动时服务端自动降速，绝不抢占游戏本身的网络 |

---

## 需求

- Minecraft **1.21**（1.21.1 未测试）
- Fabric Loader **0.15.11** 或更新
- Fabric API **0.102.0+1.21** 或更新
- Java **21** 或更新

---

## 安装

**下载**：[最新版本](https://github.com/cmzpire/HiFiPlayer/releases/latest)

1. 给 Minecraft 1.21 装好 Fabric Loader
2. 把 [Fabric API](https://modrinth.com/mod/fabric-api) 放进 `.minecraft/mods/`
3. 把 `hifiplayer-<版本>.jar` 放进 `.minecraft/mods/`
4. **多人游戏**：客户端和服务端都要装

---

## 使用

### 1. 准备音乐

把 MP3 或 FLAC 文件放进：

```
.minecraft/HiFi List/
```

### 2. 合成空白唱片

<p align="center">
  <img src="docs/crafting.png" alt="8 铁粒 + 1 纸 → 4 张空白唱片" width="460">
</p>

8 个铁粒围住 1 张纸 → 4 张空白唱片。

### 3. 刻录

手持空白唱片右键唱片机，最多选 20 首，点「刻录」。

歌曲会逐首转码。在服务器上还会同时上传，这样别的玩家也能听。

### 4. 播放

把刻好的唱片放进唱片机。走动时音量会随距离变化，
左右移动时声像也会跟着偏——就像现实里的音箱。

### 命令

| 命令 | 说明 |
|---|---|
| `/hifiplayer songs` | 列出 `HiFi List` 里的文件 |
| `/hifiplayer burn <n>` | 直接刻第 n 首 |
| `/hifiplayer cancel` | 取消所有进行中的下载 |
| `/hifiplayer ping` | 显示延迟和当前传输速率 |
| `/hifiplayer stopaudio` | 停止所有音频播放 |

---

## 工作原理

```
刻录                          播放
────                          ────
HiFi List/*.flac              <id>.ogg
      │                             │
      ▼ ffmpeg -c:a libvorbis       ▼ ffmpeg → 裸 PCM（内存中）
  <id>.ogg  160 kbps                    │
      │                                 ▼ 下混为单声道
      ├─ songs/<id>.ogg（本地）     OpenAL 音源 @ 唱片机坐标
      │                                 │
      └─ 上传 → 服务端                  ▼ 按距离算增益
          audio/<id>.ogg           你的耳朵
          （其他玩家下载这个）
```

**音频管线上的三个坑**

- OpenAL 只对**单声道** buffer 做空间化，所以播放前必须下混。
- Minecraft 用 `AL_INVERSE_DISTANCE` 模型，该模型下 `AL_MAX_DISTANCE` 无效，距离增益得自己算。
- 每台唱片机必须有独立的 OpenAL 音源和独立线程，不能共用单例。

---

## 从源码构建

```bash
git clone https://github.com/cmzpire/HiFiPlayer.git
cd HiFiPlayer
./gradlew build --no-configuration-cache
```

产物：`build/libs/hifiplayer-1.0.0.jar`

**说明**：`src/client/resources/ffmpeg/ffmpeg.exe.gz`（约 30 MB）是内置的编码器。
它被提交进了仓库，所以克隆下来直接就能构建，不需要额外步骤。

**Gradle 需要 JDK 25**（fabric-loom 的要求）。请通过 `JAVA_HOME` 指定——
`gradle.properties` 里已经不写死路径了，这样 Linux CI 也能构建。

---

## 许可

MIT —— 见 [LICENSE](LICENSE)。

内置的 ffmpeg 按 LGPL v2.1 分发，详见 ffmpeg 项目主页。