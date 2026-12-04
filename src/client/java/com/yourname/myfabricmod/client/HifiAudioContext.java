package com.yourname.myfabricmod.client;

import org.lwjgl.openal.ALC10;

/**
 * 我们自己和 Minecraft 的 SoundEngine 共用同一个 context，所以双方都必须
 * 在每次操作前重新绑定，否则会互相抢——症状就是游戏日志里出现
 *   [Sound engine/ERROR] Allocate new source: Invalid operation.
 */
public final class HifiAudioContext {
	private HifiAudioContext() {
	}

	private static volatile long context = 0L;

	public static long get() {
		if (context == 0L) {
			context = ALC10.alcGetCurrentContext();
		}
		return context;
	}

	public static boolean bind() {
		long c = get();
		if (c == 0L) {
			return false;
		}
		ALC10.alcMakeContextCurrent(c);
		return true;
	}
}