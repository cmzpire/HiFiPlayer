package com.yourname.myfabricmod.client;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.state.BlockState;

import com.yourname.myfabricmod.ModItems;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 客户端事件：
 * <ol>
 *   <li>手持空白唱片右键唱片机 → 打开选歌界面</li>
 *   <li>每 tick 按玩家位置更新音频的距离衰减</li>
 *   <li>刻录期间玩家死亡 → 立即中断刻录</li>
 * </ol>
 */
public final class ClientEvents {
	private ClientEvents() {
	}

	/** 上一 tick 是否在世界里，用于识别「退出世界回主菜单」 */
	private static boolean wasInWorld = false;

	public static void initialize() {
		UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
			if (!world.isClientSide()) {
				return InteractionResult.PASS;
			}
			ItemStack stack = player.getItemInHand(hand);
			if (!stack.is(ModItems.BLANK_DISC)) {
				return InteractionResult.PASS;
			}
			BlockState state = world.getBlockState(hitResult.getBlockPos());
			if (!(state.getBlock() instanceof JukeboxBlock)) {
				return InteractionResult.PASS;
			}

			MyFabricMod.LOGGER.debug("[{}] opening song picker", MyFabricMod.MOD_ID);
			Minecraft.getInstance().setScreen(new SongPickerScreen());
			return InteractionResult.SUCCESS;
		});

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			// 回到主菜单（level == null）时停掉全部音频。
			// DISCONNECT 事件在某些退出路径上不触发，这里是从世界状态兜底。
			boolean inWorld = client.level != null;
			if (wasInWorld && !inWorld) {
				MyFabricMod.LOGGER.info("[{}] left world: stopping all audio", MyFabricMod.MOD_ID);
				DiscAudioPlayer.stopAll();
				// 退出世界时若还在刻录，也一并中断
				if (DiscBurner.isBurning()) {
					DiscBurner.cancel();
				}
			}
			wasInWorld = inWorld;

			// 下载停滞后自动重试
			AudioTransfer.tick();
			JukeboxAudioReceiver.tick();

			// 跟随游戏暂停状态（ESC 菜单），和原版唱片机行为一致
			OpenAlDiscPlayer.setPaused(client.isPaused());

			if (client.player == null) {
				return;
			}

			// 刻录期间玩家死亡 → 立即中断，不再继续转码/上传
			if (DiscBurner.isBurning() && client.player.isDeadOrDying()) {
				MyFabricMod.LOGGER.info("[{}] player died while burning, cancelling",
						MyFabricMod.MOD_ID);
				DiscBurner.cancel();
				// 关掉选歌界面，让玩家看到死亡界面
				if (client.screen instanceof SongPickerScreen) {
					client.setScreen(null);
				}
			}

			DiscAudioPlayer.updateListener(client.player.getEyePosition(), client.player.getLookAngle());
		});
	}
}
