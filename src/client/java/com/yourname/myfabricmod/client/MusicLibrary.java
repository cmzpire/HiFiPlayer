package com.yourname.myfabricmod.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import net.fabricmc.loader.api.FabricLoader;

public final class MusicLibrary {
	public static final int MAX_TRACKS = 20;

	private static final String[] SUPPORTED = { ".mp3", ".flac" };

	public static Path gameDir() {
		return FabricLoader.getInstance().getGameDir();
	}

	public static Path musicDir() {
		return gameDir().resolve("HiFi List");
	}

	public static Path songsDir() {
		return gameDir().resolve("HiFi Downloads");
	}

	public static void ensureDirs() {
		try {
			Files.createDirectories(musicDir());
			Files.createDirectories(songsDir());

		} catch (IOException e) {
			MyFabricModLog.warn("cannot create music dirs: " + e);
		}
	}

	public static List<Path> scan() {
		Path dir = musicDir();
		try {
			Files.createDirectories(dir);
		} catch (IOException e) {
			return List.of();
		}
		try (Stream<Path> stream = Files.list(dir)) {
			return stream
					.filter(Files::isRegularFile)
					.filter(p -> {
						String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
						for (String ext : SUPPORTED) {
							if (n.endsWith(ext)) {
								return true;
							}
						}
						return false;
					})
					.sorted(MusicLibrary::compareByAlbumThenTrack)
					.toList();
		} catch (IOException e) {
			return List.of();
		}
	}

	public static Path convert(Path source) throws IOException, InterruptedException {
		Files.createDirectories(songsDir());

		String hash = Integer.toHexString(source.getFileName().toString().hashCode());
		Path target = songsDir().resolve(hash + ".ogg");

		if (Files.exists(target) && Files.getLastModifiedTime(target).toMillis()
				>= Files.getLastModifiedTime(source).toMillis()) {
			return target;
		}

		String ffmpeg = findFfmpeg();
		if (ffmpeg == null) {
			throw new IOException("ffmpeg not found in PATH");
		}

		Process p = new ProcessBuilder(
				ffmpeg, "-y", "-loglevel", "error",
				"-i", source.toAbsolutePath().toString(),
				"-vn", "-c:a", "libvorbis", "-q:a", "5",
				target.toAbsolutePath().toString())
				.redirectErrorStream(true)
				.start();

		String output;
		try (InputStream in = p.getInputStream()) {
			output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		if (!p.waitFor(180, TimeUnit.SECONDS)) {
			p.destroyForcibly();
			throw new IOException("ffmpeg timeout");
		}
		if (p.exitValue() != 0 || !Files.exists(target)) {
			throw new IOException("ffmpeg failed: " + output.strip());
		}
		return target;
	}

	public static int probeSeconds(Path file) {
		String ffprobe = findOnPath("ffprobe");
		if (ffprobe != null) {
			try {
				Process p = new ProcessBuilder(ffprobe, "-v", "error",
						"-show_entries", "format=duration",
						"-of", "default=noprint_wrappers=1:nokey=1",
						file.toAbsolutePath().toString())
						.redirectErrorStream(true)
						.start();
				String out;
				try (InputStream in = p.getInputStream()) {
					out = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
				}
				if (p.waitFor(15, TimeUnit.SECONDS) && p.exitValue() == 0) {
					return (int) Math.ceil(Double.parseDouble(out));
				}
			} catch (Exception ignored) {
			}
		}

		String ffmpeg = findFfmpeg();
		if (ffmpeg == null) {
			return 60;
		}
		try {
			Process p = new ProcessBuilder(ffmpeg, "-hide_banner", "-i",
					file.toAbsolutePath().toString())
					.redirectErrorStream(true)
					.start();
			String out;
			try (InputStream in = p.getInputStream()) {
				out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
			p.waitFor(15, TimeUnit.SECONDS);
			java.util.regex.Matcher m = java.util.regex.Pattern
					.compile("Duration:\\s*(\\d+):(\\d+):(\\d+(?:\\.\\d+)?)")
					.matcher(out);
			if (m.find()) {
				int h = Integer.parseInt(m.group(1));
				int min = Integer.parseInt(m.group(2));
				double s = Double.parseDouble(m.group(3));
				return (int) Math.ceil(h * 3600 + min * 60 + s);
			}
		} catch (Exception ignored) {
		}
		return 60;
	}

	public static String findFfmpeg() {
		return findOnPath("ffmpeg");
	}

	private static String findOnPath(String exe) {
		String pathVar = System.getenv("PATH");
		if (pathVar == null) {
			return null;
		}
		String name = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? exe + ".exe" : exe;
		List<String> candidates = new ArrayList<>();
		for (String dir : pathVar.split(java.io.File.pathSeparator)) {
			if (!dir.isBlank()) {
				candidates.add(dir);
			}
		}
		for (String dir : candidates) {
			Path p = Path.of(dir).resolve(name);
			if (Files.isExecutable(p)) {
				return p.toAbsolutePath().toString();
			}
		}
		return null;
	}

	public static String titleOf(Path source) {
		String n = source.getFileName().toString();
		int dot = n.lastIndexOf('.');
		return dot > 0 ? n.substring(0, dot) : n;
	}

	public static String idOf(Path source) {
		return Integer.toHexString(source.getFileName().toString().hashCode());
	}

	private static final class MyFabricModLog {
		static void warn(String msg) {
			com.yourname.myfabricmod.MyFabricMod.LOGGER.warn(msg);
		}
	}

	public static Path findById(String songId) {
		if (songId == null || songId.isBlank()) {
			return null;
		}
		// 1) 刻录时生成的本地播放副本（OGG 160kbps，已是 16bit 44.1k 立体声）
		//    注意：这里必须优先 .ogg —— 如果退回 HiFi List 的原始文件，
		for (String ext : new String[] {".ogg", ".wav"}) {
			Path local = songsDir().resolve(songId + ext);
			if (Files.isRegularFile(local)) {
				return local;
			}
		}
		// 2) HiFi List 里的原始文件
		for (Path p : scanAll()) {
			if (idOf(p).equals(songId)) {
				return p;
			}
		}
		// 3) 从服务端下载的缓存
		return AudioTransfer.findCached(songId);
	}

	public static java.util.List<Path> scanAll() {
		Path dir = musicDir();
		try {
			Files.createDirectories(dir);
		} catch (IOException e) {
			return java.util.List.of();
		}
		try (Stream<Path> stream = Files.list(dir)) {
			return stream
					.filter(Files::isRegularFile)
					.filter(p -> {
						String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
						for (String ext : SUPPORTED) {
							if (n.endsWith(ext)) {
								return true;
							}
						}
						return false;
					})
					.sorted(MusicLibrary::compareByAlbumThenTrack)
					.toList();
		} catch (IOException e) {
			return java.util.List.of();
		}
	}
	private static final java.util.Map<String, String[]> TAG_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * <p>和界面列表用的是同一套规则（{@link #compareByAlbumThenTrack}），
	 */
	public static void sortByAlbumOrder(java.util.List<Path> list) {
		list.sort(MusicLibrary::compareByAlbumThenTrack);
	}

	private static int compareByAlbumThenTrack(Path a, Path b) {
		String[] ta = tags(a);
		String[] tb = tags(b);

		String albumA = ta[0] == null || ta[0].isBlank() ? "\uFFFF" : ta[0];
		String albumB = tb[0] == null || tb[0].isBlank() ? "\uFFFF" : tb[0];
		int c = albumA.compareToIgnoreCase(albumB);
		if (c != 0) {
			return c;
		}

		int na = parseTrackNo(ta[1]);
		int nb = parseTrackNo(tb[1]);
		if (na != nb) {
			return Integer.compare(na, nb);
		}

		return a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString());
	}

	private static int parseTrackNo(String s) {
		if (s == null || s.isBlank()) {
			return 9999;
		}
		String head = s.contains("/") ? s.substring(0, s.indexOf('/')) : s;
		try {
			return Integer.parseInt(head.trim());
		} catch (NumberFormatException e) {
			return 9999;
		}
	}

	private static String[] tags(Path file) {
		String key = file.toAbsolutePath().toString();
		return TAG_CACHE.computeIfAbsent(key, k -> readTags(file));
	}

	private static String[] readTags(Path file) {
		String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
		if (n.endsWith(".flac")) {
			try (java.io.InputStream in = Files.newInputStream(file)) {
				org.jflac.FLACDecoder dec = new org.jflac.FLACDecoder(in);
				org.jflac.metadata.Metadata[] md = dec.readMetadata();
				for (org.jflac.metadata.Metadata m : md) {
					if (m instanceof org.jflac.metadata.VorbisComment vc) {
						return new String[] {
								firstOf(vc.getCommentByName("ALBUM")),
								firstOf(vc.getCommentByName("TRACKNUMBER"))
						};
					}
				}
			} catch (Exception ignored) {
			}
			return new String[] {null, null};
		}
		if (n.endsWith(".mp3")) {
			return readMp3Tags(file);
		}
		return new String[] {null, null};
	}

	// ================================================================================================

	private static String[] readMp3Tags(Path file) {
		try (var in = Files.newInputStream(file)) {
			byte[] header = in.readNBytes(10);
			if (header.length < 10
					|| header[0] != 'I' || header[1] != 'D' || header[2] != '3') {
				return new String[] {null, null};   // 没有 ID3v2
			}
			int ver = header[3] & 0xFF;
			// ID3v2 头长度是「同步安全整数」（每字节只用低 7 位）
			int size = ((header[6] & 0x7F) << 21) | ((header[7] & 0x7F) << 14)
					| ((header[8] & 0x7F) << 7) | (header[9] & 0x7F);
			if (size <= 0 || size > 4_000_000) {
				return new String[] {null, null};
			}
			byte[] body = in.readNBytes(size);
			if (body.length < 10) {
				return new String[] {null, null};
			}

			String album = null;
			String track = null;
			int pos = 0;
			while (pos + 10 <= body.length) {
				// 帧 ID（4 字节 ASCII）；遇到 0 说明进入 padding
				int c0 = body[pos] & 0xFF;
				if (c0 == 0) {
					break;
				}
				String frameId = new String(body, pos, 4,
						java.nio.charset.StandardCharsets.ISO_8859_1);

				int frameSize;
				if (ver >= 4) {
					// v2.4：同步安全整数
					frameSize = ((body[pos + 4] & 0x7F) << 21) | ((body[pos + 5] & 0x7F) << 14)
							| ((body[pos + 6] & 0x7F) << 7) | (body[pos + 7] & 0x7F);
				} else {
					// v2.2 / v2.3：普通 32 位大端
					frameSize = ((body[pos + 4] & 0xFF) << 24) | ((body[pos + 5] & 0xFF) << 16)
							| ((body[pos + 6] & 0xFF) << 8) | (body[pos + 7] & 0xFF);
				}

				int dataStart = pos + 10;
				if (frameSize <= 0 || dataStart + frameSize > body.length) {
					break;
				}
				if ("TALB".equals(frameId)) {
					album = decodeId3Text(body, dataStart, frameSize);
				} else if ("TRCK".equals(frameId)) {
					track = decodeId3Text(body, dataStart, frameSize);
				}
				pos = dataStart + frameSize;
			}
			return new String[] {album, track};
		} catch (Exception e) {
			return new String[] {null, null};
		}
	}

	private static String decodeId3Text(byte[] b, int off, int len) {
		if (len < 1) {
			return null;
		}
		int enc = b[off] & 0xFF;
		int start = off + 1;
		int length = len - 1;
		try {
			String s = switch (enc) {
				case 0 -> new String(b, start, length, java.nio.charset.StandardCharsets.ISO_8859_1);
				case 1 -> new String(b, start, length, java.nio.charset.StandardCharsets.UTF_16);
				case 2 -> new String(b, start, length, java.nio.charset.StandardCharsets.UTF_16BE);
				case 3 -> new String(b, start, length, java.nio.charset.StandardCharsets.UTF_8);
				default -> null;
			};
			return s == null ? null : s.replace("\u0000", "").strip();
		} catch (Exception e) {
			return null;
		}
	}

	private static String firstOf(String[] arr) {
		return arr == null || arr.length == 0 ? null : arr[0];
	}

}