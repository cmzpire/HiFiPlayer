package com.yourname.myfabricmod.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.yourname.myfabricmod.AudioBroadcast;
import com.yourname.myfabricmod.MyFabricMod;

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