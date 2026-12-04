package com.yourname.myfabricmod.net;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

public record AudioReadyPayload(BlockPos pos) implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<AudioReadyPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("audio_ready"));

	public static final StreamCodec<RegistryFriendlyByteBuf, AudioReadyPayload> CODEC =
			StreamCodec.composite(
					BlockPos.STREAM_CODEC, AudioReadyPayload::pos,
					AudioReadyPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}