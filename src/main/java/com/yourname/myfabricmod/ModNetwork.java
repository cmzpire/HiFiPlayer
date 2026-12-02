package com.yourname.myfabricmod;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import com.yourname.myfabricmod.net.AudioCancelPayload;
import com.yourname.myfabricmod.net.AudioChunkPayload;
import com.yourname.myfabricmod.net.AudioRequestPayload;
import com.yourname.myfabricmod.net.AudioStatusPayload;
import com.yourname.myfabricmod.net.AudioUploadPayload;
import com.yourname.myfabricmod.net.BurnDiscPayload;
import com.yourname.myfabricmod.net.JukeboxAudioPayload;

/**
 * 网络注册 + 服务端刻录 / 音频仓库逻辑。
 *
 * 音频共享链路（方案 A）：
 *   刻录时客户端把源文件分块上传 -> 服务端 AudioStorage 落盘到 <world>/hifiplayer/audio/
 *   其他玩家播放时本地没有 -> 发 AudioRequestPayload -> 服务端分块下发 -> 客户端缓存
 *   这样没有原曲文件的玩家也能听到，且服务端保有副本。
 */
public final class ModNetwork {
	private ModNetwork() {
	}

	/** 每个数据块的字节数（32KB，远低于包上限，兼顾吞吐） */
	public static final int CHUNK_SIZE = 16 * 1024;

	/**
	 * 每 tick 最多向单个玩家推送的块数（6×96KB≈576KB/tick≈11.5MB/s）。
	 * 提高吞吐以缩短首次播放的等待；客户端有 15 秒停滞判定兜底。
	 */
	private static final int CHUNKS_PER_TICK = 16;

	/**
	 * 待下发的音频块：玩家 UUID → (歌曲 id → 分块队列)。
	 *
	 * <p><b>为什么按歌分组</b>：以前是一个大 FIFO 队列，一首 4.7 MB 的歌
	 * 一次性压入 294 块。同时下多首歌时，后请求的歌要等前面的全部发完
	 * （8 首 ≈ 2352 块 ≈ 2 分钟才轮到第 9 首）。
	 *
	 * <p>现在按歌分开存，发送时<b>轮转</b>：每首歌轮流各发一块，
	 * 后面加入的歌也能立刻开始拿到数据，播放器不会干等。
	 */
	private static final Map<UUID, LinkedHashMap<String, Deque<AudioChunkPayload>>> PENDING =
			new ConcurrentHashMap<>();

	/** 补发计数（每 20 tick 一次） */
	private static int REBROADCAST_TICK = 0;

	/** 玩家上次位置：移动中暂停音频传输，优先保证移动同步 */
	private static final Map<UUID, net.minecraft.world.phys.Vec3> LAST_POS =
			new ConcurrentHashMap<>();

	/** 每个玩家当前发送节奏（块/tick），随积压情况伸缩 */
	private static final Map<UUID, Integer> SEND_RATE = new ConcurrentHashMap<>();
	/**
	 * 每 tick 最多发几块（每块 16 KB）。
	 *
	 * 4 块/tick = 4 × 16 KB × 20 = 1.25 MB/s。
	 * 这个值刻意压在「隧道带宽的 30% 以内」：常见的 4~5 MB/s FRP 隧道，
	 * 30% 约 1.2~1.5 MB/s，正好落在这个区间。
	 * 音频传输不该跟游戏本身抢带宽，宁可多花点时间下完，也不能让玩家卡。
	 */
	/** 诊断日志计数器 */
	/** 每个玩家的延迟基线，用于「相对增量」判断拥塞 */
	private static final Map<UUID, Integer> PING_BASELINE = new ConcurrentHashMap<>();

	private static int DEBUG_TICK = 0;

	private static final int RATE_MAX = 4;
	private static final int RATE_MIN = 1;

	/**
	 * 队列积压的上下阈值（单位：块，每块 16KB）。
	 *
	 * <p><b>注意：积压高不代表网络拥堵。</b>
	 * 一首 4.7 MB 的歌会一次性入队约 294 块，初始 backlog 天然就很高；
	 * 只要它正常下降，说明隧道在稳定消化。
	 *
	 * <p>以前的阈值是 HIGH=96 / LOW=24，导致 294 块的队列一上来就被判成"拥堵"降速，
	 * 之后要等到 backlog&lt;24 才提速 —— 而实际上永远降不到那么低（发得比收得慢，
	 * 队列会稳定在某个中间值），于是永远卡在 1 块/tick（320 KB/s）。
	 *
	 * <p>现在改成"只有积压特别夸张才降速"，并且提到 512/128：
	 * <ul>
	 *   <li>&gt;512 块（8 MB 排队）→ 确实有点多，减半</li>
	 *   <li>&lt;128 块（2 MB 排队）→ 消化得差不多了，提速</li>
	 * </ul>
	 * 真正的拥塞信号交给 ping 判断（见下方）。
	 */
	private static final int BACKLOG_HIGH = 512;
	private static final int BACKLOG_LOW = 128;

	public static void initialize() {
		// ---- 网络包注册 ----
		PayloadTypeRegistry.playC2S().register(AudioCancelPayload.TYPE, AudioCancelPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(BurnDiscPayload.TYPE, BurnDiscPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AudioUploadPayload.TYPE, AudioUploadPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(AudioRequestPayload.TYPE, AudioRequestPayload.CODEC);
		PayloadTypeRegistry.playC2S().register(
				com.yourname.myfabricmod.net.AudioReadyPayload.TYPE,
				com.yourname.myfabricmod.net.AudioReadyPayload.CODEC);

		PayloadTypeRegistry.playS2C().register(JukeboxAudioPayload.TYPE, JukeboxAudioPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(AudioChunkPayload.TYPE, AudioChunkPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(AudioStatusPayload.TYPE, AudioStatusPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(
				com.yourname.myfabricmod.net.PlayAtPayload.TYPE,
				com.yourname.myfabricmod.net.PlayAtPayload.CODEC);
		PayloadTypeRegistry.playS2C().register(
				com.yourname.myfabricmod.net.SyncStatusPayload.TYPE,
				com.yourname.myfabricmod.net.SyncStatusPayload.CODEC);

		ServerPlayNetworking.registerGlobalReceiver(AudioCancelPayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			// 取消：把这个玩家从同步等待集合里移除，别人不用陪他等
			context.server().execute(() ->
					JukeboxSyncGate.playerCancel(context.server(), player, payload.pos()));
		});

		ServerPlayNetworking.registerGlobalReceiver(BurnDiscPayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			context.server().execute(() -> handleBurn(player, payload));
		});

		ServerPlayNetworking.registerGlobalReceiver(AudioUploadPayload.TYPE, (payload, context) -> {
			var server = context.server();
			server.execute(() -> AudioStorage.writeChunk(server, payload.songId(), payload.ext(),
					payload.total(), payload.offset(), payload.data()));
		});

		ServerPlayNetworking.registerGlobalReceiver(
				com.yourname.myfabricmod.net.AudioReadyPayload.TYPE, (payload, context) -> {
					ServerPlayer player = context.player();
					context.server().execute(() -> JukeboxSyncGate.ready(player, payload.pos()));
				});

		ServerPlayNetworking.registerGlobalReceiver(AudioRequestPayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			context.server().execute(() -> handleRequest(context.server(), player,
					payload.songId(), payload.resumeOffset()));
		});

		// 节流下发：每 tick 给每个玩家发少量块，避免一次性刷包把连接冲垮
		// 玩家下线时清掉补发记录
		net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT.register(
				(handler, server) -> {
					AudioBroadcast.forget(handler.getPlayer().getUUID());
					JukeboxSyncGate.playerLeft(handler.getPlayer().getUUID());
				});

		ServerTickEvents.END_SERVER_TICK.register(server -> {
			// 每 20 tick 检查一次：玩家中途进服/走进范围时补发正在播放的唱片
			// 每 20 tick 推进一次同步发令枪（补发 start + PlayAt），
			// 不要每 tick 都发，否则会重复刷包。
			if (++REBROADCAST_TICK % 20 == 0) {
				AudioBroadcast.tickRebroadcast(server);
				JukeboxSyncGate.tick(server);
			}
			if (PENDING.isEmpty()) {
				return;
			}
			for (Map.Entry<UUID, LinkedHashMap<String, Deque<AudioChunkPayload>>> entry
					: List.copyOf(PENDING.entrySet())) {
				ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
				LinkedHashMap<String, Deque<AudioChunkPayload>> songs = entry.getValue();
				if (player == null) {
					PENDING.remove(entry.getKey());
					continue;
				}
				int backlog = 0;
				for (Deque<AudioChunkPayload> q : songs.values()) {
					backlog += q.size();
				}
				// ---- 自适应节奏：只让 ping 决定，不再看队列长度 ----
				//
				// 为什么去掉 backlog 判断：backlog 反映的是「还有多少块没发」，
				// 它天然就等于「剩余数据量 ÷ 16KB」。下一张 8 首歌的唱片就有 2352 块，
				// 无论网络多快 backlog 都很高；用绝对值阈值判断只会把速率一路衰减到最低档
				// （4→2→1，然后卡在 1 块/tick = 320 KB/s）。
				//
				// 真正的拥塞信号是 ping（队列排队 → RTT 上升），见下面 ②。
				int rate = RATE_MAX;

				// ② 玩家延迟：用「相对基线涨了多少」判断，而不是绝对值。
				//
				// 为什么不能用绝对值：不同玩家的 RTT 基线差很远——
				// 局域网 5ms、FRP 隧道 42ms、跨国 VPN 280ms、卫星 600ms。
				// 写死 "ping > 400 就算拥塞" 会让卫星用户永远触发不了，
				// 又让局域网用户被轻微波动误判。
				//
				// 改成看增量：基线缓慢跟踪（0.95 旧 + 0.05 新），
				// 涨了 300ms 以上才算严重拥塞。
				int ping;
				try {
					ping = player.connection.latency();
				} catch (Throwable t) {
					ping = 0;
				}
				if (ping > 0) {
					Integer prev = PING_BASELINE.get(entry.getKey());
					if (prev == null) {
						PING_BASELINE.put(entry.getKey(), ping);
					} else {
						PING_BASELINE.put(entry.getKey(),
								(int) (prev * 0.95 + ping * 0.05));
					}
					int baseline = PING_BASELINE.getOrDefault(entry.getKey(), ping);
					int delta = ping - baseline;

					if (delta > 300) {
						rate = 1;                          // 严重排队：几乎停手
					} else if (delta > 150) {
						rate = Math.min(rate, 2);          // 明显排队
					} else if (delta > 60) {
						rate = Math.min(rate, RATE_MAX);   // 略有压力
					}
				}
				SEND_RATE.put(entry.getKey(), rate);

				// ---- 玩家在移动就暂停传输 ----
				// MC 只有一条 TCP，跑动时的移动包必须优先，否则服务器判定超时踢人。
				net.minecraft.world.phys.Vec3 pNow = player.position();
				net.minecraft.world.phys.Vec3 pLast = LAST_POS.put(entry.getKey(), pNow);
				if (pLast != null && pLast.distanceToSqr(pNow) > 0.0025) {
					continue;
				}

				// ---- 轮转发送：每首歌轮流各发一块 ----
				// 这样后加入的歌也能马上开始拿到数据，不会被前面整张专辑堵死。
				int sent = 0;
				boolean progressed = true;
				while (sent < rate && progressed) {
					progressed = false;
					for (Deque<AudioChunkPayload> q : songs.values()) {
						if (sent >= rate) {
							break;
						}
						if (q.isEmpty()) {
							continue;
						}
						AudioChunkPayload chunk = q.peek();
						try {
							ServerPlayNetworking.send(player, chunk);
							q.poll();
							sent++;
							progressed = true;
						} catch (Exception e) {
							// 发送失败：这块留在队里，下一 tick 再试
							MyFabricMod.LOGGER.warn("[{}] chunk send failed ({} KB offset {}): {}",
									MyFabricMod.MOD_ID, chunk.data().length,
									chunk.offset(), e.toString());
							progressed = false;
							break;
						}
					}
				}

				// 清掉已经发完的歌，全部空了就把这个玩家移除
				songs.entrySet().removeIf(e -> e.getValue().isEmpty());
				if (songs.isEmpty()) {
					PENDING.remove(entry.getKey());
				}

				// 诊断：每 2 秒打一次当前速率 / ping / 积压，便于判断瓶颈在哪
				if (++DEBUG_TICK >= 40) {
					DEBUG_TICK = 0;
					MyFabricMod.LOGGER.info(
							"[{}] transfer {}: rate={} 块/tick (~{} KB/s), ping={}ms (base {}), "
									+ "songs={}, backlog={}",
							MyFabricMod.MOD_ID, player.getName().getString(), rate,
							rate * CHUNK_SIZE * 20 / 1024, ping,
							PING_BASELINE.getOrDefault(entry.getKey(), 0),
							songs.size(), backlog);
				}
			}
		});
	}

	/** 客户端请求一首歌的音频：有就排队下发，没有就告知 missing */
	private static void handleRequest(net.minecraft.server.MinecraftServer server,
			ServerPlayer player, String songId, int resumeOffset) {
		Path file = AudioStorage.finalPath(server, songId);
		if (file == null || !Files.isRegularFile(file)) {
			ServerPlayNetworking.send(player, new AudioStatusPayload(songId, false, 0));
			return;
		}

		byte[] all;
		try {
			all = Files.readAllBytes(file);
		} catch (Exception e) {
			ServerPlayNetworking.send(player, new AudioStatusPayload(songId, false, 0));
			return;
		}

		String ext = file.getFileName().toString();
		int dot = ext.lastIndexOf('.');
		ext = dot >= 0 ? ext.substring(dot + 1) : "bin";

		ServerPlayNetworking.send(player, new AudioStatusPayload(songId, true, all.length));

		// 断点续传：从客户端已有字节处继续
		int start = Math.max(0, Math.min(resumeOffset, all.length));

		Deque<AudioChunkPayload> queue = PENDING
				.computeIfAbsent(player.getUUID(), k -> new LinkedHashMap<>())
				.computeIfAbsent(songId, k -> new ArrayDeque<>());
		for (int offset = start; offset < all.length; offset += CHUNK_SIZE) {
			int len = Math.min(CHUNK_SIZE, all.length - offset);
			byte[] chunk = new byte[len];
			System.arraycopy(all, offset, chunk, 0, len);
			queue.add(new AudioChunkPayload(songId, ext, all.length, offset, chunk));
		}
		MyFabricMod.LOGGER.info("[{}] queueing {} KB from offset {} ({} chunks) for {}",
				MyFabricMod.MOD_ID, (all.length - start) / 1024, start,
				(all.length - start + CHUNK_SIZE - 1) / CHUNK_SIZE, player.getName().getString());
	}

	private static void handleBurn(ServerPlayer player, BurnDiscPayload payload) {
		ItemStack held = player.getMainHandItem();

		if (!held.is(ModItems.BLANK_DISC)) {
			player.sendSystemMessage(Component.translatable(
					"text.hifiplayer.burn_failed", "no blank disc in hand"));
			return;
		}

		List<DiscData.Track> tracks = payload.tracks();
		if (tracks == null || tracks.isEmpty()) {
			player.sendSystemMessage(Component.translatable(
					"text.hifiplayer.burn_failed", "no track selected"));
			return;
		}
		if (tracks.size() > DiscData.MAX_TRACKS) {
			player.sendSystemMessage(Component.translatable(
					"text.hifiplayer.burn_failed", "too many tracks (max " + DiscData.MAX_TRACKS + ")"));
			return;
		}
		for (DiscData.Track t : tracks) {
			if (t.id() == null || t.id().isBlank() || t.id().length() > 64) {
				player.sendSystemMessage(Component.translatable(
						"text.hifiplayer.burn_failed", "bad track id"));
				return;
			}
		}

		ItemStack disc = ModItems.makeCustomDisc(tracks);
		if (disc.isEmpty()) {
			player.sendSystemMessage(Component.literal(
					"§c[HiFi] disc generation failed: custom_disc item is not registered on this side"));
			return;
		}

		held.shrink(1);
		if (held.isEmpty()) {
			player.setItemInHand(player.getUsedItemHand(), disc);
		} else if (!player.getInventory().add(disc)) {
			player.drop(disc, false);
		}

		// 直接报曲目数，不依赖 getHoverName()。
		// 之前用 HoverName，一旦 CUSTOM_NAME 没同步到客户端就会显示成「空气」。
		player.sendSystemMessage(Component.literal(
				"§a刻制成功：已录制好 " + tracks.size() + " 首歌"));
		MyFabricMod.LOGGER.info("[{}] {} burned disc '{}' with {} tracks",
				MyFabricMod.MOD_ID, player.getName().getString(),
				new DiscData(List.copyOf(tracks)).displayName(), tracks.size());
	}
}