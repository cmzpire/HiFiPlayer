package com.yourname.myfabricmod.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.JukeboxSong;
import net.minecraft.world.item.JukeboxSongPlayer;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import com.yourname.myfabricmod.AudioBroadcast;
import com.yourname.myfabricmod.DiscData;
import com.yourname.myfabricmod.JukeboxSyncGate;
import com.yourname.myfabricmod.ModItems;
import com.yourname.myfabricmod.MyFabricMod;
import com.yourname.myfabricmod.net.JukeboxAudioPayload;

/**
 * 唱片机播放起止 -> 通知附近玩家去播/停本地音频。
 *
 * 关键点：JukeboxSongPlayer.play/stop 是【服务端】逻辑，
 * 所以这个 mixin 必须注册在 common 的 mixins.json（两端都应用）。
 */
@Mixin(JukeboxSongPlayer.class)
public class JukeboxSongPlayerMixin {
	@Shadow
	@Final
	private BlockPos blockPos;

	@Inject(method = "play", at = @At("HEAD"))
	private void myfabricmod$onPlay(LevelAccessor level, Holder<JukeboxSong> song, CallbackInfo ci) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return;
		}
		BlockEntity be = serverLevel.getBlockEntity(this.blockPos);
		if (!(be instanceof JukeboxBlockEntity jukebox)) {
			return;
		}

		ItemStack stack = jukebox.getTheItem();
		DiscData data = ModItems.getDiscData(stack);

		if (data == null || data.isEmpty()) {
			// 换成了原版唱片：我们的音频必须停
			AudioBroadcast.stop(serverLevel, this.blockPos);
			return;
		}

		MyFabricMod.LOGGER.info("[{}] server: jukebox at {} starts disc '{}' ({} tracks)",
				MyFabricMod.MOD_ID, this.blockPos, data.displayName(), data.size());

		// 走同步发令枪：客户端先下载，所有人都就绪后统一开始
		AudioBroadcast.markPlaying(serverLevel, this.blockPos, data);
		JukeboxSyncGate.begin(serverLevel, this.blockPos, data);
	}

	@Inject(method = "stop", at = @At("HEAD"))
	private void myfabricmod$onStop(LevelAccessor level, BlockState state, CallbackInfo ci) {
		JukeboxSyncGate.end(this.blockPos);
		AudioBroadcast.stop(level, this.blockPos);
	}
}
