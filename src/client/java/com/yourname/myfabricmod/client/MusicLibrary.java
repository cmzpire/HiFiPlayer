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

/**
 * 本地音乐库：扫描游戏目录下的 <b>HiFi List</b> 文件夹，
 * 用 ffmpeg 把选中的歌转成 ogg 放进 HiFi Downloads。
 *
 * 目录（都在 .minecraft 下）：
 *   HiFi List            玩家把自己想刻的歌放这里（mod 首次运行会自动创建）
 *   HiFi Downloads    转换产物，游戏播放的就是这里
 */
public final class MusicLibrary {
	public static final int MAX_TRACKS = 20;

	/**
	 * 允许放进 HiFi List 的源文件格式。
	 *
	 * 只收 MP3 / FLAC —— 它们会被转成 OGG 播放与分发。
	 * 不再接受 WAV（体积太大）和 OGG（本身就是成品，没必要再转）。
	 */
	private static final String[] SUPPORTED = { ".mp3", ".flac" };

	public static Path gameDir() {
		return FabricLoader.getInstance().getGameDir();
	}

	/** 玩家的歌曲目录：<游戏目录>/HiFi List */
	public static Path musicDir() {
		return gameDir().resolve("HiFi List");
	}

	/**
	 * 刻录/下载的成品音频目录：<游戏目录>/HiFi Downloads
	 *
	 * <p>和玩家的 <code>HiFi List</code>（素材）分开放，一眼能看出哪个是自己的歌、
	 * 哪个是 mod 生成的。
	 */
	public static Path songsDir() {
		return gameDir().resolve("HiFi Downloads");
	}

	/** 首次访问时创建目录，避免玩家找不到地方放歌 */
	public static void ensureDirs() {
		try {
			Files.createDirectories(musicDir());
			Files.createDirectories(songsDir());

		} catch (IOException e) {
			MyFabricModLog.warn("cannot create music dirs: " + e);
		}
	}

	/** 扫描 HiFi List，按文件名排序，最多 MAX_TRACKS 首 */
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

	/** 把源文件转成 ogg，返回最终 ogg 路径；失败抛 IOException */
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

	/** 读时长（秒）：优先 ffprobe，没有就用 ffmpeg -i 的输出解析 */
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

	/** UI 显示用标题：去掉扩展名 */
	public static String titleOf(Path source) {
		String n = source.getFileName().toString();
		int dot = n.lastIndexOf('.');
		return dot > 0 ? n.substring(0, dot) : n;
	}

	/** 稳定的歌曲 id（同一文件名永远一样） */
	public static String idOf(Path source) {
		return Integer.toHexString(source.getFileName().toString().hashCode());
	}

	/** 小工具：避免这个类直接依赖 MyFabricMod 造成循环 */
	private static final class MyFabricModLog {
		static void warn(String msg) {
			com.yourname.myfabricmod.MyFabricMod.LOGGER.warn(msg);
		}
	}

	/** 按歌曲 id 在 HiFi List 里找原始文件（id = 文件名的 hashCode 十六进制） */
	public static Path findById(String songId) {
		if (songId == null || songId.isBlank()) {
			return null;
		}
		// 1) 刻录时生成的本地播放副本（OGG 160kbps，已是 16bit 44.1k 立体声）
		//    注意：这里必须优先 .ogg —— 如果退回 HiFi List 的原始文件，
		//    可能是 24bit / 48kHz，播放器按 16bit 解就会变成噪声。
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

	/** 扫描全部可播放文件（不受 20 首展示上限影响） */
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
	/** 专辑/曲目号缓存，避免每次扫描都重读文件头 */
	private static final java.util.Map<String, String[]> TAG_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * 排序规则：
	 *   1) 专辑名首字母（不区分大小写）
	 *   2) 同一专辑内按 TRACKNUMBER
	 *   3) 再按文件名
	 * 没有专辑标签的文件排在最后。
	 */
	/**
	 * 按「专辑名 → 曲目号 → 文件名」原地排序。
	 *
	 * <p>和界面列表用的是同一套规则（{@link #compareByAlbumThenTrack}），
	 * 所以刻出来的唱片曲目顺序和玩家在列表里看到的顺序完全一致，
	 * 不受"谁先点选"的影响。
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

	/** 读 ALBUM / TRACKNUMBER（目前支持 FLAC 的 Vorbis comment） */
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
	//  MP3 的 ID3v2 标签解析（手写，不引额外依赖）
	// ================================================================================================

	/**
	 * 从 ID3v2 头里读 ALBUM(TALB) 和 TRACKNUMBER(TRCK)。
	 *
	 * <p>为什么手写：mod 里只有 mp3spi / jlayer 这些<b>解码</b>库，
	 * 没有任何 ID3 标签解析器。而排序完全依赖专辑名和曲目号，
	 * 读不到就退化成按文件名排，用户会看到"新增的歌全堆在最后"。
	 */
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

	/** ID3 文本帧：第 1 字节是编码，后面是文本 */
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