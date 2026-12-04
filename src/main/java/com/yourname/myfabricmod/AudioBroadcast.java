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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import com.yourname.myfabricmod.net.JukeboxAudioPayload;

/**
 * 注意：补发必须做「已通知」去重，否则每 tick 重发会让客户端不断从头开始播。
 */
public final class AudioBroadcast {
	private AudioBroadcast() {
	}

	public static final double RANGE = 64.0;

	private static final long STOP_DEDUP_MS = 500L;
	private static final Map<BlockPos, Long> LAST_STOP = new ConcurrentHashMap<>();

	private static final Map<BlockPos, DiscData> PLAYING = new ConcurrentHashMap<>();

	private static final Map<UUID, Set<BlockPos>> NOTIFIED = new ConcurrentHashMap<>();

	public static void stop(LevelAccessor level, BlockPos pos) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return;
		}

		PLAYING.remove(pos);
		JukeboxSyncGate.end(pos);
		for (Set<BlockPos> set : NOTIFIED.values()) {
			set.remove(pos);
		}

		long now = System.currentTimeMillis();
		Long last = LAST_STOP.get(pos);
		if (last != null && now - last < STOP_DEDUP_MS) {
			return;
		}
		LAST_STOP.put(pos, now);

		MyFabricMod.LOGGER.info("[{}] server: stop audio at {}", MyFabricMod.MOD_ID, pos);
		JukeboxAudioPayload payload = JukeboxAudioPayload.stop(pos);
		for (ServerPlayer player : PlayerLookup.around(serverLevel, Vec3.atCenterOf(pos), RANGE)) {
			ServerPlayNetworking.send(player, payload);
		}
	}

	public static void markPlaying(ServerLevel level, BlockPos pos, DiscData data) {
		BlockPos key = pos.immutable();
		PLAYING.put(key, data);
		for (ServerPlayer player : PlayerLookup.around(level, Vec3.atCenterOf(key), RANGE)) {
			NOTIFIED.computeIfAbsent(player.getUUID(), k -> ConcurrentHashMap.newKeySet()).add(key);
		}
	}

	public static void stopFromBlockEntity(BlockEntity be) {
		if (be instanceof JukeboxBlockEntity && be.getLevel() != null) {
			stop(be.getLevel(), be.getBlockPos());
		}
	}

	public static boolean isCustomDisc(ItemStack stack) {
		return ModItems.isCustomDisc(stack);
	}

	public static void tickRebroadcast(MinecraftServer server) {
		if (PLAYING.isEmpty()) {
			NOTIFIED.clear();
			return;
		}

		for (Map.Entry<BlockPos, DiscData> entry : PLAYING.entrySet()) {
			BlockPos pos = entry.getKey();
			DiscData data = entry.getValue();

			for (ServerLevel level : server.getAllLevels()) {
				if (!level.isLoaded(pos)) {
					continue;
				}
				List<ServerPlayer> around = new ArrayList<>(
						PlayerLookup.around(level, Vec3.atCenterOf(pos), RANGE));

				Set<UUID> inRange = ConcurrentHashMap.newKeySet();
				for (ServerPlayer player : around) {
					inRange.add(player.getUUID());
					Set<BlockPos> known = NOTIFIED.computeIfAbsent(
							player.getUUID(), k -> ConcurrentHashMap.newKeySet());
					if (known.add(pos)) {
						MyFabricMod.LOGGER.info("[{}] rebroadcast playing disc at {} to {}",
								MyFabricMod.MOD_ID, pos, player.getName().getString());
						ServerPlayNetworking.send(player, JukeboxAudioPayload.start(pos, data));
					}
				}

				// 离开范围的玩家忘掉该唱片机，下次回来会重新收到
				for (Map.Entry<UUID, Set<BlockPos>> e : NOTIFIED.entrySet()) {
					if (!inRange.contains(e.getKey())) {
						e.getValue().remove(pos);
					}
				}
			}
		}
	}

	public static void forget(UUID uuid) {
		NOTIFIED.remove(uuid);
	}
}