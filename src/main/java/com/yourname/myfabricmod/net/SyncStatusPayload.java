package com.yourname.myfabricmod.net;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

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