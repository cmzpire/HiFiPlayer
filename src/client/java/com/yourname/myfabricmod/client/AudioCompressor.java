package com.yourname.myfabricmod.client;

import java.nio.file.Files;
import java.nio.file.Path;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * <pre>
 *      │
 *      ▼  ffmpeg -c:a libvorbis -b:a 96k -ar 44100 -ac 2
 * </pre>
 * {@code <游戏目录>/myfabricmod/bin/ffmpeg.exe}，玩家无需安装任何东西。
 * 详见 {@link Ffmpeg}。
 */
public final class AudioCompressor {
	private AudioCompressor() {
	}

	public static final int OGG_BITRATE = 160;

	public static final int OGG_SAMPLE_RATE = 44100;

	public static final int OGG_CHANNELS = 2;

	// ================================================================================================

	/**
	 * @return 生成的 .ogg；失败返回 null
	 */
	public static Path toLocalAudio(Path src, Path outDir, String songId) {
		return encode(src, outDir, songId);
	}

	/**
	 * @return 生成的 .ogg；失败返回 null
	 */
	public static Path toUploadAudio(Path src, Path outDir, String songId) {
		return encode(src, outDir, songId);
	}

	public static String localExtension() {
		return ".ogg";
	}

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