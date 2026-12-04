package com.yourname.myfabricmod;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvent;

/**
 * 注意：不能用不存在的 minecraft:intentionally_empty ——
 */
public final class ModSounds {
	private ModSounds() {
	}

	public static final SoundEvent DISC_SILENCE = Registry.register(
			BuiltInRegistries.SOUND_EVENT,
			MyFabricMod.id("disc_silence"),
			SoundEvent.createVariableRangeEvent(MyFabricMod.id("disc_silence")));

	public static void initialize() {
		MyFabricMod.LOGGER.info("[{}] sounds registered", MyFabricMod.MOD_ID);
	}
}