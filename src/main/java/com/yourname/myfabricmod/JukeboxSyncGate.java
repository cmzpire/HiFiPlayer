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

public final class JukeboxSyncGate {
	private JukeboxSyncGate() {
	}

	/**
	 * 必须足够长：一首 20MB 的曲子按 2.6MB/s 也要 8 秒，
	 */
	private static final long READY_TIMEOUT_MS = 90_000L;

	private static final Map<BlockPos, Session> SESSIONS = new ConcurrentHashMap<>();

	private static final class Session {
		final BlockPos pos;
		final DiscData data;
		final ServerLevel level;
		final Set<UUID> awaiting = ConcurrentHashMap.newKeySet();
		int totalPlayers = 0;
		volatile long startTime = -1L;
		volatile long createdAt = System.currentTimeMillis();
		volatile long lastBroadcast = 0L;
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

	private static void broadcastStatus(Session s) {
		int total = s.totalPlayers;
		int ready = total - s.awaiting.size();
		net.minecraft.world.phys.Vec3 center = Vec3.atCenterOf(s.pos);
		for (ServerPlayer p : PlayerLookup.around(s.level, center, AudioBroadcast.RANGE)) {
			ServerPlayNetworking.send(p, new com.yourname.myfabricmod.net.SyncStatusPayload(
					s.pos, ready, total));
		}
	}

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

	public static void playerCancel(net.minecraft.server.MinecraftServer server,
			ServerPlayer player, BlockPos pos) {
		playerLeft(player.getUUID());
	}

	public static void end(BlockPos pos) {
		if (pos != null) {
			SESSIONS.remove(pos.immutable());
		}
	}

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