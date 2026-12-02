package com.yourname.myfabricmod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 服务端 -> 客户端：下发一首歌的音频数据块。
 *
 * total 是整首文件大小，offset 是本块起始位置，客户端按 offset 顺序落盘。
 */
public record AudioChunkPayload(String songId, String ext, int total, int offset, byte[] data)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<AudioChunkPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("audio_chunk"));

	public static final StreamCodec<RegistryFriendlyByteBuf, AudioChunkPayload> CODEC =
			StreamCodec.composite(
					ByteBufCodecs.STRING_UTF8, AudioChunkPayload::songId,
					ByteBufCodecs.STRING_UTF8, AudioChunkPayload::ext,
					ByteBufCodecs.VAR_INT, AudioChunkPayload::total,
					ByteBufCodecs.VAR_INT, AudioChunkPayload::offset,
					ByteBufCodecs.BYTE_ARRAY, AudioChunkPayload::data,
					AudioChunkPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
