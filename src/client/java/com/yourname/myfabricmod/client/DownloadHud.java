package com.yourname.myfabricmod.client;

import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * 屏幕顶部 / 选歌界面内的音频传输进度。
 *
 * <p>三行，从上到下：
 * <pre>
 *   已完成 3 / 8 首
 *   ██████████░░░░░░░░░░
 *   57.3%   1.24 MB/s
 * </pre>
 *
 * <p>百分比是<b>字节级实时进度</b>（不是按曲目数跳变），所以能看到 31.2%、57.3% 这种值。
 * 下载会话用 {@link AudioTransfer#beginByteSession} 开，刻录转码会话没有字节总量，
 * 会退回按曲目数算。
 */
public final class DownloadHud {
	private DownloadHud() {
	}

	private static final int BAR_W = 200;
	private static final int BAR_H = 6;

	public static void initialize() {
		HudRenderCallback.EVENT.register((graphics, tickDelta) -> render(graphics));
	}

	private static void render(GuiGraphics graphics) {
		// 没有进行中的传输就不显示
		if (!AudioTransfer.hasActiveTransfer()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.options.hideGui || mc.player == null) {
			return;
		}
		// 有界面开着（比如选歌/刻录界面）时交给界面自己画，
		// 否则会和界面里那份进度条同时出现，变成上下两条。
		if (mc.screen != null) {
			return;
		}

		int screenW = mc.getWindow().getGuiScaledWidth();
		drawProgress(graphics, mc, screenW / 2, 10);
	}

	/**
	 * 画三行进度（HUD 和选歌界面共用）。
	 *
	 * @param cx 水平中心
	 * @param top 第一行的 y
	 */
	static void drawProgress(GuiGraphics graphics, Minecraft mc, int cx, int top) {
		float pct = AudioTransfer.progressPercentFloat();
		int total = AudioTransfer.sessionTotal();
		int done = AudioTransfer.sessionDone();

		int x = cx - BAR_W / 2;
		int y = top;

		// ---- 第一行：已完成曲目数（有曲目信息时才显示） ----
		if (total > 0) {
			graphics.drawCenteredString(mc.font,
					Component.literal("已完成 " + Math.min(done, total) + " / " + total + " 首")
							.withStyle(ChatFormatting.WHITE),
					cx, y, 0xFFFFFF);
			y += 12;
		}

		// ---- 第二行：总进度条 ----
		graphics.fill(x, y, x + BAR_W, y + BAR_H, 0xFF333333);
		graphics.fill(x, y, x + (int) (BAR_W * pct / 100f), y + BAR_H, 0xFF55FF55);
		y += BAR_H + 4;

		// ---- 第三行：百分比 + 速度 ----
		String pctText = String.format("%.1f%%", pct);
		double bps = AudioTransfer.bytesPerSecond();
		String line = bps > 0
				? pctText + "   " + formatSpeed(bps)
				: pctText;
		graphics.drawCenteredString(mc.font,
				Component.literal(line).withStyle(ChatFormatting.GRAY),
				cx, y, 0xAAAAAA);
	}

	/** 12.3 MB/s / 820 KB/s / -- */
	private static String formatSpeed(double bytesPerSec) {
		if (bytesPerSec < 512) {
			return "--";      // 太慢（或还没收到第二块），不显示 0 KB/s 这种无意义的值
		}
		if (bytesPerSec >= 1024 * 1024) {
			return String.format("%.2f MB/s", bytesPerSec / (1024 * 1024));
		}
		return String.format("%.0f KB/s", bytesPerSec / 1024);
	}
}
