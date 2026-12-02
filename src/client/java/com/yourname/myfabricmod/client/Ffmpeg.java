package com.yourname.myfabricmod.client;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * ffmpeg 封装：负责 OGG 编码（刻录）与 OGG → PCM 解码（播放）。
 *
 * <h2>为什么必须借外部程序</h2>
 * Java 生态里只有 Vorbis <b>解码器</b>（JOrbis、stb_vorbis），没有可用的<b>编码器</b>。
 * 官方 libvorbis 是约 3 万行 C 代码，涉及 MDCT 变换、心理声学模型、码本训练、
 * 霍夫曼编码，移植到 Java 的工作量没有人做过。
 *
 * <h2>为什么播放也用它解</h2>
 * 实测本环境的 stb_vorbis native 绑定对正常的 OGG 会返回
 * {@code err=34 (invalid first page)}，而同一个文件 ffmpeg 和普通播放器都能播。
 * 既然 jar 里已经带了 ffmpeg，就让它把 OGG 解成裸 PCM 通过 stdout 交回来。
 *
 * <h2>ffmpeg 从哪来（三级查找）</h2>
 * <ol>
 *   <li><b>内置版</b>：jar 里带了 {@code /ffmpeg/ffmpeg.exe.gz}（约 30 MB），
 *       首次启动自动解压到 {@code <游戏目录>/myfabricmod/bin/ffmpeg.exe}</li>
 *   <li>系统 PATH 里的 {@code ffmpeg}</li>
 *   <li>常见安装位置</li>
 * </ol>
 */
public final class Ffmpeg {
	private Ffmpeg() {
	}

	/** 缓存找到的 ffmpeg 路径 */
	private static volatile Path executable = null;
	private static volatile boolean probed = false;

	/** 单次调用超时（毫秒） */
	private static final long TIMEOUT_MS = 180_000L;

	/** 默认 OGG 码率（kbps） */
	public static final int DEFAULT_BITRATE = 160;

	/** 解码输出的采样率 / 声道数（与刻录时一致，便于后续处理） */
	public static final int PCM_RATE = 44100;
	public static final int PCM_CHANNELS = 2;

	/** jar 内内置 ffmpeg 的路径 */
	private static final String BUNDLED_RESOURCE = "/ffmpeg/ffmpeg.exe.gz";

	// ================================================================================================
	//  一、可用性检测
	// ================================================================================================

	public static boolean available() {
		return locate() != null;
	}

	/** 找到就返回路径，找不到返回 null（结果缓存） */
	public static Path locate() {
		if (probed) {
			return executable;
		}
		synchronized (Ffmpeg.class) {
			if (probed) {
				return executable;
			}
			executable = probe();
			probed = true;
			if (executable != null) {
				MyFabricMod.LOGGER.info("[{}] ffmpeg ready: {}", MyFabricMod.MOD_ID, executable);
			} else {
				MyFabricMod.LOGGER.warn("[{}] no ffmpeg found — audio features disabled",
						MyFabricMod.MOD_ID);
			}
			return executable;
		}
	}

	private static Path probe() {
		Path bundled = ensureBundled();
		if (bundled != null) {
			return bundled;
		}
		Path fromPath = searchPath();
		if (fromPath != null) {
			return fromPath;
		}
		return searchCommonLocations();
	}

	// ================================================================================================
	//  二、内置 ffmpeg：从 jar 解压到游戏目录
	// ================================================================================================

	private static Path bundledTarget() {
		try {
			var gameDir = net.minecraft.client.Minecraft.getInstance().gameDirectory;
			return gameDir.toPath().resolve("myfabricmod").resolve("bin").resolve("ffmpeg.exe");
		} catch (Throwable t) {
			return null;
		}
	}

	/** 确保内置 ffmpeg 已解压好。只解压一次。 */
	private static Path ensureBundled() {
		Path target = bundledTarget();
		if (target == null) {
			return null;
		}
		if (Files.isRegularFile(target)) {
			return target;
		}

		long t0 = System.currentTimeMillis();
		try (InputStream raw = Ffmpeg.class.getResourceAsStream(BUNDLED_RESOURCE)) {
			if (raw == null) {
				return null;
			}
			Files.createDirectories(target.getParent());
			try (InputStream gz = new GZIPInputStream(raw)) {
				Files.copy(gz, target, StandardCopyOption.REPLACE_EXISTING);
			}
			MyFabricMod.LOGGER.info("[{}] bundled ffmpeg extracted: {} MB in {}ms",
					MyFabricMod.MOD_ID, Files.size(target) / 1048576,
					System.currentTimeMillis() - t0);
			return target;
		} catch (Throwable t) {
			MyFabricMod.LOGGER.warn("[{}] failed to extract bundled ffmpeg: {}",
					MyFabricMod.MOD_ID, t.toString());
			return null;
		}
	}

	// ================================================================================================
	//  三、外部查找
	// ================================================================================================

	private static Path searchPath() {
		String pathEnv = System.getenv("PATH");
		if (pathEnv == null) {
			return null;
		}
		for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
			if (dir.isBlank()) {
				continue;
			}
			try {
				Path exe = Path.of(dir, "ffmpeg.exe");
				if (Files.isRegularFile(exe)) {
					return exe;
				}
				Path noExt = Path.of(dir, "ffmpeg");
				if (Files.isRegularFile(noExt)) {
					return noExt;
				}
			} catch (Exception ignored) {
			}
		}
		return null;
	}

	private static Path searchCommonLocations() {
		List<String> candidates = new ArrayList<>();
		String localAppData = System.getenv("LOCALAPPDATA");
		if (localAppData != null) {
			candidates.add(localAppData + "\\Programs\\Python\\Python314\\Scripts\\ffmpeg.exe");
			candidates.add(localAppData + "\\Microsoft\\WinGet\\Links\\ffmpeg.exe");
		}
		candidates.add("C:\\ffmpeg\\bin\\ffmpeg.exe");
		candidates.add("D:\\ffmpeg\\bin\\ffmpeg.exe");
		candidates.add("E:\\ffmpeg\\bin\\ffmpeg.exe");

		for (String c : candidates) {
			try {
				Path p = Path.of(c);
				if (Files.isRegularFile(p)) {
					return p;
				}
			} catch (Exception ignored) {
			}
		}
		return null;
	}

	// ================================================================================================
	//  四、编码：源文件 → OGG（刻录用）
	// ================================================================================================

	/**
	 * 把任意音频转成 OGG Vorbis。
	 *
	 * @param bitrateKbps 目标码率，≤0 用默认
	 * @return 生成的 ogg；失败返回 null
	 */
	public static Path toOgg(Path src, Path outFile, int bitrateKbps) {
		Path exe = locate();
		if (exe == null) {
			return null;
		}
		int kbps = bitrateKbps > 0 ? bitrateKbps : DEFAULT_BITRATE;

		List<String> cmd = List.of(
				exe.toString(),
				"-hide_banner", "-loglevel", "error",
				"-y",
				"-i", src.toAbsolutePath().toString(),
				"-c:a", "libvorbis",
				"-b:a", kbps + "k",
				"-ar", "44100",
				"-ac", "2",
				outFile.toAbsolutePath().toString());

		long t0 = System.currentTimeMillis();
		try {
			ProcessBuilder pb = new ProcessBuilder(cmd);
			pb.redirectErrorStream(true);
			Process proc = pb.start();

			// 输出必须后台读：同步 readLine 遇到 ffmpeg 卡住会永久阻塞
			StringBuilder log = new StringBuilder();
			Thread reader = new Thread(() -> {
				try (BufferedReader br = new BufferedReader(
						new InputStreamReader(proc.getInputStream()))) {
					String line;
					while ((line = br.readLine()) != null) {
						synchronized (log) {
							if (log.length() < 4000) {
								log.append(line).append('\n');
							}
						}
					}
				} catch (Exception ignored) {
				}
			}, "hifiplayer-ffmpeg-reader");
			reader.setDaemon(true);
			reader.start();

			if (!proc.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
				proc.destroyForcibly();
				MyFabricMod.LOGGER.warn("[{}] ffmpeg encode timeout ({}s) for {}",
						MyFabricMod.MOD_ID, TIMEOUT_MS / 1000, src.getFileName());
				return null;
			}
			reader.join(2000);

			if (proc.exitValue() != 0) {
				MyFabricMod.LOGGER.warn("[{}] ffmpeg encode failed ({}): {}",
						MyFabricMod.MOD_ID, proc.exitValue(), log.toString().trim());
				return null;
			}
			if (!Files.isRegularFile(outFile)) {
				MyFabricMod.LOGGER.warn("[{}] ffmpeg produced no output for {}",
						MyFabricMod.MOD_ID, src.getFileName());
				return null;
			}

			MyFabricMod.LOGGER.info("[{}] ogg encoded {} : {} KB -> {} KB @{}k ({}ms)",
					MyFabricMod.MOD_ID, src.getFileName(),
					Files.size(src) / 1024, Files.size(outFile) / 1024, kbps,
					System.currentTimeMillis() - t0);
			return outFile;
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			return null;
		} catch (Exception e) {
			MyFabricMod.LOGGER.warn("[{}] ffmpeg encode invoke failed: {}",
					MyFabricMod.MOD_ID, e.toString());
			return null;
		}
	}

	// ================================================================================================
	//  五、解码：OGG → 内存 PCM（播放用，不产生任何文件）
	// ================================================================================================

	/**
	 * 把 OGG 解成裸 PCM（16bit 小端交错，44.1kHz 立体声），全程放在内存里。
	 *
	 * <p>内存占用：4 分钟的歌约 42 MB（44100 × 2ch × 2byte × 240s）。
	 * 同一时刻只有一首歌在播，可以接受。
	 *
	 * @return PCM 字节；失败返回 null
	 */
	public static byte[] decodeToPcm(Path src) {
		Path exe = locate();
		if (exe == null) {
			return null;
		}

		List<String> cmd = List.of(
				exe.toString(),
				"-hide_banner", "-loglevel", "error",
				"-i", src.toAbsolutePath().toString(),
				"-f", "s16le",
				"-acodec", "pcm_s16le",
				"-ar", String.valueOf(PCM_RATE),
				"-ac", String.valueOf(PCM_CHANNELS),
				"pipe:1");

		long t0 = System.currentTimeMillis();
		try {
			ProcessBuilder pb = new ProcessBuilder(cmd);
			pb.redirectErrorStream(false);   // stderr 单独走，别混进 PCM
			Process proc = pb.start();

			// stderr 必须读走，否则塞满会让 ffmpeg 卡住
			Thread errReader = new Thread(() -> {
				try (InputStream es = proc.getErrorStream()) {
					es.transferTo(java.io.OutputStream.nullOutputStream());
				} catch (Exception ignored) {
				}
			}, "hifiplayer-ffmpeg-err");
			errReader.setDaemon(true);
			errReader.start();

			// 读 stdout 的 PCM
			java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(1 << 20);
			try (InputStream in = proc.getInputStream()) {
				byte[] buf = new byte[65536];
				int n;
				while ((n = in.read(buf)) > 0) {
					bos.write(buf, 0, n);
				}
			}

			if (!proc.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
				proc.destroyForcibly();
				MyFabricMod.LOGGER.warn("[{}] ffmpeg decode timeout for {}",
						MyFabricMod.MOD_ID, src.getFileName());
				return null;
			}
			if (proc.exitValue() != 0) {
				MyFabricMod.LOGGER.warn("[{}] ffmpeg decode failed (exit {}) for {}",
						MyFabricMod.MOD_ID, proc.exitValue(), src.getFileName());
				return null;
			}

			byte[] pcm = bos.toByteArray();
			if (pcm.length == 0) {
				MyFabricMod.LOGGER.warn("[{}] ffmpeg produced empty pcm for {}",
						MyFabricMod.MOD_ID, src.getFileName());
				return null;
			}

			int bytesPerSec = PCM_RATE * PCM_CHANNELS * 2;
			MyFabricMod.LOGGER.info("[{}] ogg->pcm {} : {} KB, {}s audio ({}ms)",
					MyFabricMod.MOD_ID, src.getFileName(), pcm.length / 1024,
					pcm.length / bytesPerSec, System.currentTimeMillis() - t0);
			return pcm;
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			return null;
		} catch (Exception e) {
			MyFabricMod.LOGGER.warn("[{}] ffmpeg decode invoke failed: {}",
					MyFabricMod.MOD_ID, e.toString());
			return null;
		}
	}
}
