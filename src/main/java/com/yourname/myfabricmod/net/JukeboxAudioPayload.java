package com.yourname.myfabricmod.net;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 服务端 -> 客户端：这个位置的唱片机开始/停止播放某张唱片。
 *
 * 带上整张唱片的曲目列表，客户端按顺序串行播放。
 */
public record JukeboxAudioPayload(BlockPos pos, DiscData data, boolean playing)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<JukeboxAudioPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("jukebox_audio"));

	public static final StreamCodec<RegistryFriendlyByteBuf, JukeboxAudioPayload> CODEC =
			StreamCodec.composite(
					BlockPos.STREAM_CODEC, JukeboxAudioPayload::pos,
					DiscData.STREAM_CODEC, JukeboxAudioPayload::data,
					ByteBufCodecs.BOOL, JukeboxAudioPayload::playing,
					JukeboxAudioPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static JukeboxAudioPayload start(BlockPos pos, DiscData data) {
		return new JukeboxAudioPayload(pos, data, true);
	}

	public static JukeboxAudioPayload stop(BlockPos pos) {
		return new JukeboxAudioPayload(pos, new DiscData(List.of()), false);
	}
}
