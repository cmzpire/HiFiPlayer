package com.yourname.myfabricmod.client;

import net.fabricmc.api.ClientModInitializer;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端入口。
 *
 * <p>这里只做「注册」——把各个功能模块挂到对应的事件上，具体逻辑都在各自类里。
 */
public class MyFabricModClient implements ClientModInitializer {

	@Override
	public void onInitializeClient() {
		DiscCommands.initialize();
		ClientEvents.initialize();
		JukeboxAudioReceiver.initialize();
		DiscTooltip.initialize();
		DownloadHud.initialize();

		preloadFfmpeg();
	}

	/**
	 * 后台预热内置 ffmpeg。
	 *
	 * <p>mod 的 jar 里带了一份 ffmpeg（gzip 后约 30 MB），首次使用时才解压到
	 * {@code <游戏目录>/myfabricmod/bin/ffmpeg.exe}，解压要 1~2 秒。
	 * 如果等到玩家点「刻录」才解压，那一次刻录会明显卡顿，所以放到启动后
	 * 后台线程里提前做掉。
	 *
	 * <p>延迟 2 秒是为了等 Minecraft 把 gameDirectory 之类初始化完。
	 * 失败也不影响功能——真正刻录时会再试一次，都失败就回退 WAV。
	 */
	private static void preloadFfmpeg() {
		Thread t = new Thread(() -> {
			try {
				Thread.sleep(2000L);
				boolean ok = Ffmpeg.available();
				if (ok) {
					MyFabricMod.LOGGER.info("[{}] ffmpeg preloaded", MyFabricMod.MOD_ID);
				}
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			} catch (Throwable ignored) {
				// 预热失败无所谓，刻录时会重试
			}
		}, "hifiplayer-ffmpeg-preload");
		t.setDaemon(true);
		t.start();
	}
}
