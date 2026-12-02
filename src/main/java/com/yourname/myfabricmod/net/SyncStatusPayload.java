package com.yourname.myfabricmod.net;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 服务端 -> 客户端：这台唱片机的同步进度。
 *
 * ready = 已就绪人数，total = 需要等待的总人数。
 * 播放端（刻录者）据此看到「还在等 2 个人下载」，
 * 接收端也能知道自己是不是那个拖后腿的。
 */
public record SyncStatusPayload(BlockPos pos, int ready, int total)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<SyncStatusPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("sync_status"));

	public static final StreamCodec<RegistryFriendlyByteBuf, SyncStatusPayload> CODEC =
			StreamCodec.composite(
					BlockPos.STREAM_CODEC, SyncStatusPayload::pos,
					ByteBufCodecs.VAR_INT, SyncStatusPayload::ready,
					ByteBufCodecs.VAR_INT, SyncStatusPayload::total,
					SyncStatusPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
