package com.yourname.myfabricmod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端 -> 服务端：上传一首歌的音频数据块。
 *
 * 为什么要上传：其他玩家本地没有这首歌的文件，服务端必须持有音频副本
 * 才能向他们分发（否则只有刻录者自己能听到）。
 */
public record AudioUploadPayload(String songId, String ext, int total, int offset, byte[] data)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<AudioUploadPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("audio_upload"));

	public static final StreamCodec<RegistryFriendlyByteBuf, AudioUploadPayload> CODEC =
			StreamCodec.composite(
					ByteBufCodecs.STRING_UTF8, AudioUploadPayload::songId,
					ByteBufCodecs.STRING_UTF8, AudioUploadPayload::ext,
					ByteBufCodecs.VAR_INT, AudioUploadPayload::total,
					ByteBufCodecs.VAR_INT, AudioUploadPayload::offset,
					ByteBufCodecs.BYTE_ARRAY, AudioUploadPayload::data,
					AudioUploadPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
