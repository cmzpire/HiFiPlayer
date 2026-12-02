package com.yourname.myfabricmod;

import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * 刻录唱片的内容：一张唱片最多 20 首曲目，按顺序播放。
 *
 * <p>命名规则：唱片默认名 = 第一首曲目的标题；玩家可以用铁砧改名。
 *
 * <p>注意：这个组件必须 {@code networkSynchronized}。
 * 原版的 {@code DataComponents.CUSTOM_DATA} 只 persistent 不同步，
 * 客户端读出来会是 null（踩过）。
 */
public record DiscData(List<Track> tracks) {
	public static final int MAX_TRACKS = 20;

	/**
	 * 单首曲目。
	 *
	 * @param id      曲目标识（文件名的哈希，用于定位音频）
	 * @param title   显示标题
	 * @param seconds 时长（秒）
	 * @param bytes   音频字节数；0 表示未知（早期版本刻的唱片就是 0）。
	 *                下载进度靠它算实时百分比，为 0 时退化回按曲目数计算。
	 */
	public record Track(String id, String title, int seconds, int bytes) {
		public static final Codec<Track> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.STRING.fieldOf("id").forGetter(Track::id),
				Codec.STRING.fieldOf("title").forGetter(Track::title),
				Codec.INT.fieldOf("seconds").forGetter(Track::seconds),
				Codec.INT.optionalFieldOf("bytes", 0).forGetter(Track::bytes))
				.apply(i, Track::new));

		public static final StreamCodec<RegistryFriendlyByteBuf, Track> STREAM_CODEC = StreamCodec.composite(
				ByteBufCodecs.STRING_UTF8, Track::id,
				ByteBufCodecs.STRING_UTF8, Track::title,
				ByteBufCodecs.VAR_INT, Track::seconds,
				ByteBufCodecs.VAR_INT, Track::bytes,
				Track::new);
	}

	public static final Codec<DiscData> CODEC = Track.CODEC.listOf()
			.xmap(DiscData::new, DiscData::tracks);

	public static final StreamCodec<RegistryFriendlyByteBuf, DiscData> STREAM_CODEC =
			Track.STREAM_CODEC.apply(ByteBufCodecs.list())
					.map(DiscData::new, DiscData::tracks);

	public static final DataComponentType<DiscData> TYPE = Registry.register(
			BuiltInRegistries.DATA_COMPONENT_TYPE,
			MyFabricMod.id("disc_data"),
			DataComponentType.<DiscData>builder()
					.persistent(CODEC)
					.networkSynchronized(STREAM_CODEC)
					.build());

	public static void initialize() {
		MyFabricMod.LOGGER.info("[{}] disc_data component registered", MyFabricMod.MOD_ID);
	}

	public boolean isEmpty() {
		return tracks == null || tracks.isEmpty();
	}

	/** 唱片默认名：第一首曲目 */
	public String displayName() {
		return isEmpty() ? "HiFi Disc" : tracks.get(0).title();
	}

	/** 总时长（秒） */
	public int totalSeconds() {
		if (isEmpty()) {
			return 60;
		}
		int sum = 0;
		for (Track t : tracks) {
			sum += Math.max(1, t.seconds());
		}
		return sum;
	}

	/** 全部曲目的字节总数；有任意一首未知则返回 0 */
	public int totalBytes() {
		if (isEmpty()) {
			return 0;
		}
		int sum = 0;
		for (Track t : tracks) {
			if (t.bytes() <= 0) {
				return 0;
			}
			sum += t.bytes();
		}
		return sum;
	}

	/** 曲目数 */
	public int size() {
		return tracks == null ? 0 : tracks.size();
	}
}
