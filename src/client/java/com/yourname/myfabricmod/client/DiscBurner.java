package com.yourname.myfabricmod.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;
import com.yourname.myfabricmod.net.BurnDiscPayload;

public final class DiscBurner {
	private static volatile boolean cancelled = false;

	/**
	 * <p>{@code cancelled} 是全局布尔，取消后如果马上开始新一轮，新一轮会把
	 * <p>每次 {@code burnAsync} / {@code cancel} 都让代数 +1，
	 */
	private static volatile int generation = 0;

	private static volatile boolean burning = false;

	private DiscBurner() {
	}

	/**
	 * <p><b>立即</b>把 {@code burning} 置 false：UI 靠这个标志决定
	 */
	public static void cancel() {
		cancelled = true;
		generation++;          // 让所有进行中的会话作废
		burning = false;
		// 同时清掉刻录会话：这样 uploadBlocking 的循环会立刻退出，
		AudioTransfer.endSession();
	}

	public static boolean isBurning() {
		return burning;
	}

	/**
	 * @param sources 选中的源文件（按选择顺序，第一首决定唱片默认名）
	 */
	public static void burnAsync(List<Path> sources, Runnable onDone, Consumer<String> onError) {
		if (sources == null || sources.isEmpty()) {
			if (onError != null) {
				onError.accept("no track selected");
			}
			return;
		}
		// 按「专辑 → 曲目号」排序后再刻录，和界面列表顺序一致。
		List<Path> list = new ArrayList<>(List.copyOf(sources));
		MusicLibrary.sortByAlbumOrder(list);

		// 上一轮的后台线程可能还在收尾（取消后它要继续跑完当前那一首转码）。
		// 这时不要开新的，否则两个线程会同时写同一个 songs 目录。
		if (burning) {
			MyFabricMod.LOGGER.warn("[{}] burn already running, ignoring new request",
					MyFabricMod.MOD_ID);
			if (onError != null) {
				onError.accept("上一次刻录还在结束中，请稍候");
			}
			return;
		}

		cancelled = false;
		final int gen = ++generation;   // 本轮代数
		burning = true;

		Thread t = new Thread(() -> {
			String error = null;
			List<DiscData.Track> tracks = new ArrayList<>();

			try {
				// 单人游戏不需要上传：只有连到真正的服务器（多人）才走网络分发
				boolean needsUpload = !Minecraft.getInstance().hasSingleplayerServer();
				MyFabricMod.LOGGER.info("[{}] burn mode: {}", MyFabricMod.MOD_ID,
						needsUpload ? "multiplayer (upload)" : "singleplayer (local only)");

				AudioTransfer.beginBurnSession(list.size());

				for (int i = 0; i < list.size(); i++) {
					if (cancelled) {
						error = "刻录已中断（玩家死亡或退出）";
						MyFabricMod.LOGGER.info("[{}] burn cancelled", MyFabricMod.MOD_ID);
						break;
					}
					Path src = list.get(i);
					AudioTransfer.setTrackProgress(i, 0f);   // 开始处理这一首

					// ---- 1. 读时长与元信息 ----
					int seconds = AudioDecoder.durationSeconds(src);
					if (seconds <= 0) {
						seconds = 60;
					}
					String title = MusicLibrary.titleOf(src);
					String id = MusicLibrary.idOf(src);

					// ---- 2. 生成本地播放副本（OGG）----
					String localName = id + AudioCompressor.localExtension();
					Path localAudio = MusicLibrary.songsDir().resolve(localName);
					if (!Files.isRegularFile(localAudio)) {
						Path made = AudioCompressor.toLocalAudio(src, MusicLibrary.songsDir(), id);
						if (made == null) {
							error = "转码失败: " + title;
							break;   // 不能 return：会跳过收尾，界面卡死
						}
						localAudio = made;
					}

					AudioTransfer.setTrackProgress(i, 0.5f);   // 转码完成，进入上传阶段

					// ---- 3. 生成上传副本 ----
					Path tmpDir = MusicLibrary.songsDir().resolve("upload");
					Path uploadFile = AudioCompressor.toUploadAudio(src, tmpDir, id);
					Path toSend = uploadFile != null ? uploadFile : localAudio;

					// ---- 4. 上传（仅多人）----
					if (needsUpload) {
						boolean uploaded = AudioTransfer.uploadBlocking(toSend, id, 300_000L);
						if (!uploaded) {
							error = "上传失败: " + title + "（服务端未收到完整音频）";
							MyFabricMod.LOGGER.warn("[{}] abort burn: upload failed for {}",
									MyFabricMod.MOD_ID, title);
							cleanupTemp(uploadFile, localAudio);
							break;
						}
					}
					cleanupTemp(uploadFile, localAudio);

					// ---- 5. 记账（字节数用于下载进度）----
					int bytes = 0;
					try {
						bytes = (int) Math.min(Integer.MAX_VALUE, Files.size(localAudio));
					} catch (Exception ignored) {
					}
					AudioTransfer.setTrackProgress(i, 1f);   // 这一首彻底完成
					AudioTransfer.markDone(id);              // 同步已完成集合（单人也会走到）
					tracks.add(new DiscData.Track(id, title, seconds, bytes));

					MyFabricMod.LOGGER.info("[{}] track {}/{}: {} ({}s, {} KB, {})",
							MyFabricMod.MOD_ID, i + 1, list.size(), title, seconds,
							bytes / 1024, localAudio.getFileName());
				}
			} catch (Exception e) {
				error = e.getMessage() == null ? e.toString() : e.getMessage();
			} finally {
				burning = false;   // 无论成功失败都要清，否则界面永远停在刻录状态
			}

			final String err = error;
			final List<DiscData.Track> done = List.copyOf(tracks);

			Minecraft.getInstance().execute(() -> {
				AudioTransfer.endSession();
				// 代际检查：只要这期间发生过 cancel 或新的 burnAsync，
				// generation 就变了，说明这一轮已经作废 —— 绝对不能发唱片请求。
				if (gen != generation || cancelled) {
					MyFabricMod.LOGGER.info(
							"[{}] burn session {} discarded (current {}, cancelled={})",
							MyFabricMod.MOD_ID, gen, generation, cancelled);
					if (onError != null) {
						onError.accept("刻录已取消");
					}
					return;
				}
				if (err != null) {
					MyFabricMod.LOGGER.warn("[{}] burn failed: {}", MyFabricMod.MOD_ID, err);
					if (onError != null) {
						onError.accept(err);
					}
					return;
				}
				ClientPlayNetworking.send(new BurnDiscPayload(done));
				if (onDone != null) {
					onDone.run();
				}
			});
		}, "hifiplayer-burn");
		t.setDaemon(true);
		t.start();
	}

	public static void burnSingleAsync(Path source, Runnable onDone, Consumer<String> onError) {
		burnAsync(List.of(source), onDone, onError);
	}

	private static void cleanupTemp(Path uploadFile, Path localAudio) {
		if (uploadFile == null || uploadFile.equals(localAudio)) {
			return;
		}
		try {
			Files.deleteIfExists(uploadFile);
		} catch (Exception ignored) {
		}
	}
}