package com.yourname.myfabricmod.client;

import java.nio.file.Files;
import java.nio.file.Path;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 刻录时的音频转码：把 HiFi List 里的 MP3 / FLAC 变成 OGG Vorbis。
 *
 * <pre>
 * 源文件 (.mp3 / .flac)
 *      │
 *      ▼  ffmpeg -c:a libvorbis -b:a 96k -ar 44100 -ac 2
 *  OGG Vorbis 96kbps（3 分钟约 2 MB）
 * </pre>
 *
 * <h2>为什么走 ffmpeg</h2>
 * Java 生态里只有 Vorbis <b>解码器</b>（JOrbis、stb_vorbis），没有可用的<b>编码器</b>。
 * 官方 libvorbis 是约 3 万行 C 代码，涉及 MDCT 变换、心理声学模型、码本训练、
 * 霍夫曼编码，移植到 Java 的工作量没有人做过。
 *
 * <h2>ffmpeg 从哪来</h2>
 * mod 的 jar 里自带一份（gzip 后约 30 MB），首次启动自动解压到
 * {@code <游戏目录>/myfabricmod/bin/ffmpeg.exe}，玩家无需安装任何东西。
 * 详见 {@link Ffmpeg}。
 *
 * <h2>只保留 OGG 一条路</h2>
 * 不提供 WAV 回退。ffmpeg 不可用时直接失败并明确报错，
 * 而不是悄悄生成大 7 倍的 WAV —— 避免"看起来成功但体积爆炸"的隐性降级。
 */
public final class AudioCompressor {
	private AudioCompressor() {
	}

	/**
	 * OGG 目标码率（kbps）。
	 *
	 * 参照：原版唱片约 54，常见 MP3 是 128/192/320。
	 * 160 在「接近 CD 听感」和「体积可接受」之间，3 分钟约 3.5 MB。
	 */
	public static final int OGG_BITRATE = 160;

	/** 目标采样率 */
	public static final int OGG_SAMPLE_RATE = 44100;

	/** 目标声道数 */
	public static final int OGG_CHANNELS = 2;

	// ================================================================================================
	//  对外入口
	// ================================================================================================

	/**
	 * 生成「本地播放副本」：刻录后自己听的那份。
	 *
	 * @return 生成的 .ogg；失败返回 null
	 */
	public static Path toLocalAudio(Path src, Path outDir, String songId) {
		return encode(src, outDir, songId);
	}

	/**
	 * 生成「上传副本」：发给服务端、供其他玩家下载的那份。
	 *
	 * @return 生成的 .ogg；失败返回 null
	 */
	public static Path toUploadAudio(Path src, Path outDir, String songId) {
		return encode(src, outDir, songId);
	}

	/** 本地副本的扩展名 */
	public static String localExtension() {
		return ".ogg";
	}

	// ================================================================================================
	//  实现
	// ================================================================================================

	private static Path encode(Path src, Path outDir, String songId) {
		if (!Ffmpeg.available()) {
			MyFabricMod.LOGGER.error("[{}] cannot encode {}: ffmpeg unavailable",
					MyFabricMod.MOD_ID, src.getFileName());
			return null;
		}
		try {
			Files.createDirectories(outDir);
		} catch (Exception e) {
			MyFabricMod.LOGGER.error("[{}] cannot create {}: {}",
					MyFabricMod.MOD_ID, outDir, e.toString());
			return null;
		}

		Path ogg = outDir.resolve(songId + localExtension());
		return Ffmpeg.toOgg(src, ogg, OGG_BITRATE);
	}
}
