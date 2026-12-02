package com.yourname.myfabricmod.mixin;

import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.yourname.myfabricmod.AudioBroadcast;
import com.yourname.myfabricmod.MyFabricMod;

/**
 * 唱片机被破坏时停止自定义音频。
 *
 * 方块被挖掉时 JukeboxSongPlayer.stop() 完全不会被调用（BlockEntity 直接移除），
 * 所以必须挂在 BlockEntity.setRemoved 上，否则声音会一直响。
 */
@Mixin(BlockEntity.class)
public class BlockEntityMixin {
	@Inject(method = "setRemoved", at = @At("HEAD"))
	private void myfabricmod$onSetRemoved(CallbackInfo ci) {
		if ((Object) this instanceof JukeboxBlockEntity jukebox) {
			if (AudioBroadcast.isCustomDisc(jukebox.getTheItem())) {
				MyFabricMod.LOGGER.info("[{}] jukebox removed, stopping audio", MyFabricMod.MOD_ID);
				AudioBroadcast.stopFromBlockEntity(jukebox);
			}
		}
	}
}
