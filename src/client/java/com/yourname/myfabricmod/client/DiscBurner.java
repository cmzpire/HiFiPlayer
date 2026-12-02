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

/**
 * 刻录流程：把选中的若干首歌逐个转码 → 上传（仅多人）→ 生成唱片。
 * 全部在后台线程，完成后回主线程发包。
 */
public final class DiscBurner {
	/** 外部要求中断刻录（例如玩家死亡）。循环每轮检查一次 */
	private static volatile boolean cancelled = false;

	/**
	 * 刻录会话代际。
	 *
	 * <p>{@code cancelled} 是全局布尔，取消后如果马上开始新一轮，新一轮会把
	 * 它重置成 false —— 上一轮的后台线程跑到收尾时读到 false，就会照样发出
	 * 唱片请求，表现就是「取消之后又录上了」。
	 *
	 * <p>每次 {@code burnAsync} / {@code cancel} 都让代数 +1，
	 * 收尾时对比「自己启动时的代数」和「当前代数」，
	 * 不一致就说明这一轮已经作废，直接丢弃。
	 */
	private static volatile int generation = 0;

	/** 是否正在刻录（独立标志，不依赖 sessionTotal —— 后者可能残留导致界面卡死） */
	private static volatile boolean burning = false;

	private DiscBurner() {
	}

	/**
	 * 中断当前刻录（玩家死亡、退出世界、点 Cancel 时调用）。
	 *
	 * <p><b>立即</b>把 {@code burning} 置 false：UI 靠这个标志决定
	 * 「隐藏歌曲列表 + 画进度条」。如果等后台线程跑到 finally 才清，
	 * 用户取消后立刻重新打开界面就会看到一片空白（列表没了、进度条也不画）。
	 *
	 * <p>后台线程仍会在下一首歌开始前停下（正在转码的那一首会跑完）。
	 */
	public static void cancel() {
		cancelled = true;
		generation++;          // 让所有进行中的会话作废
		burning = false;
		// 同时清掉刻录会话：这样 uploadBlocking 的循环会立刻退出，
		// 不会再"取消之后还在传"，进度条/HUD 也会马上消失。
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
		// 不受玩家点选顺序影响：先点第 3 首再点第 1 首，唱片里仍然是 1、3。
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
					// 单人游戏没有别的玩家要听，跳过上传可以省掉大量时间和流量。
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
				// （之前只看 cancelled 布尔值，取消后马上开新一轮会把它重置成 false，
				//   结果上一轮照样发出请求，用户看到的就是「取消之后又录上了」。）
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

	/** 单曲快捷刻录 */
	public static void burnSingleAsync(Path source, Runnable onDone, Consumer<String> onError) {
		burnAsync(List.of(source), onDone, onError);
	}

	/** 删掉临时的上传副本（和本地副本是同一份时不动） */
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
