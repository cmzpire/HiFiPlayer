package com.yourname.myfabricmod;

import java.util.List;
import java.util.function.Function;

import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.EitherHolder;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.JukeboxPlayable;

/**
 *   1) 物品必须绑定 registryKey（settings.setId(key)），否则进不了创造模式物品栏、也找不到模型；
 */
public final class ModItems {
	private ModItems() {
	}

	public static final Item BLANK_DISC = register("blank_disc", Item::new, new Item.Properties());

	public static final Item CUSTOM_DISC = register("custom_disc", Item::new, new Item.Properties());

	public static final String PLACEHOLDER_SONG = "custom_disc";

	public static Item register(String name, Function<Item.Properties, Item> itemFactory, Item.Properties settings) {
		ResourceKey<Item> itemKey = ResourceKey.create(Registries.ITEM, MyFabricMod.id(name));
		// 1.21 的 Item.Properties 没有 setId（1.21.2+ 才引入），不绑定 registryKey
		Item item = itemFactory.apply(settings);
		return Registry.register(BuiltInRegistries.ITEM, itemKey, item);
	}

	public static ItemStack makeCustomDisc(List<DiscData.Track> tracks) {
		// 用注册表直接查物品：避免静态字段在异常初始化顺序下变成 air
		Item discItem = BuiltInRegistries.ITEM.get(MyFabricMod.id("custom_disc"));
		if (discItem == net.minecraft.world.item.Items.AIR) {
			MyFabricMod.LOGGER.error("[{}] custom_disc is AIR in registry (static={})",
					MyFabricMod.MOD_ID, CUSTOM_DISC);
			return ItemStack.EMPTY;
		}
		ItemStack stack = new ItemStack(discItem);
		DiscData data = new DiscData(List.copyOf(tracks));
		stack.set(DiscData.TYPE, data);

		// 默认名：第一首歌
		stack.set(DataComponents.CUSTOM_NAME,
				Component.literal(data.displayName()).withStyle(ChatFormatting.WHITE));

		// 挂 jukebox_playable，原版唱片机才肯收这张唱片（指向占位 song）
		ResourceKey<net.minecraft.world.item.JukeboxSong> songKey =
				ResourceKey.create(Registries.JUKEBOX_SONG, MyFabricMod.id(PLACEHOLDER_SONG));
		stack.set(DataComponents.JUKEBOX_PLAYABLE,
				new JukeboxPlayable(new EitherHolder<>(songKey), true));
		return stack;
	}

	public static DiscData getDiscData(ItemStack stack) {
		return stack.get(DiscData.TYPE);
	}

	public static boolean isCustomDisc(ItemStack stack) {
		DiscData d = getDiscData(stack);
		return d != null && !d.isEmpty();
	}

	public static void initialize() {
		DiscData.initialize();

		ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.INGREDIENTS).register(entries -> {
			entries.accept(BLANK_DISC);
			entries.accept(CUSTOM_DISC);
		});

		MyFabricMod.LOGGER.info("[{}] items registered: blank={} custom={} customIsAir={}",
				MyFabricMod.MOD_ID, BLANK_DISC, CUSTOM_DISC, CUSTOM_DISC == net.minecraft.world.item.Items.AIR);
	}

}