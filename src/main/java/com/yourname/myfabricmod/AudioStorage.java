package com.yourname.myfabricmod;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

public final class AudioStorage {
	private AudioStorage() {
	}

	private static final String PART_SUFFIX = ".part";

	private static final Map<String, Integer> UPLOAD_PROGRESS = new ConcurrentHashMap<>();

	public static Path audioDir(MinecraftServer server) {
		Path dir = server.getWorldPath(LevelResource.ROOT).resolve("hifiplayer").resolve("audio");
		try {
			Files.createDirectories(dir);
		} catch (IOException ignored) {
		}
		return dir;
	}

	private static boolean validId(String songId) {
		if (songId == null || songId.isBlank() || songId.length() > 64) {
			return false;
		}
		for (int i = 0; i < songId.length(); i++) {
			char c = songId.charAt(i);
			boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
			if (!ok) {
				return false;
			}
		}
		return true;
	}

	private static String safeExt(String ext) {
		if (ext == null) {
			return "bin";
		}
		String e = ext.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
		return e.isEmpty() || e.length() > 5 ? "bin" : e;
	}

	public static Path finalPath(MinecraftServer server, String songId) {
		if (!validId(songId)) {
			return null;
		}
		for (String ext : new String[] {"flac", "mp3", "ogg", "wav", "m4a"}) {
			Path p = audioDir(server).resolve(songId + "." + ext);
			if (Files.isRegularFile(p)) {
				return p;
			}
		}
		return null;
	}

	public static boolean has(MinecraftServer server, String songId) {
		return finalPath(server, songId) != null;
	}

	public static synchronized boolean writeChunk(MinecraftServer server, String songId, String ext,
			int total, int offset, byte[] data) {
		if (!validId(songId) || total <= 0 || offset < 0 || data == null) {
			return false;
		}

		Path part = audioDir(server).resolve(songId + PART_SUFFIX);
		try {
			if (offset == 0) {
				Files.deleteIfExists(part);
				UPLOAD_PROGRESS.put(songId, 0);
			}
			try (OutputStream out = Files.newOutputStream(part,
					java.nio.file.StandardOpenOption.CREATE,
					java.nio.file.StandardOpenOption.APPEND)) {
				out.write(data);
			}
			int written = offset + data.length;
			UPLOAD_PROGRESS.put(songId, written);

			if (written >= total) {
				Path target = audioDir(server).resolve(songId + "." + safeExt(ext));
				Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
				UPLOAD_PROGRESS.remove(songId);
				MyFabricMod.LOGGER.info("[{}] audio received: {} ({} KB)",
						MyFabricMod.MOD_ID, target.getFileName(), Math.round(total / 1024.0));
			}
			return true;
		} catch (IOException e) {
			MyFabricMod.LOGGER.warn("[{}] audio write failed for {}: {}",
					MyFabricMod.MOD_ID, songId, e.toString());
			return false;
		}
	}

	public static int progress(String songId) {
		return UPLOAD_PROGRESS.getOrDefault(songId, 0);
	}
}