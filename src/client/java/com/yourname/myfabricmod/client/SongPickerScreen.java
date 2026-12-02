package com.yourname.myfabricmod.client;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 选歌界面。
 *
 * 布局策略（重点是别让底栏压住列表）：
 *   标题 12、状态行 28、列表从 44 开始、底栏固定在 height-28。
 *   每行 16px（按钮 14 + 间距 2），行数 = 可用高度 / 16，最多 8 行 = 16 首/页。
 *   窗口高时给满 8 行，窗口矮时自动少给几行（多翻两页），保证永远不重叠。
 */
public class SongPickerScreen extends Screen {
	private static final int COLS = 2;
	/** 希望达到的行数（8 行 x 2 列 = 16 首/页） */
	private static final int MAX_ROWS = 12;
	private static final int BTN_W = 168;
	private static final int BTN_H = 14;
	private static final int ROW_H = BTN_H + 2;
	private static final int GAP = 4;

	private static final int TITLE_Y = 10;
	private static final int STATUS_Y = 26;
	private static final int LIST_Y = 42;

	private final Set<Path> selected = new LinkedHashSet<>();
	private List<Path> songs = List.of();
	private int page = 0;

	/** 本次 init 实际使用的行数/每页数量 */
	private int rows = MAX_ROWS;
	private int pageSize = MAX_ROWS * COLS;

	private Component status = Component.empty();
	private int statusColor = 0xFFFFFF;
	private Button burnButton;

	public SongPickerScreen() {
		super(Component.translatable("text.hifiplayer.picker_title"));
	}

	@Override
	protected void init() {
		songs = MusicLibrary.scan();
		selected.retainAll(songs);

		// 动态行数：底栏固定在 height-28，扣掉标题区和底栏后能放几行就放几行
		int barY = this.height - 28;
		int available = barY - LIST_Y - 4;
		rows = Math.max(2, Math.min(MAX_ROWS, available / ROW_H));
		pageSize = rows * COLS;

		if (songs.isEmpty()) {
			status = Component.translatable("text.hifiplayer.no_songs");
			statusColor = 0xFF5555;
			addRenderableWidget(Button.builder(Component.literal("OK"), b -> this.onClose())
					.bounds(this.width / 2 - 50, this.height / 2, 100, 20)
					.build());
			return;
		}

		int pages = Math.max(1, (songs.size() + pageSize - 1) / pageSize);
		if (page >= pages) {
			page = pages - 1;
		}

		int totalW = COLS * BTN_W + (COLS - 1) * GAP;
		int startX = (this.width - totalW) / 2;

		int from = page * pageSize;
		int to = Math.min(songs.size(), from + pageSize);

		for (int i = from; i < to; i++) {
			Path song = songs.get(i);
			int idx = i - from;
			int col = idx % COLS;
			int row = idx / COLS;
			int x = startX + col * (BTN_W + GAP);
			int y = LIST_Y + row * ROW_H;

			boolean picked = selected.contains(song);
			String index = (i + 1) + ".";
			String title = MusicLibrary.titleOf(song);
			// 未选中的标题从 0xAAAAAA 提到 0xFFFFFF：灰色按钮上更容易读
			int color = picked ? 0x55FF55 : 0xFFFFFF;
			addRenderableWidget(new ScrollingLabelButton(x, y, BTN_W, BTN_H, index, title, picked,
					color, b -> toggle(song)));
		}

		// ---- 底栏：固定在 height-28，绝不会压到列表 ----
		int prevW = 36;
		int nextW = 36;
		int burnW = 116;
		int cancelW = 64;
		int barW = prevW + nextW + burnW + cancelW + GAP * 3;
		int bx = (this.width - barW) / 2;

		final int curPage = page;
		final int totalPages = pages;
		addRenderableWidget(Button.builder(Component.literal("<"), b -> changePage(curPage - 1))
				.bounds(bx, barY, prevW, 18).build()).active = page > 0;
		burnButton = addRenderableWidget(Button.builder(burnLabel(), b -> burn())
				.bounds(bx + prevW + GAP, barY, burnW, 18).build());
		addRenderableWidget(Button.builder(Component.literal(">"), b -> changePage(curPage + 1))
				.bounds(bx + prevW + burnW + GAP * 2, barY, nextW, 18).build())
				.active = page < totalPages - 1;
		addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> this.onClose())
				.bounds(bx + prevW + burnW + nextW + GAP * 3, barY, cancelW, 18).build());

		refreshBurn();
	}

	private void changePage(int target) {
		page = Math.max(0, target);
		refreshUi();
	}

	private void toggle(Path song) {
		if (selected.contains(song)) {
			selected.remove(song);
		} else {
			if (selected.size() >= DiscData.MAX_TRACKS) {
				status = Component.translatable("text.hifiplayer.too_many", DiscData.MAX_TRACKS)
						.withStyle(ChatFormatting.RED);
				statusColor = 0xFF5555;
				return;
			}
			selected.add(song);
		}
		status = Component.empty();
		refreshUi();
	}

	private void refreshUi() {
		this.clearWidgets();
		this.init();
	}

	private Component burnLabel() {
		if (selected.isEmpty()) {
			return Component.translatable("text.hifiplayer.burn");
		}
		return Component.translatable("text.hifiplayer.burn_n", selected.size());
	}

	private void refreshBurn() {
		if (burnButton != null) {
			burnButton.setMessage(burnLabel());
			burnButton.active = !selected.isEmpty();
		}
	}

	private void burn() {
		if (selected.isEmpty()) {
			return;
		}
		status = Component.translatable("text.hifiplayer.burning", selected.size())
				.withStyle(ChatFormatting.YELLOW);
		statusColor = 0xFFFF55;
		refreshBurn();

		DiscBurner.burnAsync(List.copyOf(selected),
				() -> {
					if (this.minecraft != null) {
						this.minecraft.setScreen(null);
					}
				},
				err -> {
					status = Component.translatable("text.hifiplayer.burn_failed", err);
					statusColor = 0xFF5555;
				});
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		super.render(graphics, mouseX, mouseY, delta);

		graphics.drawCenteredString(this.font, this.title, this.width / 2, TITLE_Y, 0xFFFFFF);

		int pages = Math.max(1, (songs.size() + pageSize - 1) / pageSize);

		// 这一行只画一个东西：有提示时显示提示，否则显示「已选/页码」。
		// 两者都画会叠在一起（就是截图里那团乱码）。
		if (status != Component.empty()) {
			graphics.drawCenteredString(this.font, status, this.width / 2, STATUS_Y, statusColor);
		} else {
			String info = "已选 " + selected.size() + "/" + DiscData.MAX_TRACKS
					+ "    第 " + (page + 1) + " / " + pages + " 页";
			graphics.drawCenteredString(this.font, Component.literal(info)
					.withStyle(ChatFormatting.YELLOW), this.width / 2, STATUS_Y, 0xFFFF55);
		}

		renderProgress(graphics);
	}

	@Override
	public boolean isPauseScreen() {
		return false;

	}
	/** ESC 等价于取消：刻录中按 ESC 会中断刻录并关闭界面 */
	@Override
	public boolean shouldCloseOnEsc() {
		return true;
	}

	/**
	 * 关闭界面。
	 *
	 * <p>刻录中关闭 = 取消刻录：设中断标志后立即关界面，
	 * 后台线程会在下一首歌开始前停下（正在转码的那一首会跑完，约 8~15 秒）。
	 */
	@Override
	public void onClose() {
		if (DiscBurner.isBurning()) {
			MyFabricMod.LOGGER.info("[{}] user cancelled burn from UI", MyFabricMod.MOD_ID);
			DiscBurner.cancel();
			AudioTransfer.endSession();
		}
		super.onClose();
	}
	/**
	 * 每 tick 同步「是否正在刻录」。
	 *
	 * 刻录期间要把选歌列表藏起来 —— 否则进度条会和歌曲按钮画在同一片区域，
	 * 变成截图里那种糊在一起的效果。底部按钮（翻页/刻录/Cancel）保持可见。
	 */
	@Override
	public void tick() {
		super.tick();
		// 只看「是否在刻录」，不再叠加 sessionTotal 判断。
		// 之前写成 isBurning() && sessionTotal > 0，而 sessionTotal 因为
		// beginSession 被拦截一直是 0，结果列表不隐藏、进度条直接压在列表上。
		boolean burning = DiscBurner.isBurning();
		for (net.minecraft.client.gui.components.events.GuiEventListener child : this.children()) {
			if (child instanceof ScrollingLabelButton) {
				((ScrollingLabelButton) child).visible = !burning;
			}
		}
	}

	/**
	 * 刻录/传输进度。
	 *
	 * 为什么不在 DownloadHud 里画：HUD 的渲染时机在 Screen 之前，会被这个界面完全盖住。
	 * 所以刻录期间要在这里自己画一份。
	 *
	 * 布局（居中在列表区域，刻录时列表已隐藏）：
	 *   已完成 3 / 8 首
	 *   ██████████░░░░░░░░░░
	 *   37%
	 */
	private void renderProgress(GuiGraphics graphics) {
		if (!DiscBurner.isBurning()) {
			return;
		}
		int total = AudioTransfer.sessionTotal();
		if (total <= 0) {
			return;
		}
		// 刻录时列表已隐藏，进度画在列表区域正中
		int listHeight = Math.max(1, rows) * ROW_H;
		int y = LIST_Y + Math.max(10, listHeight / 2 - 20);
		DownloadHud.drawProgress(graphics, this.minecraft, this.width / 2, y);
	}
}