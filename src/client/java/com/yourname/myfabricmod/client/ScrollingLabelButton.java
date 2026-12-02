package com.yourname.myfabricmod.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * 一行歌曲按钮：左侧固定「勾选标记 + 序号」，右侧歌名超宽时滚动。
 *
 * 序号和勾选标记**不参与滚动**，否则歌名一滚就找不到自己点的是第几首。
 */
public class ScrollingLabelButton extends Button {
	/** 勾选标记占用宽度 */
	private static final int MARK_W = 10;
	/** 序号占用宽度（"99. " 大概 18px） */
	private static final int INDEX_W = 20;

	private static final float SPEED = 2.5f;
	private static final float END_PAUSE_SECONDS = 5.0f;
	private static final float START_PAUSE_SECONDS = 2.5f;
	private static final int GAP = 32;

	private static final String CHECK_MARK = "\u2713";

	private final String indexText;
	private final String titleText;
	private final int textColor;
	private final boolean checked;

	private float scroll;
	private float pauseLeft = START_PAUSE_SECONDS;

	public ScrollingLabelButton(int x, int y, int width, int height,
			String indexText, String titleText, boolean checked, int textColor, OnPress onPress) {
		super(x, y, width, height, Component.empty(), onPress, Button.DEFAULT_NARRATION);
		this.indexText = indexText;
		this.titleText = titleText;
		this.checked = checked;
		this.textColor = textColor;
		this.setTooltip(Tooltip.create(Component.literal(
				(checked ? CHECK_MARK + " " : "") + indexText + " " + titleText)));
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		super.renderWidget(graphics, mouseX, mouseY, delta);

		var font = Minecraft.getInstance().font;
		int textY = this.getY() + (this.getHeight() - 8) / 2;

		// ---- 固定区：勾选标记 + 序号 ----
		int x = this.getX() + 3;
		if (checked) {
			graphics.drawString(font, CHECK_MARK, x, textY, 0x55FF55, true);
		}
		// 序号用亮黄 + 阴影：之前的 0x777777 和灰色按钮背景撞色，几乎看不见
		graphics.drawString(font, indexText, x + MARK_W, textY, 0xFFFF55, true);

		// ---- 滚动区：只有歌名 ----
		int textX = x + MARK_W + INDEX_W;
		int innerWidth = this.getX() + this.getWidth() - 3 - textX;
		int textWidth = font.width(titleText);

		// 不超宽，或者鼠标没放上来 → 静态显示，不滚动。
		// 这样整页列表是静止的，只有悬停的那一条才会动，不会被一堆滚动的字晃花眼。
		// 注意：静态显示也必须裁剪，否则超长标题会画到按钮外面去。
		if (textWidth <= innerWidth || !this.isHovered()) {
			scroll = 0f;
			pauseLeft = START_PAUSE_SECONDS;
			graphics.enableScissor(textX - 1, this.getY() + 1,
					this.getX() + this.getWidth() - 2, this.getY() + this.getHeight() - 1);
			graphics.drawString(font, titleText, textX, textY, textColor, false);
			graphics.disableScissor();
			return;
		}

		float span = textWidth + GAP;

		if (pauseLeft > 0f) {
			pauseLeft -= delta;
			scroll = 0f;
		} else {
			scroll += delta * SPEED;
			if (scroll >= span) {
				scroll = 0f;
				pauseLeft = END_PAUSE_SECONDS;
			}
		}

		int sx = (int) (textX - scroll);
		graphics.enableScissor(textX - 1, this.getY() + 1,
				this.getX() + this.getWidth() - 2, this.getY() + this.getHeight() - 1);
		graphics.drawString(font, titleText, sx, textY, textColor, false);
		graphics.drawString(font, titleText, (int) (sx + span), textY, textColor, false);
		graphics.disableScissor();
	}
}
