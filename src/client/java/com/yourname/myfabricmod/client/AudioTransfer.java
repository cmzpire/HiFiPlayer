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

/**
 * 客户端侧的音频传输：把本地歌曲上传到服务端，或从服务端下载缺失的歌曲并缓存。
 *
 * 缓存目录：<gameDir>/HiFi Downloads/cache/<songId>.<ext>
 * 播放时先找 HiFi List（自己的歌），再找缓存（别人上传的歌）。
 */
public final class AudioTransfer {
	private AudioTransfer() {
	}

	/** 上传节流：每块之间等待的毫秒数（32KB/20ms ≈ 1.6MB/s） */
	private static final int UPLOAD_DELAY_MS = 20;

	/**
	 * 本轮传输的**固定总曲目数**（刻录时=选中曲目数，播放前=唱片曲目数）。
	 * HUD 用它当分母，才不会因为某首歌完成而让分母变小。
	 */
	private static volatile int sessionTotal = 0;
	/** 本轮已完成的曲目数（只增不减） */
	private static final java.util.Set<String> SESSION_DONE =
			java.util.concurrent.ConcurrentHashMap.newKeySet();

	/**
	 * true = 当前是刻录会话。
	 *
	 * <p>用独立标记而不是 {@code DiscBurner.isBurning()} 判断：后者在
	 * {@code burnAsync} 里是先置 true 再起线程，如果拿它当拦截条件，
	 * 刻录自己的 {@code beginSession} 也会被拦掉，分母永远是 0。
	 */
	private static volatile boolean burnMode = false;

	/** 当前是不是刻录会话（播放/下载流程据此避免干扰刻录进度） */
	public static boolean isBurnMode() {
		return burnMode;
	}

	/** 开始一次刻录会话（只有 DiscBurner 调，不会被播放流程干扰） */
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
		// 播放相关的代码（JukeboxAudioReceiver 的 prepare）会调这个，
		// 一旦它把 sessionTotal 改成别的值，刻录界面的百分比就会乱跳。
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
	//  字节级进度（下载时按字节算百分比，比按曲目数精确）
	// ================================================================================================

	/** true = 用字节算进度；false = 用曲目数算（刻录转码时） */
	private static volatile boolean byteMode = false;
	private static volatile long totalBytes = 0;
	private static volatile long doneBytes = 0;

	private static volatile double bytesPerSec = 0;

	/**
	 * 开始一次「按字节统计」的会话（下载准备阶段调用）。
	 *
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

	/** 上一次收到数据的时间，用于算瞬时速度 */
	private static long lastRecvTime = 0;

	/**
	 * 直接设定会话总量（**不重置已下载字节**）。
	 *
	 * <p>用于「多张唱片同时准备」的场景：每来一张唱片就按当前所有准备中的唱片
	 * 重算一遍分母，而不是累加。累加会在有残留时把分母越撑越大
	 * （5 首的歌显示成 10 首、15 首）。
	 *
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
	 * 在已有会话基础上**追加**一批曲目（多张唱片同时准备时用）。
	 *
	 * <p>如果直接调 {@link #beginByteSession}，会把 {@code doneBytes} 清零，
	 * 界面上的进度条就会从 100% 跳回 0%。多唱片场景要用这个：只扩大分母，不碰分子。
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
	//  刻录进度：当前曲目的子进度（让百分比能到 32.1% 这种精度）
	// ================================================================================================

	/** 当前正在处理的曲目序号（0 起，刻录会话用） */
	private static volatile int trackIndex = 0;
	/** 当前曲目自己的进度 0~1（转码 + 上传） */
	private static volatile float trackProgress = 0f;

	/**
	 * 更新「当前曲目」的进度。
	 *
	 * <p>只按曲目数算的话，10 首歌的进度只会是 0%、10%、20%……跳变很粗。
	 * 这里加上单首内部的子进度，界面就能显示 32.1%、57.6% 这种值：
	 * <pre>
	 *   总进度 = (已完成曲目数 + 当前曲目子进度) / 总曲目数
	 * </pre>
	 *
	 * @param index    当前第几首（0 起）
	 * @param progress 这首自己的进度 0~1
	 */
	public static void setTrackProgress(int index, float progress) {
		trackIndex = Math.max(0, index);
		trackProgress = Math.max(0f, Math.min(1f, progress));
	}

	/** 重置子进度（会话开始/结束时调用） */
	private static void resetTrackProgress() {
		trackIndex = 0;
		trackProgress = 0f;
	}

	/**
	 * 收数据时调用：累计进度 + 更新速度估计。
	 *
	 * <p>速度用<b>指数平滑</b>而不是"满 1 秒统计一次"：
	 * 后者在下载很快（整首歌 1 秒内下完）时根本来不及更新，
	 * 界面上就永远看不到速度。
	 */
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

	/** 进度百分比 0~100（显示方决定保留几位小数） */
	public static float progressPercentFloat() {
		if (byteMode && totalBytes > 0) {
			return Math.min(100f, doneBytes * 100f / totalBytes);
		}
		if (sessionTotal > 0) {
			// 分子用 trackIndex（当前第几首 = 已完成的曲目数）而不是 SESSION_DONE.size()。
			//
			// 为什么：SESSION_DONE 只在 markDone() 里增加，而 markDone 只在
			// uploadBlocking() 末尾调用。单人模式跳过上传 → 永远不调 → 集合恒为空
			// → 每首开始时 done 又变回 0，界面就一直在 0% ↔ 10% 之间跳。
			//
			// trackIndex 由 setTrackProgress(i, ...) 写入，就是当前曲目的下标，
			// 天然等于「已经做完几首」，不依赖任何上传流程。
			float done = trackIndex + trackProgress;
			return Math.min(100f, done * 100f / sessionTotal);
		}
		return 0f;
	}

	/** 当前传输速度（字节/秒） */
	public static double bytesPerSecond() {
		return bytesPerSec;
	}

	/** 服务端确认没有这首歌的音频（刻录者没上传成功） */
	public static boolean isFailed(String songId) {
		return songId != null && FAILED.contains(songId);
	}

	/** 当前是否有进行中的上传/下载（HUD 据此决定显不显示） */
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

	/** 同时进行的下载上限；其余排队，降低多文件并发造成的内存/磁盘压力 */
	private static final int MAX_CONCURRENT = 3;

	/** 等待下载的队列（先进先出） */
	private static final java.util.Deque<String> QUEUE = new java.util.concurrent.ConcurrentLinkedDeque<>();

	/** 已上传过的歌曲 id（避免重复传输几十 MB）；启动时从磁盘恢复 */
	private static final Set<String> UPLOADED = ConcurrentHashMap.newKeySet();

	/** 上传记录文件：一行一个 songId */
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

	/** 进行中的下载：songId -> 会话 */
	private static final Map<String, Download> DOWNLOADS = new ConcurrentHashMap<>();

	/** 下载进度快照，供 HUD 绘制：songId -> {received, total} */
	private static final Map<String, int[]> PROGRESS = new ConcurrentHashMap<>();

	/** 每首歌的重试次数 */
	private static final Map<String, Integer> RETRY_COUNT = new ConcurrentHashMap<>();
	/** 服务端明确说「没有这首歌」的曲目；避免反复重试，也让等待方立刻放弃 */
	private static final java.util.Set<String> FAILED = ConcurrentHashMap.newKeySet();

	/** 每首歌最后一次收到数据块的时间（用于检测传输停滞） */
	private static final Map<String, Long> LAST_DATA = new ConcurrentHashMap<>();

	/** 停滞多久后重试（毫秒）。太短会把「服务端排队中」误判为卡死 */
	private static final long STALL_RETRY_MS = 15_000L;

	/** 每 tick 调一次：发现下载停滞就重新请求，避免永久卡在某个百分比 */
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
				// 看起来就像「下载列表抖动」。保留条目，进度会随续传继续刷新。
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

	/** 每首曲目的显示名，供 HUD 显示 */
	private static final Map<String, String> TITLES = new ConcurrentHashMap<>();

	/** HUD 用：当前下载中的条目（songId -> {received, total, title}） */
	public static Map<String, int[]> progressSnapshot() {
		return PROGRESS;
	}

	public static String titleOf(String songId) {
		return TITLES.getOrDefault(songId, songId);
	}

	/** 给某首歌登记显示名（播放请求时调用） */
	public static void rememberTitle(String songId, String title) {
		if (songId != null && title != null) {
			TITLES.put(songId, title);
		}
	}

	/**
	 * 从服务端下载的音频缓存目录：<游戏目录>/HiFi Downloads/cache
	 *
	 * <p>统一放在 HiFi Downloads 下面，玩家一眼能找到 mod 生成的所有文件：
	 * <pre>
	 *   HiFi Downloads/
	 *   ├── &lt;hash&gt;.ogg       刻录时本地转码的成品
	 *   └── cache/           多人模式从服务端下载的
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

	/** 在缓存里找这首歌 */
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

	/** 已下载但未完成的字节数（断点续传用） */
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

	/** 向服务端请求一首本地没有的歌 */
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

	/** 有空位就从队列里取下一首开始下载 */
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

	/** 排队中还有多少首 */
	public static int queuedCount() {
		return QUEUE.size();
	}

	/** 服务端回复音频状态 */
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

	/** 服务端下发一个数据块 */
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

	/** 单曲下载会话 */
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

		/**
		 * 按 offset 随机写入，而不是顺序 append。
		 * 这样断点续传（从中间继续）和乱序到达的块都不会把文件写坏。
		 */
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
	 * 同步上传（阻塞到全部发完）。
	 *
	 * 为什么必须有它：刻录时若用后台线程上传，玩家刻完立刻退出游戏，
	 * 线程被 JVM 杀掉 -> 服务端只留下 .part 残缺文件 -> 别人永远下不到。
	 * 所以刻录流程改为「先传完音频，再生成唱片」，保证拿到唱片的人一定能听到。
	 *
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
				// 这样刻录 10 首歌时界面能显示 32.1%、57.6% 这种细粒度百分比。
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
	 * 放弃一张唱片的所有音频：停止下载、清掉进度、删除**从服务端下载来**的缓存。
	 *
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
	//  取消全部下载
	// ================================================================================================

	/**
	 * 取消所有进行中的下载：清状态、删未完成的 .part、清进度条。
	 *
	 * <p>已经下完并落盘的完整文件<b>不动</b>——那是别处可以复用的缓存。
	 * 只有 .part（半截文件）会被删除。
	 */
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

	/** 上传时也更新测速（复用下载那套指数平滑，界面显示的是同一份 bytesPerSec） */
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