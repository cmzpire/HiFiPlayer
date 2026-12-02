package com.yourname.myfabricmod.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.core.BlockPos;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;
import com.yourname.myfabricmod.net.AudioReadyPayload;
import com.yourname.myfabricmod.net.JukeboxAudioPayload;
import com.yourname.myfabricmod.net.PlayAtPayload;

/**
 * 接收服务端的音频指令。
 *
 * 三人分工：
 *  - JukeboxAudioPayload.start  = 「准备」：只做下载，不出声
 *  - PlayAtPayload              = 「发令」：从指定毫秒处开始播（同步）
 *  - JukeboxAudioPayload.stop   = 停止
 *
 * 下载齐了之后回 AudioReadyPayload，服务端收齐所有人的就绪才发令，
 * 于是大家同一拍开始，中途进来的人也从当前位置接上。
 */
public final class JukeboxAudioReceiver {
	private JukeboxAudioReceiver() {
	}

	/** 同步进度：pos -> {ready, total} */
	private static final Map<BlockPos, int[]> SYNC_STATUS = new ConcurrentHashMap<>();

	public static int[] syncStatus(BlockPos pos) {
		return SYNC_STATUS.get(pos);
	}

	public static Map<BlockPos, int[]> allSyncStatus() {
		return SYNC_STATUS;
	}

	/** 正在等音频下载完成的唱片机：pos -> 唱片数据 */
	private static final Map<BlockPos, DiscData> PREPARING = new ConcurrentHashMap<>();

	public static void initialize() {
		net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register(
				(handler, client) -> {
					MyFabricMod.LOGGER.info("[{}] disconnected: stopping all audio", MyFabricMod.MOD_ID);
					DiscAudioPlayer.stopAll();
					PREPARING.clear();
				});

		ClientPlayNetworking.registerGlobalReceiver(
				com.yourname.myfabricmod.net.AudioStatusPayload.TYPE,
				(payload, context) -> context.client().execute(() -> AudioTransfer.onStatus(payload)));

		ClientPlayNetworking.registerGlobalReceiver(
				com.yourname.myfabricmod.net.AudioChunkPayload.TYPE,
				(payload, context) -> context.client().execute(() -> AudioTransfer.onChunk(payload)));

		// —— 准备：只下载，不出声 ——
		ClientPlayNetworking.registerGlobalReceiver(JukeboxAudioPayload.TYPE, (payload, context) -> {
			context.client().execute(() -> {
				if (!payload.playing()) {
					MyFabricMod.LOGGER.info("[{}] recv stop at {}", MyFabricMod.MOD_ID, payload.pos());
					PREPARING.remove(payload.pos());
					rebuildSession();   // 唱片停了：按剩下的准备项重算分母
					DiscAudioPlayer.stop(payload.pos());
					return;
				}
				MyFabricMod.LOGGER.info("[{}] prepare '{}' ({} tracks) at {}",
						MyFabricMod.MOD_ID, payload.data().displayName(),
						payload.data().size(), payload.pos());
				// 只累加这张唱片自己的字节数。
				// 注意：服务端每 20 tick 会重播一次播放通知（AudioBroadcast.tickRebroadcast），
				// 同一台唱片机会反复触发 prepare。如果每次都 extend，分母会越加越大
				// （10 首的歌会显示成 20 首、30 首…），所以只在「这台唱片机原来不在准备列表里」
				// 或者「换了唱片」时才计入。
				DiscData previous = PREPARING.put(payload.pos(), payload.data());
				boolean freshMachine = previous == null;
				boolean discChanged = previous != null && !previous.equals(payload.data());

				// 诊断：能看到到底有几台唱片机在准备、分母是多少
				MyFabricMod.LOGGER.info(
						"[{}] prepare at {} : {} tracks, fresh={}, changed={} | "
								+ "PREPARING has {} pos, {} tracks total",
						MyFabricMod.MOD_ID, payload.pos(), payload.data().size(),
						freshMachine, discChanged, PREPARING.size(), preparingTrackCount());

				rebuildSession();
				DiscAudioPlayer.prefetch(payload.data());
			});
		});

		// —— 发令：从指定位置开始播 ——
		ClientPlayNetworking.registerGlobalReceiver(
				com.yourname.myfabricmod.net.SyncStatusPayload.TYPE, (payload, context) ->
						context.client().execute(() -> {
							SYNC_STATUS.put(payload.pos(), new int[] {
									payload.ready(), payload.total()});
						}));

		ClientPlayNetworking.registerGlobalReceiver(PlayAtPayload.TYPE, (payload, context) -> {
			context.client().execute(() -> {
				PREPARING.remove(payload.pos());
				SYNC_STATUS.remove(payload.pos());
				MyFabricMod.LOGGER.info("[{}] play at {} +{}ms",
						MyFabricMod.MOD_ID, payload.pos(), payload.elapsedMs());
				DiscAudioPlayer.play(payload.pos(), payload.data(), payload.elapsedMs());
			});
		});
	}

	/**
	 * 本轮需要下载的总曲目数（= 所有等待中唱片机的曲目数之和）。
	 * 这个是**固定值**：不会因为某首下完而减少，HUD 用它当分母才不会被"
	 * 越下越少"。
	 */
	/** 当前正在等待下载的唱片机位置（取消时用来逐个通知服务端） */
	public static java.util.List<net.minecraft.core.BlockPos> preparingPositions() {
		return java.util.List.copyOf(PREPARING.keySet());
	}

	/** 清空等待列表（取消下载后调用） */
	public static void clearPreparing() {
		PREPARING.clear();
		SYNC_STATUS.clear();
	}

	/**
	 * 按「当前所有准备中的唱片」重建会话分母。
	 *
	 * <p>以前是在 prepare 时**累加**，只要有残留（旧唱片没清干净、通知重播时
	 * 判断失误）分母就会越撑越大 —— 5 首歌显示成 10 首、15 首。
	 *
	 * <p>现在每次都按 {@code PREPARING} 的真实内容重算，分母永远等于
	 * 「正在下载的全部曲目数」。已下载字节不清空，界面不会跳回 0%。
	 */
	private static void rebuildSession() {
		if (PREPARING.isEmpty()) {
			AudioTransfer.endSession();
			return;
		}
		long totalBytes = 0;
		int tracks = 0;
		for (DiscData d : PREPARING.values()) {
			for (DiscData.Track t : d.tracks()) {
				totalBytes += Math.max(0, t.bytes());
				tracks++;
			}
		}
		if (totalBytes > 0) {
			AudioTransfer.setSessionTotals(totalBytes, tracks);
		} else {
			AudioTransfer.setSessionTotals(0, tracks);
		}
	}

	public static int preparingTrackCount() {
		int n = 0;
		for (DiscData d : PREPARING.values()) {
			n += d.tracks().size();
		}
		return n;
	}

	/** 每 tick：检查等待中的唱片机，音频齐了就向服务端报 ready */
	public static void tick() {
		if (PREPARING.isEmpty()) {
			return;
		}
		for (Map.Entry<BlockPos, DiscData> e : Map.copyOf(PREPARING).entrySet()) {
			if (allLocal(e.getValue())) {
				PREPARING.remove(e.getKey());
				MyFabricMod.LOGGER.info("[{}] audio ready for {}, reporting to server",
						MyFabricMod.MOD_ID, e.getKey());
				ClientPlayNetworking.send(new AudioReadyPayload(e.getKey()));
			}
		}
	}

	private static boolean allLocal(DiscData data) {
		for (DiscData.Track t : data.tracks()) {
			Path p = MusicLibrary.findById(t.id());
			if (p == null || !Files.isRegularFile(p)) {
				return false;
			}
		}
		return true;
	}
}