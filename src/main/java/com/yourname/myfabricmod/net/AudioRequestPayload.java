package com.yourname.myfabricmod.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端 -> 服务端：客户端缺这首歌，请求音频。
 *
 * resumeOffset > 0 表示断点续传：客户端已经有前 N 字节（放在 .part 里），
 * 服务端从这个位置继续发即可。大文件（几十 MB）传输中途掉块时，
 * 没有这个字段就只能从头重下，非常浪费。
 */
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
