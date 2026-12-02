package com.yourname.myfabricmod.client;

import org.lwjgl.openal.ALC10;

/**
 * OpenAL context 绑定协调。
 *
 * 背景：OpenAL 的 context 是**线程绑定**的。谁调用 alcMakeContextCurrent，
 * context 就归谁；其他线程再调 AL 函数会得到 "Invalid operation"。
 *
 * 我们自己和 Minecraft 的 SoundEngine 共用同一个 context，所以双方都必须
 * 在每次操作前重新绑定，否则会互相抢——症状就是游戏日志里出现
 *   [Sound engine/ERROR] Allocate new source: Invalid operation.
 * 以及游戏原有音效时好时坏。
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

	/** 把 context 绑到当前线程；返回是否可用 */
	public static boolean bind() {
		long c = get();
		if (c == 0L) {
			return false;
		}
		ALC10.alcMakeContextCurrent(c);
		return true;
	}
}
