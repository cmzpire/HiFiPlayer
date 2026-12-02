package com.yourname.myfabricmod.client.mixin;

import net.minecraft.client.sounds.SoundEngine;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.yourname.myfabricmod.client.HifiAudioContext;

/**
 * 让 Minecraft 的音频线程在每帧处理前重新绑定 OpenAL context。
 *
 * 为什么需要：本 mod 自己也在用同一个 context 播本地音频（见 OpenAlDiscPlayer），
 * 而 OpenAL context 是线程绑定的。两边都必须在操作前 makeCurrent，
 * 否则后操作的一方会拿到 "Invalid operation"，表现就是游戏原有音效失效。
 */
@Mixin(SoundEngine.class)
public class SoundEngineMixin {
	@Inject(method = "tick", at = @At("HEAD"))
	private void hifiplayer$rebindContext(boolean paused, CallbackInfo ci) {
		HifiAudioContext.bind();
	}
}
