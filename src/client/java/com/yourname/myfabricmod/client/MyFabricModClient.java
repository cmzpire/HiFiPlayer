package com.yourname.myfabricmod.client;

import net.fabricmc.api.ClientModInitializer;

import com.yourname.myfabricmod.MyFabricMod;

public class MyFabricModClient implements ClientModInitializer {

	@Override
	public void onInitializeClient() {
		ClientEvents.initialize();
		JukeboxAudioReceiver.initialize();
		DiscTooltip.initialize();
		DownloadHud.initialize();

		preloadFfmpeg();
	}

	/**
	 * {@code <游戏目录>/myfabricmod/bin/ffmpeg.exe}，解压要 1~2 秒。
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