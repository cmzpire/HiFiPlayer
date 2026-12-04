package com.yourname.myfabricmod.net;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

public record PlayAtPayload(BlockPos pos, DiscData data, int elapsedMs)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<PlayAtPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("play_at"));

	public static final StreamCodec<RegistryFriendlyByteBuf, PlayAtPayload> CODEC =
			StreamCodec.composite(
					BlockPos.STREAM_CODEC, PlayAtPayload::pos,
					DiscData.STREAM_CODEC, PlayAtPayload::data,
					ByteBufCodecs.VAR_INT, PlayAtPayload::elapsedMs,
					PlayAtPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}