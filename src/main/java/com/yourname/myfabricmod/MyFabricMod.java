package com.yourname.myfabricmod;

import net.fabricmc.api.ModInitializer;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class MyFabricMod implements ModInitializer {
	public static final String MOD_ID = "myfabricmod";

	// 建议用 mod id 作为 logger 名字，日志里能一眼看出是谁打的
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		// 服务端 / 通用初始化。客户端专属的东西放 client 入口点。
		ModSounds.initialize();
		ModItems.initialize();
		ModNetwork.initialize();

		LOGGER.info("[{}] initialized (HiFi Player)", MOD_ID);
	}

	/** 统一生成命名空间 id */
	public static ResourceLocation id(String path) {
		return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
	}
}
