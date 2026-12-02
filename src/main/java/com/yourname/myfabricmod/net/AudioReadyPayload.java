package com.yourname.myfabricmod.net;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端 -> 服务端：我这台唱片机的音频已经全部就绪（下载完成）。
 *
 * 用途：多人同步播放。服务端等到范围内所有玩家都 ready 之后，
 * 才统一广播「开始播放」的时刻，这样大家听到的是同一拍。
 */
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
