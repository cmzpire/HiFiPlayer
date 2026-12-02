package com.yourname.myfabricmod;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import com.yourname.myfabricmod.net.JukeboxAudioPayload;
import com.yourname.myfabricmod.net.PlayAtPayload;

/**
 * 多人同步播放的「发令枪」。
 *
 * 问题：以前服务端一触发播放就广播，各客户端各自开始，谁先下载完谁先响，
 * 于是两个人听到的进度差好几秒。
 *
 * 现在流程：
 *   1) 唱片机开始播放 -> 服务端建一个 Session，记录范围内所有玩家为「待就绪」
 *   2) 广播 JukeboxAudioPayload.start —— 客户端只做**预下载**，先不出声
 *   3) 每个客户端音频齐了 -> 发 AudioReadyPayload
 *   4) 所有待就绪玩家都就绪（或超时兜底）-> 记下开始时刻，广播 PlayAtPayload(elapsed=0)
 *   5) 客户端收到 PlayAtPayload 才真正出声，于是所有人同一拍
 *   6) 中途有人进范围/退出重进 -> 发 PlayAtPayload(当前已播毫秒数)，他从大家的位置接上
 */
public final class JukeboxSyncGate {
	private JukeboxSyncGate() {
	}

	/**
	 * 等待所有玩家就绪的最长时间。
	 * 必须足够长：一首 20MB 的曲子按 2.6MB/s 也要 8 秒，
	 * 加上多首排队，12 秒会被误判成「超时」而强行开始，于是就出现
	 * 「别人还没下载完这边就响了」。给到 90 秒基本只在天塌时才触发。
	 */
	private static final long READY_TIMEOUT_MS = 90_000L;

	private static final Map<BlockPos, Session> SESSIONS = new ConcurrentHashMap<>();

	private static final class Session {
		final BlockPos pos;
		final DiscData data;
		final ServerLevel level;
		final Set<UUID> awaiting = ConcurrentHashMap.newKeySet();
		/** 初始需要等待的总人数，用于广播进度 */
		int totalPlayers = 0;
		volatile long startTime = -1L;
		volatile long createdAt = System.currentTimeMillis();
		/** 上次广播 PlayAt 的时刻，用于限频 */
		volatile long lastBroadcast = 0L;
		/** 是否已经提示过「等太久了」（只提示一次，避免刷日志） */
		volatile boolean warnedSlow = false;

		Session(BlockPos pos, DiscData data, ServerLevel level) {
			this.pos = pos;
			this.data = data;
			this.level = level;
		}

		int elapsedMs() {
			return startTime < 0 ? 0 : (int) Math.min(Integer.MAX_VALUE,
					System.currentTimeMillis() - startTime);
		}

		boolean started() {
			return startTime >= 0;
		}
	}

	/** 唱片机开始播放：建立会话，广播「准备」（客户端开始下载） */
	public static void begin(ServerLevel level, BlockPos pos, DiscData data) {
		BlockPos key = pos.immutable();
		Session s = new Session(key, data, level);

		List<ServerPlayer> around = new ArrayList<>(
				PlayerLookup.around(level, Vec3.atCenterOf(key), AudioBroadcast.RANGE));
		for (ServerPlayer p : around) {
			s.awaiting.add(p.getUUID());
		}
		s.totalPlayers = around.size();
		SESSIONS.put(key, s);

		JukeboxAudioPayload prepare = JukeboxAudioPayload.start(key, data);
		for (ServerPlayer p : around) {
			ServerPlayNetworking.send(p, prepare);
		}

		MyFabricMod.LOGGER.info("[{}] sync: {} players must ready before playing at {}",
				MyFabricMod.MOD_ID, s.awaiting.size(), key);

		broadcastStatus(s);
		if (s.awaiting.isEmpty()) {
			startNow(s);
		}
	}

	/** 把「已就绪 / 总数」广播给范围内玩家，供 HUD 显示「还在等 N 人下载」 */
	private static void broadcastStatus(Session s) {
		int total = s.totalPlayers;
		int ready = total - s.awaiting.size();
		net.minecraft.world.phys.Vec3 center = Vec3.atCenterOf(s.pos);
		for (ServerPlayer p : PlayerLookup.around(s.level, center, AudioBroadcast.RANGE)) {
			ServerPlayNetworking.send(p, new com.yourname.myfabricmod.net.SyncStatusPayload(
					s.pos, ready, total));
		}
	}

	/** 客户端报告音频就绪 */
	public static void ready(ServerPlayer player, BlockPos pos) {
		Session s = SESSIONS.get(pos.immutable());
		if (s == null) {
			// 会话已经结束（唱片停了），无需处理
			return;
		}
		if (s.started()) {
			// 已经在播了：直接给他当前位置，让他接上
			sendPlayAt(player, s);
			return;
		}
		s.awaiting.remove(player.getUUID());
		broadcastStatus(s);
		if (s.awaiting.isEmpty()) {
			startNow(s);
		}
	}

	private static void startNow(Session s) {
		s.startTime = System.currentTimeMillis();
		MyFabricMod.LOGGER.info("[{}] sync: starting at {} for all ready players",
				MyFabricMod.MOD_ID, s.pos);
		for (ServerPlayer p : PlayerLookup.around(s.level, Vec3.atCenterOf(s.pos),
				AudioBroadcast.RANGE)) {
			sendPlayAt(p, s);
		}
	}

	private static void sendPlayAt(ServerPlayer player, Session s) {
		ServerPlayNetworking.send(player, new PlayAtPayload(s.pos, s.data, s.elapsedMs()));
	}

	/**
	 * 玩家离开（断开/切换维度）：从所有等待名单里移除。
	 *
	 * 不做这一步的话，掉线的玩家会一直被当成「还没下载完」，
	 * 于是其他人要干等到 90 秒超时才开局 —— 这正是「他还没播我就开始」的原因。
	 */
	public static void playerLeft(java.util.UUID uuid) {
		if (uuid == null) {
			return;
		}
		for (Session s : List.copyOf(SESSIONS.values())) {
			if (s.awaiting.remove(uuid)) {
				broadcastStatus(s);
				if (!s.started() && s.awaiting.isEmpty()) {
					MyFabricMod.LOGGER.info("[{}] all remaining players ready after leave, starting {}",
							MyFabricMod.MOD_ID, s.pos);
					startNow(s);
				}
			}
		}
	}

	/** 玩家主动取消：既移出等待名单，也把他的进度从广播里扣掉 */
	public static void playerCancel(net.minecraft.server.MinecraftServer server,
			ServerPlayer player, BlockPos pos) {
		playerLeft(player.getUUID());
	}

	/** 唱片停止：销毁会话 */
	public static void end(BlockPos pos) {
		if (pos != null) {
			SESSIONS.remove(pos.immutable());
		}
	}

	/**
	 * 每 tick：
	 *  - 已开始的会话，给范围内还没收到 PlayAt 的玩家补发（中途进入/重进）
	 *  - 未开始的会话检查超时兜底
	 */
	public static void tick(MinecraftServer server) {
		if (SESSIONS.isEmpty()) {
			return;
		}
		for (Session s : List.copyOf(SESSIONS.values())) {
			if (s.level == null || !s.level.isLoaded(s.pos)) {
				continue;
			}
			if (!s.started()) {
				// 只等，不强制开始。
				// 之前 90 秒超时会强制 startNow，结果 13 首的歌在慢速隧道下
				// 根本没下完就开播，后面几首全是静音。
				// 现在改成无限等待：只要玩家还在线（断线由 playerLeft 处理），
				// 就一直等到所有人都就绪为止。超时只在日志里提示一次，便于排查。
				long waited = System.currentTimeMillis() - s.createdAt;
				if (waited > READY_TIMEOUT_MS && !s.warnedSlow) {
					s.warnedSlow = true;
					MyFabricMod.LOGGER.warn(
							"[{}] sync: still waiting for {} player(s) after {}s at {} "
									+ "(slow tunnel? not forcing start)",
							MyFabricMod.MOD_ID, s.awaiting.size(), waited / 1000, s.pos);
				}
				continue;
			}
			// 已开始：每 5 秒补发一次当前位置。
			// 之前每次 tick 都发（1 秒 1 次），纯属浪费隧道带宽。
			if (System.currentTimeMillis() - s.lastBroadcast > 5000L) {
				s.lastBroadcast = System.currentTimeMillis();
				for (ServerPlayer p : PlayerLookup.around(s.level, Vec3.atCenterOf(s.pos),
						AudioBroadcast.RANGE)) {
					ServerPlayNetworking.send(p, new PlayAtPayload(s.pos, s.data, s.elapsedMs()));
				}
			}
		}
	}

	public static boolean isStarted(BlockPos pos) {
		Session s = SESSIONS.get(pos);
		return s != null && s.started();
	}

	public static int elapsedMs(BlockPos pos) {
		Session s = SESSIONS.get(pos);
		return s == null ? 0 : s.elapsedMs();
	}
}
