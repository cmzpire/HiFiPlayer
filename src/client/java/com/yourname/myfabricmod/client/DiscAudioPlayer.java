package com.yourname.myfabricmod.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryUtil;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 音频门面：优先 OpenAL（与原版唱片同一引擎，3D 定位最准），
 * 拿不到 OpenAL 上下文时回退 Java Sound。
 *
 * 支持多个唱片机同时播放：每个位置独立管理。
 * 一张唱片内的多首曲目串行播放。
 */
public final class DiscAudioPlayer {
	private DiscAudioPlayer() {
	}

	/** 后端开关：true = OpenAL（默认），false = Java Sound 回退 */
	public static volatile boolean preferOpenAl = true;

	/** 位置 -> 正在播放的唱片名 */
	private static final Map<BlockPos, String> ACTIVE = new ConcurrentHashMap<>();

	// ---- Java Sound 回退（单实例，多曲串行）----
	private static final double FULL_VOLUME_RANGE = 8.0;
	private static final double MAX_RANGE = 64.0;
	private static SourceDataLine line;
	private static Thread worker;
	private static volatile long playToken;
	private static volatile Vec3 jsSourcePos = null;
	private static volatile float gainLeft = 1f;
	private static volatile float gainRight = 1f;

	public static void play(BlockPos pos, DiscData data, int elapsedMs) {
		if (data == null || data.isEmpty()) {
			stop(pos);
			return;
		}
		// 已在播同一张唱片：不重启，保持当前位置（避免服务端重复发令导致跳回起点）
		DiscData current = currentData(pos);
		if (current != null && current.equals(data)) {
			return;
		}

		prefetchAll(data);
		BlockPos key = pos.immutable();
		stop(key);

		if (preferOpenAl && OpenAlDiscPlayer.play(key, data, elapsedMs)) {
			ACTIVE.put(key, data.displayName());
			MyFabricMod.LOGGER.info("[{}] playing via OpenAL: '{}' from +{}ms at {}",
					MyFabricMod.MOD_ID, data.displayName(), elapsedMs, key);
			return;
		}

		// Java Sound 回退不支持定位，只能从头播
		play(key, data);
	}

	public static void play(BlockPos pos, DiscData data) {
		prefetchAll(data);
		if (data == null || data.isEmpty()) {
			return;
		}
		BlockPos key = pos.immutable();
		stop(key);

		if (preferOpenAl && OpenAlDiscPlayer.play(key, data)) {
			ACTIVE.put(key, data.displayName());
			MyFabricMod.LOGGER.info("[{}] playing via OpenAL: '{}' ({} tracks) at {}",
					MyFabricMod.MOD_ID, data.displayName(), data.size(), key);
			return;
		}

		// Java Sound 回退：只支持一路输出
		if (!ACTIVE.isEmpty()) {
			MyFabricMod.LOGGER.warn("[{}] JavaSound fallback supports one source, stopping previous",
					MyFabricMod.MOD_ID);
			stopAllJavaSound();
			ACTIVE.clear();
		}
		ACTIVE.put(key, data.displayName());
		jsSourcePos = Vec3.atCenterOf(key);
		gainLeft = 1f;
		gainRight = 1f;
		final long token = playToken;
		final List<DiscData.Track> tracks = data.tracks();
		worker = new Thread(() -> runJavaSound(tracks, token), "hifiplayer-js-" + key.toShortString());
		worker.setDaemon(true);
		worker.start();
	}

	/**
	 * 预下载整张唱片里本地缺失的曲目。
	 *
	 * 没有这一步时：播完第一首才去要第二首，玩家会经历「突然安静几十秒」。
	 * 有了它，第一首播放期间后续曲目就在后台下好了。
	 */
	/** 对外暴露的预下载入口 */
	public static void prefetch(DiscData data) {
		prefetchAll(data);
	}

	private static void prefetchAll(DiscData data) {
		if (data == null || data.isEmpty()) {
			return;
		}
		for (DiscData.Track t : data.tracks()) {
			Path local = MusicLibrary.findById(t.id());
			if (local == null || !java.nio.file.Files.isRegularFile(local)) {
				AudioTransfer.rememberTitle(t.id(), t.title());
				AudioTransfer.requestDownload(t.id());
			}
		}
	}

	/** 该位置当前在播的唱片；没在播返回 null */
	public static DiscData currentData(BlockPos pos) {
		return preferOpenAl ? OpenAlDiscPlayer.currentData(pos) : null;
	}

	public static void stop(BlockPos pos) {
		if (pos == null) {
			return;
		}
		BlockPos key = pos.immutable();
		boolean had = ACTIVE.remove(key) != null;
		OpenAlDiscPlayer.stop(key);
		if (had && ACTIVE.isEmpty()) {
			stopAllJavaSound();
		}
	}

	public static void stopAll() {
		OpenAlDiscPlayer.stopAll();
		ACTIVE.clear();
		stopAllJavaSound();
	}

	public static boolean isPlaying(BlockPos pos) {
		if (pos == null) {
			return false;
		}
		return ACTIVE.containsKey(pos.immutable()) || OpenAlDiscPlayer.isPlaying(pos);
	}

	/** 主线程每 tick 调用 */
	public static void updateListener(Vec3 eye, Vec3 lookDir) {
		if (preferOpenAl) {
			OpenAlDiscPlayer.updateListener(eye);
			return;
		}

		Vec3 src = jsSourcePos;
		if (src == null) {
			return;
		}
		Vec3 delta = src.subtract(eye);
		double dist = delta.length();

		double g;
		if (dist <= FULL_VOLUME_RANGE) {
			g = 1.0;
		} else if (dist >= MAX_RANGE) {
			g = 0.0;
		} else {
			double t = 1.0 - (dist - FULL_VOLUME_RANGE) / (MAX_RANGE - FULL_VOLUME_RANGE);
			g = t * t;
		}

		double pan = 0.0;
		if (delta.lengthSqr() > 1.0e-6) {
			Vec3 right = lookDir.cross(new Vec3(0, 1, 0));
			if (right.lengthSqr() < 1.0e-6) {
				right = new Vec3(1, 0, 0);
			}
			right = right.normalize();
			pan = Math.max(-1.0, Math.min(1.0, delta.normalize().dot(right)));
		}

		double angle = (pan + 1.0) * Math.PI / 4.0;
		gainLeft = (float) (g * Math.cos(angle));
		gainRight = (float) (g * Math.sin(angle));
	}

	private static synchronized void stopAllJavaSound() {
		playToken++;
		jsSourcePos = null;
		if (line != null) {
			try {
				line.stop();
				line.flush();
				line.close();
			} catch (Exception ignored) {
			}
			line = null;
		}
		if (worker != null) {
			worker.interrupt();
			worker = null;
		}
	}

	// ================= Java Sound 回退实现（多曲串行）=================
	private static void runJavaSound(List<DiscData.Track> tracks, long token) {
		for (int i = 0; i < tracks.size(); i++) {
			if (Thread.currentThread().isInterrupted() || token != playToken) {
				return;
			}
			DiscData.Track t = tracks.get(i);
			MyFabricMod.LOGGER.info("[{}] JavaSound track {}/{}: {}", MyFabricMod.MOD_ID,
					i + 1, tracks.size(), t.title());
			playOneJavaSound(t, token);
		}
	}

	private static void playOneJavaSound(DiscData.Track track, long token) {
		Path ogg = MusicLibrary.songsDir().resolve(track.id() + ".ogg");
		if (!Files.isRegularFile(ogg)) {
			MyFabricMod.LOGGER.warn("[{}] missing audio: {}", MyFabricMod.MOD_ID, ogg);
			return;
		}

		ByteBuffer oggBytes = null;
		ShortBuffer pcm = null;
		SourceDataLine local = null;
		long decoder = MemoryUtil.NULL;

		try {
			byte[] raw = Files.readAllBytes(ogg);
			oggBytes = MemoryUtil.memAlloc(raw.length);
			oggBytes.put(raw).flip();

			IntBuffer error = MemoryUtil.memAllocInt(1);
			try {
				decoder = STBVorbis.stb_vorbis_open_memory(oggBytes, error, null);
				if (decoder == MemoryUtil.NULL) {
					MyFabricMod.LOGGER.warn("[{}] decode failed err={} ({})",
							MyFabricMod.MOD_ID, error.get(0), ogg.getFileName());
					return;
				}
			} finally {
				MemoryUtil.memFree(error);
			}

			int channels;
			int sampleRate;
			STBVorbisInfo info = STBVorbisInfo.malloc();
			try {
				STBVorbis.stb_vorbis_get_info(decoder, info);
				channels = info.channels();
				sampleRate = info.sample_rate();
			} finally {
				info.free();
			}

			AudioFormat format = new AudioFormat(sampleRate, 16, channels, true, false);
			local = (SourceDataLine) AudioSystem.getLine(new DataLine.Info(SourceDataLine.class, format));
			local.open(format);

			synchronized (DiscAudioPlayer.class) {
				if (token != playToken) {
					local.close();
					return;
				}
				line = local;
			}
			local.start();

			final int blockSamples = 512;
			final float smooth = 0.002f;
			pcm = MemoryUtil.memAllocShort(blockSamples * channels);
			byte[] out = new byte[blockSamples * channels * 2];
			ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);

			float curL = gainLeft;
			float curR = gainRight;

			while (true) {
				if (Thread.currentThread().isInterrupted() || token != playToken) {
					break;
				}
				pcm.clear();
				int samples = STBVorbis.stb_vorbis_get_samples_short_interleaved(decoder, channels, pcm);
				if (samples <= 0) {
					break;
				}

				float tL = gainLeft;
				float tR = gainRight;
				bb.clear();
				if (channels >= 2) {
					for (int i = 0; i < samples; i++) {
						curL += (tL - curL) * smooth;
						curR += (tR - curR) * smooth;
						short l = pcm.get(i * channels);
						short r = pcm.get(i * channels + 1);
						bb.putShort((short) (l * curL));
						bb.putShort((short) (r * curR));
					}
				} else {
					for (int i = 0; i < samples; i++) {
						curL += (tL - curL) * smooth;
						curR += (tR - curR) * smooth;
						short v = pcm.get(i);
						bb.putShort((short) (v * curL));
						bb.putShort((short) (v * curR));
					}
				}
				local.write(out, 0, samples * channels * 2);
			}
			local.drain();
			local.stop();
			local.close();
		} catch (Exception e) {
			MyFabricMod.LOGGER.warn("[{}] audio playback failed: {}", MyFabricMod.MOD_ID, e.toString());
		} finally {
			if (decoder != MemoryUtil.NULL) {
				STBVorbis.stb_vorbis_close(decoder);
			}
			if (pcm != null) {
				MemoryUtil.memFree(pcm);
			}
			if (oggBytes != null) {
				MemoryUtil.memFree(oggBytes);
			}
			if (local != null) {
				try {
					local.close();
				} catch (Exception ignored) {
				}
			}
			synchronized (DiscAudioPlayer.class) {
				if (token == playToken) {
					line = null;
				}
			}
		}
	}
}