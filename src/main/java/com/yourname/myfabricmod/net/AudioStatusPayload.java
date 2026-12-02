package com.yourname.myfabricmod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 服务端 -> 客户端：这首歌的音频状态。
 *
 * available=true 表示服务端有副本，total 是字节数，随后会连续下发 AudioChunkPayload；
 * available=false 表示服务端也没有（刻录者从未上传过），客户端只能静音。
 */
public record AudioStatusPayload(String songId, boolean available, int total)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<AudioStatusPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("audio_status"));

	public static final StreamCodec<RegistryFriendlyByteBuf, AudioStatusPayload> CODEC =
			StreamCodec.composite(
					ByteBufCodecs.STRING_UTF8, AudioStatusPayload::songId,
					ByteBufCodecs.BOOL, AudioStatusPayload::available,
					ByteBufCodecs.VAR_INT, AudioStatusPayload::total,
					AudioStatusPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
