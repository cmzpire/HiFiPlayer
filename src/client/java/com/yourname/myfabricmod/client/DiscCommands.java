package com.yourname.myfabricmod.client;

import java.nio.file.Path;
import java.util.List;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.ModItems;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端命令（只在客户端注册）：
 *   /hifiplayer songs          列出 HiFi List 里的歌
 *   /hifiplayer burn <序号>     单曲刻录
 *   /hifiplayer debug          诊断组件 / 占位 song
 *   /hifiplayer playtest       绕开唱片机直接播第一个 ogg
 *   /hifiplayer stopaudio      停止所有音频
 *   /hifiplayer backend        切换 OpenAL / JavaSound
 *
 * 注意：客户端命令必须用 ClientCommandManager。
 */
public final class DiscCommands {
	private DiscCommands() {
	}

	public static void initialize() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
				dispatcher.register(ClientCommandManager.literal(MyFabricMod.MOD_ID)
						.then(ClientCommandManager.literal("songs")
								.executes(ctx -> listSongs(ctx.getSource())))
						.then(ClientCommandManager.literal("burn")
								.then(ClientCommandManager.argument("index",
												IntegerArgumentType.integer(1, MusicLibrary.MAX_TRACKS))
										.executes(ctx -> burn(ctx.getSource(),
												IntegerArgumentType.getInteger(ctx, "index")))))
						.then(ClientCommandManager.literal("debug")
								.executes(ctx -> debug(ctx.getSource())))
						.then(ClientCommandManager.literal("playtest")
								.executes(ctx -> playTest(ctx.getSource())))
						.then(ClientCommandManager.literal("stopaudio")
								.executes(ctx -> {
									DiscAudioPlayer.stopAll();
									ctx.getSource().sendFeedback(Component.literal("audio stopped"));
									return 1;
								}))
						.then(ClientCommandManager.literal("cancel")
								.executes(ctx -> cancelDownloads(ctx.getSource())))
						.then(ClientCommandManager.literal("ping")
								.executes(ctx -> {
									showPing(ctx.getSource());
									return 1;
								}))
						.then(ClientCommandManager.literal("backend")
								.executes(ctx -> {
									DiscAudioPlayer.preferOpenAl = !DiscAudioPlayer.preferOpenAl;
									ctx.getSource().sendFeedback(Component.literal(
											"audio backend = "
													+ (DiscAudioPlayer.preferOpenAl ? "OpenAL" : "JavaSound")));
									return 1;
								}))));
	}

	private static int listSongs(FabricClientCommandSource source) {
		List<Path> songs = MusicLibrary.scan();
		if (songs.isEmpty()) {
			source.sendFeedback(Component.translatable("text.hifiplayer.no_songs")
					.withStyle(ChatFormatting.RED));
			source.sendFeedback(Component.literal("把 mp3/flac 放进：" + MusicLibrary.musicDir())
					.withStyle(ChatFormatting.GRAY));
			return 0;
		}
		source.sendFeedback(Component.literal("HiFi List（" + songs.size() + " 首）：")
				.withStyle(ChatFormatting.GOLD));
		for (int i = 0; i < songs.size(); i++) {
			source.sendFeedback(Component.literal("  " + (i + 1) + ". " + MusicLibrary.titleOf(songs.get(i)))
					.withStyle(ChatFormatting.WHITE));
		}
		return songs.size();
	}

	private static int burn(FabricClientCommandSource source, int index) {
		List<Path> songs = MusicLibrary.scan();
		if (index < 1 || index > songs.size()) {
			source.sendError(Component.literal("序号超出范围（当前 " + songs.size() + " 首）"));
			return 0;
		}
		Path src = songs.get(index - 1);
		source.sendFeedback(Component.translatable("text.hifiplayer.burning", 1)
				.withStyle(ChatFormatting.YELLOW));
		DiscBurner.burnSingleAsync(src,
				() -> {
				},
				err -> source.sendError(Component.translatable("text.hifiplayer.burn_failed", err)));
		return 1;
	}

	/** 诊断：占位 song 能否解析、手上唱片的组件 */
	private static int debug(FabricClientCommandSource source) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			source.sendError(Component.literal("not in a world"));
			return 0;
		}

		net.minecraft.world.item.ItemStack held = mc.player.getMainHandItem();
		DiscData data = held.get(DiscData.TYPE);

		java.util.Optional<net.minecraft.core.Holder<net.minecraft.world.item.JukeboxSong>> songOpt =
				net.minecraft.world.item.JukeboxSong.fromStack(mc.level.registryAccess(), held);

		source.sendFeedback(Component.literal(
				"jukebox_song resolvable = " + (songOpt.isPresent() ? "YES" : "NO"))
				.withStyle(songOpt.isPresent() ? ChatFormatting.GREEN : ChatFormatting.RED));
		source.sendFeedback(Component.literal("held = " + held.getItem()));
		source.sendFeedback(Component.literal("name = " + held.getHoverName().getString()));
		if (data != null) {
			source.sendFeedback(Component.literal("tracks = " + data.size() + " (total " + data.totalSeconds() + "s)"));
			for (DiscData.Track t : data.tracks()) {
				source.sendFeedback(Component.literal("   - " + t.title() + " [" + t.id() + "] " + t.seconds() + "s"));
			}
		} else {
			source.sendFeedback(Component.literal("tracks = none").withStyle(ChatFormatting.RED));
		}
		// 堆叠诊断：同一份唱片的组件哈希应当一致
		source.sendFeedback(Component.literal("maxStackSize = " + held.getMaxStackSize()));
		source.sendFeedback(Component.literal("disc_data.hash = "
				+ (data == null ? "null" : System.identityHashCode(data) + "/" + data.hashCode())));
		source.sendFeedback(Component.literal("components = " + held.getComponents()));
		source.sendFeedback(Component.literal("HiFi List = " + MusicLibrary.musicDir()));
		return 1;
	}

	/** 直接播放 songs 目录下第一个 ogg —— 验证播放器本身，绕开唱片机 */
	private static int playTest(FabricClientCommandSource source) {
		Path dir = MusicLibrary.songsDir();
		List<Path> files;
		try (java.util.stream.Stream<Path> s = java.nio.file.Files.list(dir)) {
			files = s.filter(p -> p.getFileName().toString().endsWith(".ogg")).toList();
		} catch (Exception e) {
			source.sendError(Component.literal("读不到 " + dir + " : " + e.getMessage()));
			return 0;
		}
		if (files.isEmpty()) {
			source.sendError(Component.literal("songs 目录还没有 ogg，先刻一首歌"));
			return 0;
		}
		Path f = files.get(0);
		String id = f.getFileName().toString().replace(".ogg", "");
		BlockPos at = Minecraft.getInstance().player != null
				? Minecraft.getInstance().player.blockPosition()
				: BlockPos.ZERO;

		source.sendFeedback(Component.literal("playing " + f.getFileName()));
		MyFabricMod.LOGGER.info("[{}] playtest -> {}", MyFabricMod.MOD_ID, f);
		int size = 0;
		try {
			size = (int) Math.min(Integer.MAX_VALUE, java.nio.file.Files.size(f));
		} catch (Exception ignored) {
		}
		DiscAudioPlayer.play(at, new DiscData(List.of(new DiscData.Track(id, id, 60, size))));
		return 1;
	}
	/** 显示当前网络延迟，以及 mod 会根据它怎么调传输速度 */
	private static void showPing(
			net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
		var mc = net.minecraft.client.Minecraft.getInstance();
		var conn = mc.getConnection();
		if (conn == null || mc.player == null) {
			source.sendFeedback(Component.literal("§c不在游戏中"));
			return;
		}
		var info = conn.getPlayerInfo(mc.player.getUUID());
		if (info == null) {
			source.sendFeedback(Component.literal("§c拿不到延迟数据"));
			return;
		}
		int ping = info.getLatency();
		String level;
		String action;
		if (ping > 400) {
			level = "§c拥塞";
			action = "传输速率压到最低（0.32 MB/s）";
		} else if (ping > 250) {
			level = "§6排队";
			action = "传输速率降到 0.48 MB/s";
		} else if (ping > 150) {
			level = "§e略慢";
			action = "传输速率限到 0.96 MB/s";
		} else {
			level = "§a良好";
			action = "传输可以跑满 3.8 MB/s";
		}
		source.sendFeedback(Component.literal("§f当前延迟：§b" + ping + " ms  " + level));
		source.sendFeedback(Component.literal("§7→ " + action));
		source.sendFeedback(Component.literal("§7（移动或飞行时传输会自动暂停，优先保证操作流畅）"));
	}


	/**
	 * /hifiplayer cancel —— 取消所有进行中的下载。
	 *
	 * <p>做三件事：
	 * <ol>
	 *   <li>清空本地的下载队列、进度表、测速值（HUD 立刻消失）</li>
	 *   <li>删除所有未完成的 {@code .part} 半截文件（已下完的完整文件保留）</li>
	 *   <li>逐个通知服务端「别等我了」，其他人可以立刻开始播</li>
	 * </ol>
	 */
	private static int cancelDownloads(net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
		var positions = JukeboxAudioReceiver.preparingPositions();
		int waiting = positions.size();

		// 1) 通知服务端
		if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
				.canSend(com.yourname.myfabricmod.net.AudioCancelPayload.TYPE)) {
			for (var pos : positions) {
				net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(
						new com.yourname.myfabricmod.net.AudioCancelPayload(pos));
			}
		}

		// 2) 清本地状态（含删 .part）
		AudioTransfer.cancelAll();
		JukeboxAudioReceiver.clearPreparing();

		// 3) 反馈
		MyFabricMod.LOGGER.info("[{}] user cancelled downloads ({} jukebox(es))",
				MyFabricMod.MOD_ID, waiting);
		source.sendFeedback(Component.literal(
				"§a已取消下载：清理了 " + waiting + " 台唱片机的等待，未完成的半截文件已删除"));
		return 1;
	}
}