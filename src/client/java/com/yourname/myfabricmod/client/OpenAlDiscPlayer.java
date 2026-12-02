package com.yourname.myfabricmod.client;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryUtil;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 唱片机音频引擎：把一张唱片里的曲目串行播放出来。
 *
 * <h2>三条 OpenAL 引擎硬规则（都踩过，别再踩）</h2>
 * <ol>
 *   <li>OpenAL 只对 <b>单声道</b> buffer 做 3D 空间化，立体声源的 AL_POSITION 会被忽略
 *       —— 所以所有音频都要下混成 mono。</li>
 *   <li>Minecraft 用 AL_INVERSE_DISTANCE 模型，该模型下 AL_MAX_DISTANCE 无效
 *       —— 所以距离衰减必须自己算（见 {@link #distanceGain}）。</li>
 *   <li>多台唱片机必须各自独立的 source，不能共用单例
 *       —— 所以每台唱片机一个 {@link Instance} + 一个线程。</li>
 * </ol>
 *
 * <h2>线程模型</h2>
 * 每个 {@link Instance} 跑在自己的线程里，主线程只负责调 API 和更新听者位置。
 * OpenAL 的 context 是线程绑定的，因此每次 AL 操作前都要 {@link HifiAudioContext#bind()}。
 */
public final class OpenAlDiscPlayer {
	private OpenAlDiscPlayer() {
	}

	// ================================================================================================
	//  一、常量
	// ================================================================================================

	/** 这个距离内音量满格 */
	private static final float REFERENCE_DISTANCE = 8.0f;
	/** 超出这个距离完全静音（但音频仍在播，只是增益为 0） */
	private static final float MAX_DISTANCE = 38.4f;

	/** 每个音源的缓冲数量（4 个足够平滑，太多会积压延迟） */
	private static final int NUM_BUFFERS = 4;
	/** 每个缓冲的采样数（8192 mono 16bit ≈ 0.37 秒 @22kHz） */
	private static final int SAMPLES_PER_BUFFER = 8192;

	/** 等待某首歌下载到本地的超时（毫秒） */
	private static final long WAIT_AUDIO_TIMEOUT_MS = 180_000L;

	/**
	 * 收到「发令」后统一等待多久才真正出声（毫秒）。
	 *
	 * 作用：吸收「网络包到达时刻的差异」和「打开文件 / 解码首块的耗时差异」。
	 * 大家都等同样长的时间再开始，起播时刻就对齐了；等待期间顺带完成预填充。
	 * 取值要盖住「打开文件 + 解码首块 + 填满 4 个缓冲」的耗时（大 WAV 实测 100~500ms）。
	 */
	private static final int START_LEAD_MS = 800;

	/** 暂停时轮询的间隔（毫秒） */
	private static final long PAUSE_POLL_MS = 50;
	/** 播放主循环的间隔（毫秒） */
	private static final long TICK_MS = 10;

	// ================================================================================================
	//  二、全局状态（主线程更新，播放线程读取）
	// ================================================================================================

	/** 每台正在播放的唱片机：位置 -> 播放实例 */
	private static final Map<BlockPos, Instance> INSTANCES = new ConcurrentHashMap<>();

	/** 因为本地缺音频而没能播放的唱片机：位置 -> 唱片数据（下载完成后重试） */
	private static final Map<BlockPos, Pending> PENDING = new ConcurrentHashMap<>();

	/** 游戏是否暂停（ESC 菜单）；主线程每 tick 更新 */
	private static volatile boolean paused = false;

	/** 游戏内置音量（主音量 × 唱片分类）；主线程每 tick 更新 */
	private static volatile float gameVolume = 1f;

	/** 玩家眼睛位置，用于算距离衰减 */
	private static volatile Vec3 listenerEye = null;

	/** 等待重试的记录 */
	private record Pending(DiscData data, int offsetMs) {
	}

	// ================================================================================================
	//  三、对外接口
	// ================================================================================================

	/** 从头播放一张唱片 */
	public static boolean play(BlockPos pos, DiscData data) {
		return play(pos, data, 0);
	}

	/**
	 * 从指定毫秒处开始播放（多人同步用：别人已经播到这个位置了，我接上去）。
	 *
	 * @return true 表示已由 OpenAL 接管
	 */
	public static boolean play(BlockPos pos, DiscData data, int startOffsetMs) {
		stop(pos);

		if (ALC10.alcGetCurrentContext() == 0L) {
			MyFabricMod.LOGGER.warn("[{}] no OpenAL context yet", MyFabricMod.MOD_ID);
			return false;
		}

		Instance inst = new Instance(pos, data, startOffsetMs);
		INSTANCES.put(pos.immutable(), inst);
		inst.start();
		return true;
	}

	public static void stop(BlockPos pos) {
		if (pos == null) {
			return;
		}
		Instance inst = INSTANCES.remove(pos.immutable());
		if (inst != null) {
			inst.stop();
			MyFabricMod.LOGGER.info("[{}] stop OpenAL at {}", MyFabricMod.MOD_ID, pos);
		}
	}

	/**
	 * 停止全部并等待线程退出。
	 *
	 * 必须 join：worker 负责 alSourceStop 和删除 source，不等它退完就返回，
	 * 断开世界时音频可能残留（这个 bug 排查过很久）。
	 */
	public static void stopAll() {
		List<Instance> snapshot = new ArrayList<>(INSTANCES.values());
		INSTANCES.clear();
		PENDING.clear();

		for (Instance inst : snapshot) {
			inst.stop();
		}
		for (Instance inst : snapshot) {
			inst.joinQuietly();
		}
	}

	/** 该位置当前在播的唱片数据；没在播返回 null */
	public static DiscData currentData(BlockPos pos) {
		if (pos == null) {
			return null;
		}
		Instance inst = INSTANCES.get(pos.immutable());
		return inst == null ? null : inst.data;
	}

	public static boolean isPlaying(BlockPos pos) {
		if (pos == null) {
			return false;
		}
		Instance inst = INSTANCES.get(pos.immutable());
		return inst != null && inst.isPlaying();
	}

	/** 主线程每 tick 调用：同步游戏暂停状态 */
	public static void setPaused(boolean value) {
		paused = value;
	}

	/**
	 * 某首歌的音频就绪（下载完成）后，重试之前等待它的唱片机。
	 * 由 {@link AudioTransfer} 在缓存落盘后调用。
	 */
	public static void retryFor(String songId) {
		if (songId == null) {
			return;
		}
		for (Map.Entry<BlockPos, Pending> e : List.copyOf(PENDING.entrySet())) {
			boolean uses = e.getValue().data().tracks().stream()
					.anyMatch(t -> songId.equals(t.id()));
			if (!uses) {
				continue;
			}
			PENDING.remove(e.getKey());
			MyFabricMod.LOGGER.info("[{}] audio {} ready, retrying {}",
					MyFabricMod.MOD_ID, songId, e.getKey());
			play(e.getKey(), e.getValue().data(), e.getValue().offsetMs());
		}
	}

	// ================================================================================================
	//  四、听者位置与音量
	// ================================================================================================

	/** 主线程每 tick 调用：更新听者位置 + 读取游戏音量设置 */
	public static void updateListener(Vec3 eye) {
		listenerEye = eye;
		gameVolume = readGameVolume();
		for (Instance inst : INSTANCES.values()) {
			inst.listenerEye = eye;
		}
	}

	/** 原版唱片机的声音归在 RECORDS 分类，这里保持一致（主音量 × 唱片音量） */
	private static float readGameVolume() {
		try {
			var opts = net.minecraft.client.Minecraft.getInstance().options;
			float master = opts.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER);
			float records = opts.getSoundSourceVolume(net.minecraft.sounds.SoundSource.RECORDS);
			return Math.max(0f, Math.min(1f, master * records));
		} catch (Throwable ignored) {
			return 1f;
		}
	}

	/**
	 * 距离衰减（平方衰减）。
	 *
	 * 为什么不用 AL_MAX_DISTANCE：MC 的 INVERSE_DISTANCE 模型下它无效，
	 * 所以关掉 AL 自带衰减（ROLLOFF_FACTOR=0），全部自己算。
	 */
	private static float distanceGain(Vec3 eye, Vec3 src) {
		if (eye == null || src == null) {
			return 1f;
		}
		double dist = eye.distanceTo(src);
		if (dist <= REFERENCE_DISTANCE) {
			return 1f;
		}
		if (dist >= MAX_DISTANCE) {
			return 0f;
		}
		double t = 1.0 - (dist - REFERENCE_DISTANCE) / (MAX_DISTANCE - REFERENCE_DISTANCE);
		return (float) (t * t);
	}

	// ================================================================================================
	//  五、单台唱片机的播放实例
	// ================================================================================================

	private static final class Instance {
		// ---- 5.1 字段 ----

		final BlockPos pos;
		final DiscData data;
		final Vec3 sourceVec;
		/** 从唱片第几毫秒开始播（多人同步用） */
		final int startOffsetMs;
		/** 收到「发令」的时刻，用于计算统一等待 */
		final long receivedAtMs = System.currentTimeMillis();

		volatile Vec3 listenerEye;
		volatile boolean running = true;
		volatile int sourceId = -1;
		volatile float currentGain = 1f;
		Thread worker;

		// ---- 5.2 生命周期 ----

		Instance(BlockPos pos, DiscData data, int startOffsetMs) {
			this.pos = pos.immutable();
			this.data = data;
			this.startOffsetMs = Math.max(0, startOffsetMs);
			this.sourceVec = Vec3.atCenterOf(this.pos);
			this.listenerEye = OpenAlDiscPlayer.listenerEye;
		}

		void start() {
			worker = new Thread(this::run, "hifiplayer-" + pos.toShortString());
			worker.setDaemon(true);
			worker.start();
		}

		void stop() {
			running = false;
			if (worker != null) {
				worker.interrupt();
			}
		}

		void joinQuietly() {
			if (worker == null || !worker.isAlive()) {
				return;
			}
			try {
				worker.join(500);
			} catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
		}

		boolean isPlaying() {
			int src = sourceId;
			return src != -1 && AL10.alGetSourcei(src, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING;
		}

		// ---- 5.3 播放主循环：一张唱片的所有曲目串行播完 ----

		private void run() {
			HifiAudioContext.bind();

			int src = -1;
			try {
				src = createSource();
				if (src == -1) {
					return;
				}
				sourceId = src;

				List<DiscData.Track> tracks = data.tracks();
				// 只用「发令时给定的偏移」定位，不再预先加上 START_LEAD_MS。
				// 真正的跳过量要等解码完、算出"实际已经过去多久"之后才知道（见下面）。
				int startIdx = locateTrack(tracks, startOffsetMs);
				if (startIdx >= tracks.size()) {
					MyFabricMod.LOGGER.info("[{}] disc already finished at {} (offset {}ms)",
							MyFabricMod.MOD_ID, pos, startOffsetMs);
					return;
				}

				if (startOffsetMs > 0) {
					MyFabricMod.LOGGER.info("[{}] resuming at {} from track {}/{}",
							MyFabricMod.MOD_ID, pos, startIdx + 1, tracks.size());
				}

				for (int i = startIdx; i < tracks.size(); i++) {
					if (!running || Thread.currentThread().isInterrupted()) {
						break;
					}
					DiscData.Track t = tracks.get(i);
					MyFabricMod.LOGGER.info("[{}] track {}/{}: {} ({}) at {}",
							MyFabricMod.MOD_ID, i + 1, tracks.size(), t.title(), t.id(), pos);

					// 第一首：先打开（解码可能耗时 1~2 秒），再等到统一时刻，
					// 然后按"实际已经过去多久"算跳过量 —— 这样慢的一端会自动多跳一点，
					// 和快的一端保持同一播放位置，不会白白丢掉开头。
					boolean first = (i == startIdx);
					TrackSource source = openTrack(t, 0);
					if (source == null) {
						continue;
					}
					if (first) {
						awaitStartMoment();
						int skip = actualSkipMs(startOffsetMs);
						source.seek(skip);
						MyFabricMod.LOGGER.info("[{}] start at {} with skip={}ms",
								MyFabricMod.MOD_ID, pos, skip);
					}
					try {
						playThrough(src, source);
					} finally {
						closeQuietly(source);

					}
				}

				AL10.alSourceStop(src);
				MyFabricMod.LOGGER.info("[{}] disc finished at {}", MyFabricMod.MOD_ID, pos);
			} catch (InterruptedException ie) {
				// 被 stop() 打断，属于正常退出
			} catch (Throwable t) {
				MyFabricMod.LOGGER.warn("[{}] OpenAL playback failed: {}",
						MyFabricMod.MOD_ID, t.toString());
			} finally {
				cleanupSource(src);
				INSTANCES.remove(pos, this);
			}
		}

		/** 创建并配置音源 */
		private int createSource() {
			HifiAudioContext.bind();
			int src = AL10.alGenSources();
			if (AL10.alGetError() != AL10.AL_NO_ERROR) {
				MyFabricMod.LOGGER.warn("[{}] alGenSources failed", MyFabricMod.MOD_ID);
				return -1;
			}
			AL10.alSourcef(src, AL10.AL_PITCH, 1.0f);
			AL10.alSourcef(src, AL10.AL_GAIN, currentGain);
			AL10.alSource3f(src, AL10.AL_POSITION,
					(float) sourceVec.x, (float) sourceVec.y, (float) sourceVec.z);
			// 关掉 AL 自带衰减，距离增益自己算（见 distanceGain 注释）
			AL10.alSourcef(src, AL10.AL_ROLLOFF_FACTOR, 0.0f);
			AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
			return src;
		}

		/** 销毁音源（必须在绑定了 context 的线程里调用） */
		private void cleanupSource(int src) {
			if (src == -1) {
				return;
			}
			try {
				HifiAudioContext.bind();
				AL10.alSourceStop(src);
				int queued = AL10.alGetSourcei(src, AL10.AL_BUFFERS_QUEUED);
				while (queued-- > 0) {
					AL10.alDeleteBuffers(AL10.alSourceUnqueueBuffers(src));
				}
				AL10.alDeleteSources(src);
			} catch (Throwable ignored) {
			}
			sourceId = -1;
		}

		/** 按累计时长定位到第几首开始 */
		private static int locateTrack(List<DiscData.Track> tracks, int skipMs) {
			int idx = 0;
			int remain = skipMs;
			while (idx < tracks.size()) {
				int dur = Math.max(1, tracks.get(idx).seconds()) * 1000;
				if (remain < dur) {
					break;
				}
				remain -= dur;
				idx++;
			}
			return idx;
		}

		/** 算出在第 idx 首曲目内部应该跳过多少毫秒 */
		private static int remainingOffsetInTrack(List<DiscData.Track> tracks, int idx, int skipMs) {
			int remain = skipMs;
			for (int i = 0; i < idx; i++) {
				remain -= Math.max(1, tracks.get(i).seconds()) * 1000;
			}
			return Math.max(0, remain);
		}

		/**
		 * 第一首曲目应该跳过多少毫秒。
		 *
		 * <p>基准是「发令时刻」，目标是让所有端播到同一个位置：
		 * <pre>
		 *   理想时刻 = receivedAt + LEAD
		 *   如果现在已经过了理想时刻（解码慢），就跳过 (now - receivedAt)，
		 *   让内容进度追上别人
		 *   如果还没到（解码快），awaitStartMoment 已经等到位，跳过 LEAD
		 * </pre>
		 * 这样无论解码快慢，都不会丢掉歌曲开头。
		 */
		private int actualSkipMs(int baseOffsetMs) {
			long elapsed = System.currentTimeMillis() - receivedAtMs;
			return Math.max(0, baseOffsetMs + (int) Math.min(Integer.MAX_VALUE, elapsed));
		}

		/** 等到「收到发令 + START_LEAD_MS」这个统一时刻，然后各端一起出声 */
		private void awaitStartMoment() throws InterruptedException {
			long waitMs = (receivedAtMs + START_LEAD_MS) - System.currentTimeMillis();
			if (waitMs > 0) {
				Thread.sleep(waitMs);
			}
		}

		// ---- 5.4 单曲播放：所有音源共用同一套播放循环 ----

		/** 打开一首曲目的音源；本地没有就请求下载并等待 */
		private TrackSource openTrack(DiscData.Track track, int skipMs) throws Exception {
			Path file = MusicLibrary.findById(track.id());

			if (file == null || !Files.isRegularFile(file)) {
				MyFabricMod.LOGGER.info("[{}] audio {} not local, downloading before playing",
						MyFabricMod.MOD_ID, track.id());
				AudioTransfer.rememberTitle(track.id(), track.title());
				AudioTransfer.requestDownload(track.id());
				file = waitForAudio(track.id());
				if (file == null) {
					MyFabricMod.LOGGER.warn("[{}] gave up waiting for audio {} ({})",
							MyFabricMod.MOD_ID, track.title(), track.id());
					return null;
				}
				MyFabricMod.LOGGER.info("[{}] audio {} ready, starting playback",
						MyFabricMod.MOD_ID, track.title());
			}

			// OGG：让 ffmpeg 解成内存 PCM 再播。
			// 本环境的 stb_vorbis native 绑定对正常 OGG 会报 err=34，
			// 而 ffmpeg 解码稳定，且全程不产生任何文件。
			if (AudioDecoder.isOgg(file)) {
				byte[] pcm = Ffmpeg.decodeToPcm(file);
				if (pcm != null) {
					return new PcmSource(pcm, skipMs);
				}
				MyFabricMod.LOGGER.warn("[{}] ffmpeg decode failed for {}, skipping",
						MyFabricMod.MOD_ID, file.getFileName());
				return null;
			}
			return new StreamSource(file, skipMs);
		}


		/** 阻塞等待下载，唱片机被停时提前放弃 */
		private Path waitForAudio(String songId) throws InterruptedException {
			long deadline = System.currentTimeMillis() + WAIT_AUDIO_TIMEOUT_MS;
			while (running && !Thread.currentThread().isInterrupted()
					&& System.currentTimeMillis() < deadline) {
				Path p = MusicLibrary.findById(songId);
				if (p != null && Files.isRegularFile(p)) {
					return p;
				}
				// 服务端明确说没有这首歌：立刻放弃，不干等到 180 秒超时
				if (AudioTransfer.isFailed(songId)) {
					MyFabricMod.LOGGER.warn("[{}] server has no audio for {}, skipping",
							MyFabricMod.MOD_ID, songId);
					return null;
				}
				Thread.sleep(250);
			}
			return null;
		}

		/**
		 * 播放一个音源直到它放完（或被打断）。这是唯一的播放循环，
		 * ogg 和解码两路都走这里。
		 */
		private void playThrough(int src, TrackSource source) throws Exception {
			int[] buffers = new int[NUM_BUFFERS];
			ShortBuffer scratch = MemoryUtil.memAllocShort(SAMPLES_PER_BUFFER);

			try {
				int queued = 0;
				for (int i = 0; i < NUM_BUFFERS; i++) {
					buffers[i] = AL10.alGenBuffers();
					if (source.fill(buffers[i], scratch)) {
						AL10.alSourceQueueBuffers(src, buffers[i]);
						queued++;
					} else {
						break;
					}
				}
				if (queued == 0) {
					MyFabricMod.LOGGER.warn("[{}] no audio data decoded at {}",
							MyFabricMod.MOD_ID, pos);
					return;
				}

				AL10.alSourcePlay(src);

				boolean eof = queued < NUM_BUFFERS;
				boolean wasPaused = false;

				while (running && !Thread.currentThread().isInterrupted()) {
					// 每轮重绑：MC 的 SoundEngine 也会抢这个 context
					HifiAudioContext.bind();

					// ESC 暂停：暂停 source 而不是停止，退出菜单后从原位置继续
					if (paused) {
						if (!wasPaused) {
							AL10.alSourcePause(src);
							wasPaused = true;
						}
						Thread.sleep(PAUSE_POLL_MS);
						continue;
					}
					if (wasPaused) {
						AL10.alSourcePlay(src);
						wasPaused = false;
					}

					applyGain(src);

					int processed = AL10.alGetSourcei(src, AL10.AL_BUFFERS_PROCESSED);
					while (processed-- > 0) {
						int buf = AL10.alSourceUnqueueBuffers(src);
						if (!eof) {
							if (source.fill(buf, scratch)) {
								AL10.alSourceQueueBuffers(src, buf);
							} else {
								eof = true;
							}
						}
					}

					if (eof && AL10.alGetSourcei(src, AL10.AL_BUFFERS_QUEUED) == 0) {
						break;
					}
					Thread.sleep(TICK_MS);
				}

				AL10.alSourceStop(src);
			} finally {
				for (int b : buffers) {
					if (b != 0) {
						AL10.alDeleteBuffers(b);
					}
				}
				MemoryUtil.memFree(scratch);
			}
		}

		/** 平滑调整增益（避免走近走远时音量突变） */
		private void applyGain(int src) {
			float target = distanceGain(listenerEye, sourceVec) * gameVolume;
			currentGain += (target - currentGain) * 0.25f;
			if (Math.abs(target - currentGain) < 0.002f) {
				currentGain = target;
			}
			AL10.alSourcef(src, AL10.AL_GAIN, currentGain);
		}
	}

	// ================================================================================================
	//  六、音源抽象：ogg 与「内置解码器」两路，对播放循环暴露同一个接口
	// ================================================================================================

	/** 一个可以不断产出 mono 16bit PCM 的音源 */
	private interface TrackSource extends AutoCloseable {
		/**
		 * 往指定的 AL buffer 填一块音频。
		 *
		 * @return false 表示已经读到结尾
		 */
		boolean fill(int alBuffer, ShortBuffer scratch) throws Exception;

		/**
		 * 跳到指定毫秒处（第一首对齐用）。
		 * 默认不做事——只有能随机访问的音源才需要实现。
		 */
		default void seek(int ms) {
		}

		@Override
		void close();
	}

	/**
	 * 内存 PCM —— 由 ffmpeg 解好的裸数据，直接喂 OpenAL。
	 *
	 * <p>数据是 16bit 小端交错、44.1kHz 立体声（见 {@link Ffmpeg#decodeToPcm}）。
	 * 播放时下混成单声道，因为 OpenAL 只对单声道做 3D 空间化。
	 */
	private static final class PcmSource implements TrackSource {
		private final ByteBuffer pcm;
		private final int channels = Ffmpeg.PCM_CHANNELS;
		private final int sampleRate = Ffmpeg.PCM_RATE;
		private final int bytesPerFrame = channels * 2;
		private final ShortBuffer mono;
		private int pos;

		PcmSource(byte[] data, int skipMs) {
			this.pcm = ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
			this.mono = MemoryUtil.memAllocShort(SAMPLES_PER_BUFFER);

			// 定位：跳过前面的字节，并对齐到帧边界
			if (skipMs > 0) {
				long skipBytes = (long) skipMs * sampleRate / 1000L * bytesPerFrame;
				int p = (int) Math.min(data.length, Math.max(0, skipBytes));
				p -= p % bytesPerFrame;
				this.pos = p;
			}
			MyFabricMod.LOGGER.info("[{}] pcm source: {} ch, {} Hz, {} KB",
					MyFabricMod.MOD_ID, channels, sampleRate, data.length / 1024);
		}

		@Override
		public void seek(int ms) {
			if (ms <= 0) {
				pos = 0;
				return;
			}
			long skipBytes = (long) ms * sampleRate / 1000L * bytesPerFrame;
			int p = (int) Math.min(pcm.capacity(), Math.max(0, skipBytes));
			p -= p % bytesPerFrame;   // 对齐到帧边界
			this.pos = p;
		}

		@Override
		public boolean fill(int alBuffer, ShortBuffer scratch) {
			int availFrames = (pcm.capacity() - pos) / bytesPerFrame;
			if (availFrames <= 0) {
				return false;
			}
			int frames = Math.min(SAMPLES_PER_BUFFER, availFrames);

			mono.clear();
			pcm.position(pos);
			if (channels == 1) {
				for (int i = 0; i < frames; i++) {
					mono.put(pcm.getShort());
				}
			} else {
				// 多声道下混：所有声道取平均（只取前两个会错位成噪声）
				for (int i = 0; i < frames; i++) {
					int sum = 0;
					for (int ch = 0; ch < channels; ch++) {
						sum += pcm.getShort();
					}
					mono.put((short) (sum / channels));
				}
			}
			mono.flip();
			AL10.alBufferData(alBuffer, AL10.AL_FORMAT_MONO16, mono, sampleRate);
			pos += frames * bytesPerFrame;
			return true;
		}

		@Override
		public void close() {
			MemoryUtil.memFree(mono);
		}
	}

	/** .ogg —— 用 Minecraft 自带的 stb_vorbis 解码 */
	private static final class OggSource implements TrackSource {
		private final ByteBuffer memory;
		private final long decoder;
		private final int channels;
		private final int sampleRate;
		private final ShortBuffer pcm;
		private final ShortBuffer mono;

		OggSource(Path file, int skipMs) throws Exception {
			byte[] raw = Files.readAllBytes(file);
			// 用内存解码而不是 stb_vorbis_open_filename：
			// 后者走 ANSI fopen，中文路径会失败（曾经的坑）。
			// memByteBuffer(byte[]) 直接从数组复制并返回 position=0 / limit=len 的 buffer，
			// 比 memAlloc + put + flip 少一步手工状态管理，不容易出错。
			this.memory = org.lwjgl.BufferUtils.createByteBuffer(raw.length);
			memory.put(raw).flip();

			MyFabricMod.LOGGER.info("[{}] ogg open: len={} cap={} pos={} lim={} rem={} magic={}{}{}{}",
					MyFabricMod.MOD_ID, raw.length, memory.capacity(), memory.position(),
					memory.limit(), memory.remaining(),
					(char) raw[0], (char) raw[1], (char) raw[2], (char) raw[3]);

			IntBuffer error = MemoryUtil.memAllocInt(1);
			try {
				this.decoder = STBVorbis.stb_vorbis_open_memory(memory, error, null);
				if (decoder == MemoryUtil.NULL) {
					int code = error.get(0);
					throw new IllegalStateException("ogg decode failed err=" + code
							+ " (" + file.getFileName() + ", " + raw.length + " bytes,"
							+ " rem=" + memory.remaining() + ")");
				}
			} finally {
				MemoryUtil.memFree(error);
			}

			STBVorbisInfo info = STBVorbisInfo.malloc();
			try {
				STBVorbis.stb_vorbis_get_info(decoder, info);
				this.channels = info.channels();
				this.sampleRate = info.sample_rate();
			} finally {
				info.free();
			}

			// 定位：stb_vorbis 按采样帧 seek
			if (skipMs > 0) {
				long targetSample = (long) skipMs * sampleRate / 1000L;
				STBVorbis.stb_vorbis_seek_frame(decoder,
						(int) Math.min(Integer.MAX_VALUE, targetSample));
			}

			this.pcm = MemoryUtil.memAllocShort(SAMPLES_PER_BUFFER * channels);
			this.mono = MemoryUtil.memAllocShort(SAMPLES_PER_BUFFER);
			MyFabricMod.LOGGER.info("[{}] ogg {} ({} ch -> mono for 3D, {} Hz)",
					MyFabricMod.MOD_ID, file.getFileName(), channels, sampleRate);
		}

		/** 只打印一次解码诊断，用来确认 PCM 数据是否合理 */
		private boolean logged = false;

		@Override
		public boolean fill(int alBuffer, ShortBuffer scratch) {
			pcm.clear();
			int samples = STBVorbis.stb_vorbis_get_samples_short_interleaved(decoder, channels, pcm);
			if (samples <= 0) {
				return false;
			}
			if (!logged) {
				logged = true;
				StringBuilder sb = new StringBuilder();
				int probe = Math.min(8, samples * channels);
				for (int i = 0; i < probe; i++) {
					sb.append(pcm.get(i)).append((char) 32);
				}
				MyFabricMod.LOGGER.info("[{}] ogg decode probe: {} ch, {} Hz, {} frames, first: {}",
						MyFabricMod.MOD_ID, channels, sampleRate, samples, sb.toString().trim());
			}
			if (channels == 1) {
				// 单声道：直接交给 AL
				pcm.position(0);
				pcm.limit(samples);
				AL10.alBufferData(alBuffer, AL10.AL_FORMAT_MONO16, pcm, sampleRate);
			} else {
				// 多声道下混成单声道。OpenAL 只对单声道 buffer 做 3D 定位。
				// 用「所有声道取平均」而不是只取前两个：万一文件是 5.1 之类，
				// 只读 L/R 会让帧偏移错位，听起来就是一片噪声。
				mono.clear();
				for (int i = 0; i < samples; i++) {
					int base = i * channels;
					int sum = 0;
					for (int ch = 0; ch < channels; ch++) {
						sum += pcm.get(base + ch);
					}
					mono.put((short) (sum / channels));
				}
				mono.flip();
				AL10.alBufferData(alBuffer, AL10.AL_FORMAT_MONO16, mono, sampleRate);
			}
			return true;
		}

		@Override
		public void close() {
			STBVorbis.stb_vorbis_close(decoder);
			MemoryUtil.memFree(pcm);
			MemoryUtil.memFree(mono);
			MemoryUtil.memFree(memory);
		}
	}

	/** .wav / .mp3 / .flac —— 由 {@link AudioDecoder} 解成 16bit PCM */
	private static final class StreamSource implements TrackSource {
		private final AudioInputStream stream;
		private final int channels;
		private final int sampleRate;
		private final byte[] raw;
		private final ShortBuffer mono;

		StreamSource(Path file, int skipMs) throws Exception {
			this.stream = AudioDecoder.open(file);
			AudioFormat fmt = stream.getFormat();
			this.channels = fmt.getChannels();
			this.sampleRate = (int) fmt.getSampleRate();

			// 只支持 16bit PCM。24bit/32bit 的帧大小不同，
			// 按 16bit 读会把数据错位成一片噪声 —— 宁可明确失败也不要放噪声。
			int bits = fmt.getSampleSizeInBits();
			if (bits != 16) {
				throw new IllegalStateException("unsupported bit depth " + bits
						+ " (only 16-bit supported): " + file.getFileName());
			}
			this.raw = new byte[SAMPLES_PER_BUFFER * channels * 2];
			this.mono = MemoryUtil.memAllocShort(SAMPLES_PER_BUFFER);

			// 定位：直接丢弃前面的 PCM 数据
			if (skipMs > 0) {
				long bytesToSkip = (long) skipMs * sampleRate / 1000L * channels * 2L;
				byte[] sink = new byte[65536];
				long skipped = 0;
				while (skipped < bytesToSkip) {
					int n = stream.read(sink, 0,
							(int) Math.min((long) sink.length, bytesToSkip - skipped));
					if (n <= 0) {
						break;
					}
					skipped += n;
				}
			}

			MyFabricMod.LOGGER.info("[{}] decode {} ({} ch -> mono for 3D, {} Hz)",
					MyFabricMod.MOD_ID, file.getFileName(), channels, sampleRate);
		}

		@Override
		public boolean fill(int alBuffer, ShortBuffer scratch) throws Exception {
			int total = 0;
			int want = raw.length;
			while (total < want) {
				int n = stream.read(raw, total, want - total);
				if (n <= 0) {
					break;
				}
				total += n;
			}

			int frameBytes = channels * 2;
			if (total < frameBytes) {
				return false;
			}

			int frames = total / frameBytes;
			ByteBuffer bb = ByteBuffer.wrap(raw, 0, frames * frameBytes)
					.order(java.nio.ByteOrder.LITTLE_ENDIAN);
			mono.clear();
			if (channels == 1) {
				for (int i = 0; i < frames; i++) {
					mono.put(bb.getShort());
				}
			} else {
				// 多声道下混：所有声道取平均（同 OggSource 的理由）
				short[] frame = new short[channels];
				for (int i = 0; i < frames; i++) {
					int sum = 0;
					for (int ch = 0; ch < channels; ch++) {
						frame[ch] = bb.getShort();
						sum += frame[ch];
					}
					mono.put((short) (sum / channels));
				}
			}
			mono.flip();
			AL10.alBufferData(alBuffer, AL10.AL_FORMAT_MONO16, mono, sampleRate);
			return true;
		}

		@Override
		public void close() {
			try {
				stream.close();
			} catch (Exception ignored) {
			}
			MemoryUtil.memFree(mono);
		}
	}

	private static void closeQuietly(TrackSource source) {
		try {
			source.close();
		} catch (Throwable ignored) {
		}
	}
}