package com.yourname.myfabricmod;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvent;

/**
 * 自定义音效注册。
 *
 * 我们需要一个「静音」音效给占位 JukeboxSong 用：
 * 唱片机播放时原版会播这个音效（实际无声），真实音频由客户端另路播放。
 *
 * 注意：不能用不存在的 minecraft:intentionally_empty ——
 * SoundEvents 里没有这一项，jukebox_song JSON 会解析失败、整个 song 注册不上，
 * 表现就是唱片塞进唱片机后一点反应都没有。
 */
public final class ModSounds {
	private ModSounds() {
	}

	/** 静音音效（资源在 assets/myfabricmod/sounds/disc_silence.ogg） */
	public static final SoundEvent DISC_SILENCE = Registry.register(
			BuiltInRegistries.SOUND_EVENT,
			MyFabricMod.id("disc_silence"),
			SoundEvent.createVariableRangeEvent(MyFabricMod.id("disc_silence")));

	public static void initialize() {
		MyFabricMod.LOGGER.info("[{}] sounds registered", MyFabricMod.MOD_ID);
	}
}
