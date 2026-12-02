package com.yourname.myfabricmod.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.yourname.myfabricmod.AudioBroadcast;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 唱片被换掉时停止自定义音频。
 *
 * 覆盖两种操作：
 *   - 弹出唱片（setTheItem(EMPTY)）
 *   - 直接换成原版唱片
 * 这两种情况原版要么不调 stop()，要么调了 play() 但走不到我们的分支。
 */
@Mixin(JukeboxBlockEntity.class)
public class JukeboxBlockEntityMixin {
	@Inject(method = "setTheItem", at = @At("HEAD"))
	private void myfabricmod$onSetItem(ItemStack stack, CallbackInfo ci) {
		JukeboxBlockEntity self = (JukeboxBlockEntity) (Object) this;
		ItemStack old = self.getTheItem();

		boolean wasCustom = AudioBroadcast.isCustomDisc(old);
		boolean nowCustom = AudioBroadcast.isCustomDisc(stack);

		if (wasCustom && !nowCustom) {
			MyFabricMod.LOGGER.info("[{}] jukebox item replaced by {}", MyFabricMod.MOD_ID, stack.getItem());
			AudioBroadcast.stopFromBlockEntity(self);
		}
	}
}
