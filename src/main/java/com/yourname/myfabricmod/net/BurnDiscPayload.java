package com.yourname.myfabricmod.net;

import java.util.List;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端 -> 服务端：把这些曲目刻到手上的空白唱片上。
 * 最多 DiscData.MAX_TRACKS 首。
 */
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
