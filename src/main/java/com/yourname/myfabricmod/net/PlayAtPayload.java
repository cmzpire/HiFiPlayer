package com.yourname.myfabricmod.net;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 服务端 -> 客户端：立刻从唱片第 elapsedMs 毫秒处开始播放。
 *
 * 用途：多人同步。
 *  - 首次播放：所有在范围内的玩家都下载就绪后，服务端发 elapsedMs=0
 *  - 中途加入：新玩家就绪后，服务端发当前真实进度，于是他从「大家正在听的位置」接上
 *  - 退出重进：同理，听到的与其他人一致，不会从头开始
 */
public record PlayAtPayload(BlockPos pos, DiscData data, int elapsedMs)
		implements CustomPacketPayload {
	public static final CustomPacketPayload.Type<PlayAtPayload> TYPE =
			new CustomPacketPayload.Type<>(MyFabricMod.id("play_at"));

	public static final StreamCodec<RegistryFriendlyByteBuf, PlayAtPayload> CODEC =
			StreamCodec.composite(
					BlockPos.STREAM_CODEC, PlayAtPayload::pos,
					DiscData.STREAM_CODEC, PlayAtPayload::data,
					ByteBufCodecs.VAR_INT, PlayAtPayload::elapsedMs,
					PlayAtPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
