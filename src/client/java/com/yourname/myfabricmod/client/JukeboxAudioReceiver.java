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

public final class JukeboxAudioReceiver {
	private JukeboxAudioReceiver() {
	}

	private static final Map<BlockPos, int[]> SYNC_STATUS = new ConcurrentHashMap<>();

	public static int[] syncStatus(BlockPos pos) {
		return SYNC_STATUS.get(pos);
	}

	public static Map<BlockPos, int[]> allSyncStatus() {
		return SYNC_STATUS;
	}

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
	 * 这个是**固定值**：不会因为某首下完而减少，HUD 用它当分母才不会被"
	 */
	public static java.util.List<net.minecraft.core.BlockPos> preparingPositions() {
		return java.util.List.copyOf(PREPARING.keySet());
	}

	public static void clearPreparing() {
		PREPARING.clear();
		SYNC_STATUS.clear();
	}

	/**
	 * <p>现在每次都按 {@code PREPARING} 的真实内容重算，分母永远等于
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