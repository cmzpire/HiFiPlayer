package com.yourname.myfabricmod.client;

import java.util.List;

import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.ModItems;

/**
 * 鼠标悬停在刻制唱片上时列出曲目。
 *
 * Minecraft 的 tooltip 是静态文本，不支持滚动，所以按原版惯例：
 *   默认只显示前 5 首，其余折叠成一行提示；
 *   按住 Shift 展开全部（唱片最多 20 首，展开也不会太夸张）。
 */
public final class DiscTooltip {
	private DiscTooltip() {
	}

	/** 不按 Shift 时显示的曲目数 */
	private static final int COLLAPSED_LINES = 5;

	public static void initialize() {
		ItemTooltipCallback.EVENT.register((stack, tooltipContext, tooltipFlag, lines) -> {
			if (!stack.is(ModItems.CUSTOM_DISC)) {
				return;
			}
			DiscData data = stack.get(DiscData.TYPE);
			if (data == null || data.isEmpty()) {
				lines.add(Component.translatable("text.hifiplayer.disc_empty")
						.withStyle(ChatFormatting.DARK_GRAY));
				return;
			}

			List<DiscData.Track> tracks = data.tracks();
			boolean expanded = Screen.hasShiftDown();
			int limit = expanded ? tracks.size() : Math.min(tracks.size(), COLLAPSED_LINES);

			for (int i = 0; i < limit; i++) {
				DiscData.Track t = tracks.get(i);
				lines.add(Component.literal("  \u266A " + formatDuration(t.seconds()) + "  " + t.title())
						.withStyle(i == 0 ? ChatFormatting.WHITE : ChatFormatting.GRAY));
			}

			if (!expanded && tracks.size() > COLLAPSED_LINES) {
				lines.add(Component.translatable("text.hifiplayer.disc_more",
								tracks.size() - COLLAPSED_LINES)
						.withStyle(ChatFormatting.DARK_GRAY));
				lines.add(Component.translatable("text.hifiplayer.disc_shift_hint")
						.withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
			}

			lines.add(Component.translatable("text.hifiplayer.disc_summary",
							tracks.size(), formatDuration(data.totalSeconds()))
					.withStyle(ChatFormatting.DARK_GREEN));
		});
	}

	private static String formatDuration(int totalSeconds) {
		int s = Math.max(0, totalSeconds);
		int h = s / 3600;
		int m = (s % 3600) / 60;
		int sec = s % 60;
		if (h > 0) {
			return String.format("%d:%02d:%02d", h, m, sec);
		}
		return String.format("%d:%02d", m, sec);
	}
}
