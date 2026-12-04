package com.yourname.myfabricmod.client;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.ModNetwork;
import com.yourname.myfabricmod.MyFabricMod;
import com.yourname.myfabricmod.net.AudioChunkPayload;
import com.yourname.myfabricmod.net.AudioRequestPayload;
import com.yourname.myfabricmod.net.AudioStatusPayload;
import com.yourname.myfabricmod.net.AudioUploadPayload;

public final class AudioTransfer {
	private AudioTransfer() {
	}

	private static final int UPLOAD_DELAY_MS = 20;

	/**
	 * HUD 用它当分母，才不会因为某首歌完成而让分母变小。
	 */
	private static volatile int sessionTotal = 0;
	private static final java.util.Set<String> SESSION_DONE =
			java.util.concurrent.ConcurrentHashMap.newKeySet();

	/**
	 * <p>用独立标记而不是 {@code DiscBurner.isBurning()} 判断：后者在
	 * {@code burnAsync} 里是先置 true 再起线程，如果拿它当拦截条件，
	 * 刻录自己的 {@code beginSession} 也会被拦掉，分母永远是 0。
	 */
	private static volatile boolean burnMode = false;

	public static boolean isBurnMode() {
		return burnMode;
	}

	public static void beginBurnSession(int totalTracks) {
		burnMode = true;
		resetTrackProgress();
		byteMode = false;
		totalBytes = 0;
		doneBytes = 0;
		bytesPerSec = 0;
		sessionTotal = Math.max(0, totalTracks);
		SESSION_DONE.clear();
	}

	public static void beginSession(int total) {
		// 刻录进行中就不要覆盖了。
		if (burnMode) {
			return;
		}
		resetTrackProgress();
		byteMode = false;
		totalBytes = 0;
		doneBytes = 0;
		bytesPerSec = 0;
		sessionTotal = Math.max(0, total);
		SESSION_DONE.clear();
	}

	public static void markDone(String songId) {
		if (songId != null) {
			SESSION_DONE.add(songId);
		}
	}

	// ================================================================================================

	private static volatile boolean byteMode = false;
	private static volatile long totalBytes = 0;
	private static volatile long doneBytes = 0;

	private static volatile double bytesPerSec = 0;

	/**
	 * @param total  全部曲目的字节总数（用来算百分比）
	 * @param tracks 曲目数（用来显示「已完成 X / Y 首」，0 表示不显示）
	 */
	public static void beginByteSession(long total, int tracks) {
		// 同上：刻录中不被播放流程覆盖
		if (burnMode) {
			return;
		}
		byteMode = true;
		totalBytes = Math.max(0, total);
		doneBytes = 0;
		bytesPerSec = 0;
		sessionTotal = Math.max(0, tracks);
		SESSION_DONE.clear();
	}

	private static long lastRecvTime = 0;

	/**
	 * @param total  所有准备中唱片的字节总数
	 * @param tracks 所有准备中唱片的曲目总数
	 */
	public static void setSessionTotals(long total, int tracks) {
		// 刻录中不许被播放流程改分母，否则刻录界面的进度会乱跳
		if (burnMode) {
			return;
		}
		byteMode = true;
		totalBytes = Math.max(0, total);
		sessionTotal = Math.max(0, tracks);
		if (doneBytes > totalBytes) {
			doneBytes = totalBytes;   // 防止换唱片后进度超过 100%
		}
	}

	/**
	 * <p>如果直接调 {@link #beginByteSession}，会把 {@code doneBytes} 清零，
	 */
	public static void extendByteSession(long addBytes, int addTracks) {
		if (!byteMode || totalBytes <= 0) {
			beginByteSession(addBytes, addTracks);
			return;
		}
		totalBytes += Math.max(0, addBytes);
		sessionTotal += Math.max(0, addTracks);
	}

	// ================================================================================================

	private static volatile int trackIndex = 0;
	private static volatile float trackProgress = 0f;

	/**
	 * <pre>
	 * </pre>
	 * @param index    当前第几首（0 起）
	 * @param progress 这首自己的进度 0~1
	 */
	public static void setTrackProgress(int index, float progress) {
		trackIndex = Math.max(0, index);
		trackProgress = Math.max(0f, Math.min(1f, progress));
	}

	private static void resetTrackProgress() {
		trackIndex = 0;
		trackProgress = 0f;
	}

	public static void addReceived(long bytes) {
		if (bytes <= 0) {
			return;
		}
		doneBytes += bytes;

		long now = System.currentTimeMillis();
		if (lastRecvTime > 0) {
			long dt = Math.max(1L, now - lastRecvTime);
			double instant = bytes * 1000.0 / dt;   // 这一块的瞬时速度
			// 新值占 30%，旧值占 70%：平滑但不迟钝
			bytesPerSec = bytesPerSec <= 0 ? instant : bytesPerSec * 0.7 + instant * 0.3;
		}
		lastRecvTime = now;
	}

	public static float progressPercentFloat() {
		if (byteMode && totalBytes > 0) {
			return Math.min(100f, doneBytes * 100f / totalBytes);
		}
		if (sessionTotal > 0) {
			// 分子用 trackIndex（当前第几首 = 已完成的曲目数）而不是 SESSION_DONE.size()。
			//
			float done = trackIndex + trackProgress;
			return Math.min(100f, done * 100f / sessionTotal);
		}
		return 0f;
	}

	public static double bytesPerSecond() {
		return bytesPerSec;
	}

	public static boolean isFailed(String songId) {
		return songId != null && FAILED.contains(songId);
	}

	public static boolean hasActiveTransfer() {
		return !DOWNLOADS.isEmpty() || !QUEUE.isEmpty() || !PROGRESS.isEmpty();
	}

	public static int sessionTotal() {
		return sessionTotal;
	}

	public static int sessionDone() {
		return SESSION_DONE.size();
	}

	public static void endSession() {
		burnMode = false;
		resetTrackProgress();
		byteMode = false;
		totalBytes = 0;
		doneBytes = 0;
		bytesPerSec = 0;
		sessionTotal = 0;
		SESSION_DONE.clear();
	}

	private static final int MAX_CONCURRENT = 3;

	private static final java.util.Deque<String> QUEUE = new java.util.concurrent.ConcurrentLinkedDeque<>();

	private static final Set<String> UPLOADED = ConcurrentHashMap.newKeySet();

	static {
		loadUploadedIndex();
	}

	private static java.nio.file.Path indexFile() {
		return cacheDir().resolve("uploaded.txt");
	}

	private static void loadUploadedIndex() {
		try {
			java.nio.file.Path f = indexFile();
			if (Files.isRegularFile(f)) {
				UPLOADED.addAll(Files.readAllLines(f));
			}
		} catch (Exception ignored) {
		}
	}

	private static void saveUploadedIndex() {
		try {
			Files.write(indexFile(), UPLOADED);
		} catch (Exception ignored) {
		}
	}

	private static final Map<String, Download> DOWNLOADS = new ConcurrentHashMap<>();

	private static final Map<String, int[]> PROGRESS = new ConcurrentHashMap<>();

	private static final Map<String, Integer> RETRY_COUNT = new ConcurrentHashMap<>();
	private static final java.util.Set<String> FAILED = ConcurrentHashMap.newKeySet();

	private static final Map<String, Long> LAST_DATA = new ConcurrentHashMap<>();

	private static final long STALL_RETRY_MS = 15_000L;

	public static void tick() {
		try {
			tickInner();
		} catch (Throwable t) {
			MyFabricMod.LOGGER.error("[{}] download tick failed: {}", MyFabricMod.MOD_ID, t.toString());
		}
	}

	private static void tickInner() {
		if (DOWNLOADS.isEmpty()) {
			return;
		}
		// 不在世界里时不做任何重试（避免上面那个崩溃）
		var mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null) {
			return;
		}
		if (!ClientPlayNetworking.canSend(AudioRequestPayload.TYPE)) {
			return;
		}
		long now = System.currentTimeMillis();
		for (String songId : java.util.List.copyOf(DOWNLOADS.keySet())) {
			Long last = LAST_DATA.get(songId);
			if (last == null) {
				LAST_DATA.put(songId, now);
				continue;
			}
			if (now - last > STALL_RETRY_MS) {
				int tries = RETRY_COUNT.merge(songId, 1, Integer::sum);
				MyFabricMod.LOGGER.warn("[{}] download stalled for {} at {}%, retry #{}",
						MyFabricMod.MOD_ID, songId, progressPercent(songId), tries);
				DOWNLOADS.remove(songId);
				// 注意：这里**不**移除 PROGRESS —— 否则 HUD 上这一条会突然消失再出现，
				LAST_DATA.remove(songId);
				if (tries > 20) {
					MyFabricMod.LOGGER.error("[{}] giving up on {} after {} retries",
							MyFabricMod.MOD_ID, songId, tries);
					RETRY_COUNT.remove(songId);
					PROGRESS.remove(songId);
				} else {
					requestDownload(songId);
					pumpQueue();
				}
			}
		}
	}

	public static int progressPercent(String songId) {
		int[] v = PROGRESS.get(songId);
		if (v == null || v[1] <= 0) {
			return 0;
		}
		return (int) (v[0] * 100L / v[1]);
	}

	private static final Map<String, String> TITLES = new ConcurrentHashMap<>();

	public static Map<String, int[]> progressSnapshot() {
		return PROGRESS;
	}

	public static String titleOf(String songId) {
		return TITLES.getOrDefault(songId, songId);
	}

	public static void rememberTitle(String songId, String title) {
		if (songId != null && title != null) {
			TITLES.put(songId, title);
		}
	}

	/**
	 * <pre>
	 *   HiFi Downloads/
	 *   ├── &lt;hash&gt;.ogg       刻录时本地转码的成品
	 * </pre>
	 */
	public static Path cacheDir() {
		Path dir = Minecraft.getInstance().gameDirectory.toPath()
				.resolve("HiFi Downloads").resolve("cache");
		try {
			Files.createDirectories(dir);
		} catch (IOException ignored) {
		}
		return dir;
	}

	public static Path findCached(String songId) {
		if (songId == null || songId.isBlank()) {
			return null;
		}
		Path dir = cacheDir();
		// ogg 优先：它就是刻录/分发用的格式
		for (String ext : new String[] {"ogg", "flac", "mp3", "wav", "m4a"}) {
			Path p = dir.resolve(songId + "." + ext);
			if (Files.isRegularFile(p)) {
				return p;
			}
		}
		return null;
	}

	private static int partSize(String songId) {
		Path part = cacheDir().resolve(songId + ".part");
		try {
			if (Files.isRegularFile(part)) {
				long n = Files.size(part);
				return n > Integer.MAX_VALUE ? 0 : (int) n;
			}
		} catch (IOException ignored) {
		}
		return 0;
	}

	public static boolean isDownloading(String songId) {
		return DOWNLOADS.containsKey(songId);
	}

	public static void requestDownload(String songId) {
		if (songId == null || songId.isBlank() || DOWNLOADS.containsKey(songId)) {
			return;
		}
		if (findCached(songId) != null) {
			return;
		}
		if (QUEUE.contains(songId)) {
			return;
		}
		if (!ClientPlayNetworking.canSend(AudioRequestPayload.TYPE)) {
			return;
		}
		if (DOWNLOADS.size() >= MAX_CONCURRENT) {
			QUEUE.addLast(songId);
			MyFabricMod.LOGGER.info("[{}] queued {} (running {}/{})",
					MyFabricMod.MOD_ID, songId, DOWNLOADS.size(), MAX_CONCURRENT);
			return;
		}
		startRequest(songId);
	}

	private static void startRequest(String songId) {
		// 关键：不在游戏里（回主菜单/断开连接）时绝不能发包，
		// 否则 ClientPlayNetworking.send 会抛 "Cannot send packets when not in game!" 直接崩游戏。
		if (!ClientPlayNetworking.canSend(AudioRequestPayload.TYPE)) {
			QUEUE.addFirst(songId);   // 放回队首，进服后再试
			return;
		}
		int resume = partSize(songId);
		MyFabricMod.LOGGER.info("[{}] requesting audio {} from server (resume at {} KB)",
				MyFabricMod.MOD_ID, songId, resume / 1024);
		ClientPlayNetworking.send(new AudioRequestPayload(songId, resume));
	}

	private static void pumpQueue() {
		while (DOWNLOADS.size() < MAX_CONCURRENT && !QUEUE.isEmpty()) {
			String next = QUEUE.pollFirst();
			if (next == null) {
				return;
			}
			if (DOWNLOADS.containsKey(next) || findCached(next) != null) {
				continue;
			}
			MyFabricMod.LOGGER.info("[{}] starting queued download {}",
					MyFabricMod.MOD_ID, next);
			startRequest(next);
		}
	}

	public static int queuedCount() {
		return QUEUE.size();
	}

	public static void onStatus(AudioStatusPayload payload) {
		try {
			handleStatus(payload);
		} catch (Throwable t) {
			MyFabricMod.LOGGER.error("[{}] status handling failed: {}",
					MyFabricMod.MOD_ID, t.toString());
		}
	}

	private static void handleStatus(AudioStatusPayload payload) {
		if (!payload.available()) {
			MyFabricMod.LOGGER.warn("[{}] server has no audio for {} (burner never uploaded it)",
					MyFabricMod.MOD_ID, payload.songId());
			DOWNLOADS.remove(payload.songId());
			PROGRESS.remove(payload.songId());
			LAST_DATA.remove(payload.songId());
			RETRY_COUNT.remove(payload.songId());
			FAILED.add(payload.songId());   // 等待方据此立刻放弃，不再干等到超时
			markDone(payload.songId());
			pumpQueue();   // 腾出并发位，让排队的歌顶上
			return;
		}
		int resume = Math.min(partSize(payload.songId()), payload.total());
		DOWNLOADS.put(payload.songId(), new Download(payload.songId(), payload.total(), resume));
		PROGRESS.put(payload.songId(), new int[] {resume, payload.total()});
	}

	public static void onChunk(AudioChunkPayload payload) {
		try {
			handleChunk(payload);
		} catch (Throwable t) {
			// 任何异常都不能冒泡到客户端 tick，否则整局游戏会崩
			MyFabricMod.LOGGER.error("[{}] chunk handling failed for {}: {}",
					MyFabricMod.MOD_ID, payload.songId(), t.toString());
		}
	}

	private static void handleChunk(AudioChunkPayload payload) {
		Download d = DOWNLOADS.get(payload.songId());
		if (d == null) {
			return;
		}
		d.write(payload.offset(), payload.data());
		// 字节级进度 + 测速窗口。没有这一行，下载进度永远是 0.0%
		addReceived(payload.data().length);
		LAST_DATA.put(payload.songId(), System.currentTimeMillis());
		PROGRESS.put(payload.songId(), new int[] {d.received, payload.total()});
		if (d.received >= payload.total()) {
			DOWNLOADS.remove(payload.songId());
			PROGRESS.remove(payload.songId());
			LAST_DATA.remove(payload.songId());
			markDone(payload.songId());
			Path saved = d.finish(payload.ext());
			if (saved != null) {
				MyFabricMod.LOGGER.info("[{}] cached {} ({} KB)",
						MyFabricMod.MOD_ID, saved.getFileName(), Files.exists(saved)
								? saved.toFile().length() / 1024 : 0);
				// 音频到齐了：把之前因缺文件而中断的唱片机重新播起来
				OpenAlDiscPlayer.retryFor(payload.songId());
			pumpQueue();
			}
		}
	}

	private static final class Download {
		final String songId;
		final int total;
		final Path partFile;
		int received;

		Download(String songId, int total, int resume) {
			this.songId = songId;
			this.total = total;
			this.partFile = cacheDir().resolve(songId + ".part");
			this.received = resume;
		}

		synchronized void write(int offset, byte[] data) {
			try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(partFile.toFile(), "rw")) {
				raf.seek(offset);
				raf.write(data);
				received = Math.max(received, offset + data.length);
			} catch (IOException e) {
				MyFabricMod.LOGGER.warn("[{}] cache write failed: {}",
						MyFabricMod.MOD_ID, e.toString());
			}
		}

		synchronized Path finish(String ext) {
			try {
				Path target = cacheDir().resolve(songId + "." + ext);
				Files.move(partFile, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				return target;
			} catch (IOException e) {
				MyFabricMod.LOGGER.warn("[{}] cache finalize failed: {}",
						MyFabricMod.MOD_ID, e.toString());
				return null;
			}
		}
	}

	/**
	 * 为什么必须有它：刻录时若用后台线程上传，玩家刻完立刻退出游戏，
	 * 所以刻录流程改为「先传完音频，再生成唱片」，保证拿到唱片的人一定能听到。
	 * @return true 表示全部分块都已发出
	 */
	public static boolean uploadBlocking(Path file, String songId, long timeoutMs) {
		if (file == null || songId == null) {
			return false;
		}
		try {
			byte[] all = Files.readAllBytes(file);
			String name = file.getFileName().toString();
			int dot = name.lastIndexOf('.');
			String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "bin";

			MyFabricMod.LOGGER.info("[{}] uploading (blocking) {} ({} KB)",
					MyFabricMod.MOD_ID, name, all.length / 1024);

			long deadline = System.currentTimeMillis() + timeoutMs;
			for (int offset = 0; offset < all.length; offset += ModNetwork.CHUNK_SIZE) {
				// 用户在界面上点了取消（或死亡/退出世界）：立刻停，别把剩下几 MB 传完
				if (!burnMode) {
					MyFabricMod.LOGGER.info("[{}] upload aborted by cancel for {}",
							MyFabricMod.MOD_ID, songId);
					return false;
				}
				if (System.currentTimeMillis() > deadline) {
					MyFabricMod.LOGGER.warn("[{}] upload timeout for {}", MyFabricMod.MOD_ID, songId);
					return false;
				}
				int len = Math.min(ModNetwork.CHUNK_SIZE, all.length - offset);
				byte[] chunk = new byte[len];
				System.arraycopy(all, offset, chunk, 0, len);
				final AudioUploadPayload payload =
						new AudioUploadPayload(songId, ext, all.length, offset, chunk);
				Minecraft.getInstance().execute(() -> {
					if (ClientPlayNetworking.canSend(AudioUploadPayload.TYPE)) {
						ClientPlayNetworking.send(payload);
					}
				});
				// 上传中若已断线，直接中止（避免继续空转与异常）
				if (!ClientPlayNetworking.canSend(AudioUploadPayload.TYPE)) {
					MyFabricMod.LOGGER.warn("[{}] upload aborted: not in game", MyFabricMod.MOD_ID);
					return false;
				}
				// 让 HUD 显示上传进度（与下载共用同一套进度条）
				TITLES.putIfAbsent(songId, name);
				PROGRESS.put(songId, new int[] {offset + len, all.length});
				// 单曲内进度：转码占前 50%，上传占后 50%。
				float sent = all.length > 0 ? (float) (offset + len) / all.length : 0f;
				setTrackProgress(trackIndex, 0.5f + 0.5f * sent);
				// 上传也要更新测速，界面才能显示上传速度
				recordSentSpeed(len);
				// 给主线程喘息，同时维持约 5MB/s（16KB / 3ms）
				Thread.sleep(3);
			}
			// 等网络把最后几块刷出去
			Thread.sleep(400);
			PROGRESS.remove(songId);
			TITLES.remove(songId);
			UPLOADED.add(songId);
			markDone(songId);
			saveUploadedIndex();
			MyFabricMod.LOGGER.info("[{}] upload finished for {} ({} KB)",
					MyFabricMod.MOD_ID, songId, all.length / 1024);
			return true;
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			return false;
		} catch (Exception e) {
			MyFabricMod.LOGGER.warn("[{}] blocking upload failed for {}: {}",
					MyFabricMod.MOD_ID, songId, e.toString());
			return false;
		}
	}

	/**
	 * 注意：只删 cache 目录里的文件。HiFi List 的源文件和自己刻录生成的
	 * songs/xxx.wav 是用户自己的资产，绝不能动。
	 */
	public static void abandon(DiscData data) {
		if (data == null) {
			return;
		}
		for (DiscData.Track t : data.tracks()) {
			String id = t.id();
			DOWNLOADS.remove(id);
			PROGRESS.remove(id);
			LAST_DATA.remove(id);
			RETRY_COUNT.remove(id);
		FAILED.remove(id);
			QUEUE.remove(id);

			// 删掉未完成的 .part
			try {
				Files.deleteIfExists(cacheDir().resolve(id + ".part"));
			} catch (Exception ignored) {
			}
			// 删掉已下完的缓存文件
			for (String ext : new String[] {"wav", "flac", "mp3", "ogg", "m4a"}) {
				try {
					Files.deleteIfExists(cacheDir().resolve(id + "." + ext));
				} catch (Exception ignored) {
				}
			}
			MyFabricMod.LOGGER.info("[{}] abandoned audio {}", MyFabricMod.MOD_ID, id);
		}
	}

	// ================================================================================================

	public static void cancelAll() {
		int cancelling = DOWNLOADS.size() + QUEUE.size();
		DOWNLOADS.clear();
		QUEUE.clear();
		PROGRESS.clear();
		RETRY_COUNT.clear();
		LAST_DATA.clear();
		FAILED.clear();
		endSession();

		int deleted = 0;
		try {
			Path dir = cacheDir();
			try (var stream = java.nio.file.Files.newDirectoryStream(dir, "*.part")) {
				for (Path part : stream) {
					try {
						java.nio.file.Files.deleteIfExists(part);
						deleted++;
					} catch (Exception ignored) {
					}
				}
			}
		} catch (Exception ignored) {
		}

		MyFabricMod.LOGGER.info("[{}] cancelled {} download(s), deleted {} partial file(s)",
				MyFabricMod.MOD_ID, cancelling, deleted);
	}

	private static void recordSentSpeed(long bytes) {
		if (bytes <= 0) {
			return;
		}
		long now = System.currentTimeMillis();
		if (lastRecvTime > 0) {
			long dt = Math.max(1L, now - lastRecvTime);
			double instant = bytes * 1000.0 / dt;
			bytesPerSec = bytesPerSec <= 0 ? instant : bytesPerSec * 0.7 + instant * 0.3;
		}
		lastRecvTime = now;
	}
}