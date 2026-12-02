package com.yourname.myfabricmod.net;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端取消：玩家不想等下载了。
 *
 * <p>服务端收到后把这个玩家从 {@code JukeboxSyncGate} 的等待集合里移除，
 * 这样其他已经准备好的人不用陪着他一起等。
 */
public record AudioCancelPayload(BlockPos pos) implements CustomPacketPayload {

	public static final CustomPacketPayload.Type<AudioCancelPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("audio_cancel"));

	public static final StreamCodec<RegistryFriendlyByteBuf, AudioCancelPayload> CODEC =
			StreamCodec.composite(
					BlockPos.STREAM_CODEC, AudioCancelPayload::pos,
					AudioCancelPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
