package com.yourname.myfabricmod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

public record AudioRequestPayload(String songId, int resumeOffset) implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<AudioRequestPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("audio_request"));

	public static final StreamCodec<RegistryFriendlyByteBuf, AudioRequestPayload> CODEC =
			StreamCodec.composite(
					ByteBufCodecs.STRING_UTF8, AudioRequestPayload::songId,
					ByteBufCodecs.VAR_INT, AudioRequestPayload::resumeOffset,
					AudioRequestPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}