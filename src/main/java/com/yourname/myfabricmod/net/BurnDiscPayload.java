package com.yourname.myfabricmod.net;

import java.util.List;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

public record BurnDiscPayload(List<DiscData.Track> tracks) implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<BurnDiscPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("burn_disc"));

	public static final StreamCodec<RegistryFriendlyByteBuf, BurnDiscPayload> CODEC =
			DiscData.Track.STREAM_CODEC.apply(ByteBufCodecs.list())
					.map(BurnDiscPayload::new, BurnDiscPayload::tracks);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}