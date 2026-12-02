package com.yourname.myfabricmod.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import com.yourname.myfabricmod.MyFabricMod;

/**
 * 内置音频解码：把 MP3 / FLAC / WAV 解成 16bit PCM 流，喂给 OpenAL。
 *
 * ★ 为什么不用 AudioSystem.getAudioInputStream(File)：
 *   解码库（jflac / mp3spi）是通过 META-INF/services 的 SPI 机制注册给 AudioSystem 的。
 *   但它们以 **jar-in-jar（嵌套 jar）** 形式打进 mod 时，Java 的 ServiceLoader
 *   扫不到嵌套 jar 里的 services 文件 —— 结果就是运行时报
 *   `UnsupportedAudioFileException: format not supported`。
 *
 *   所以这里直接 new 具体的 SPI 实现类，跳过 ServiceLoader 查找。
 *
 * 各格式的来源：
 *   .mp3  -> mp3spi (MpegAudioFileReader) + JLayer
 *   .flac -> jflac (FlacAudioFileReader)
 *   .wav  -> JDK 内置 AudioSystem
 *   .ogg  -> 不走这里（用 LWJGL 的 stb_vorbis）
 */
public final class AudioDecoder {
	private AudioDecoder() {
	}

	public static boolean isOgg(Path file) {
		return nameOf(file).endsWith(".ogg");
	}

	private static String nameOf(Path file) {
		return file.getFileName().toString().toLowerCase(Locale.ROOT);
	}

	/** 打开解码流，统一成 16bit PCM（保持源采样率与声道数） */
	public static AudioInputStream open(Path file) throws Exception {
		String name = nameOf(file);

		if (name.endsWith(".flac")) {
			// FLAC 单独处理：24bit 需要绕开 jflac 转换器的位深限制
			return openFlac(file);
		}
		if (name.endsWith(".wav")) {
			// 用自写 WAV 解析器：AudioSystem 的 reader 同样依赖 SPI，在嵌套 jar 下不可靠
			return WavIo.read(file);
		}

		AudioInputStream raw;
		if (name.endsWith(".mp3")) {
			raw = new javazoom.spi.mpeg.sampled.file.MpegAudioFileReader()
					.getAudioInputStream(file.toFile());
		} else {
			raw = AudioSystem.getAudioInputStream(file.toFile());
		}

		AudioFormat base = raw.getFormat();
		if (base.getEncoding() == AudioFormat.Encoding.PCM_SIGNED
				&& base.getSampleSizeInBits() == 16) {
			return raw;
		}

		AudioFormat target = new AudioFormat(
				AudioFormat.Encoding.PCM_SIGNED,
				base.getSampleRate(),
				16,
				base.getChannels(),
				base.getChannels() * 2,
				base.getSampleRate(),
				false);

		// 先试标准转换（JDK 内置的 PCM 转换总是可用）
		if (AudioSystem.isConversionSupported(target, base)) {
			return AudioSystem.getAudioInputStream(target, raw);
		}
		// 再试各库自带的转换 provider（同样绕开 ServiceLoader）
		try {
			if (name.endsWith(".flac")) {
				return new org.jflac.sound.spi.FlacFormatConversionProvider()
						.getAudioInputStream(target, raw);
			}
			if (name.endsWith(".mp3")) {
				return new javazoom.spi.mpeg.sampled.convert.MpegFormatConversionProvider()
						.getAudioInputStream(target, raw);
			}
		} catch (Exception ignored) {
		}
		throw new IOException("unsupported audio format: " + base);
	}

	/**
	 * FLAC 专用打开逻辑。
	 *
	 * 16bit 及以下：用 FlacFormatConversionProvider 直接转 PCM。
	 * 24bit（很多 Remaster/母带版本）：该转换器会抛 "unsupported audio format"，
	 *   改用 Flac2PcmAudioInputStream 解出原始位深 PCM，再交给 JDK 内置的
	 *   位深转换器降到 16bit —— JDK 的 PCM→PCM 转换是内置的，不受 SPI 影响。
	 */
	private static AudioInputStream openFlac(Path file) throws Exception {
		AudioInputStream probe = new org.jflac.sound.spi.FlacAudioFileReader()
				.getAudioInputStream(file.toFile());
		AudioFormat base = probe.getFormat();
		int bits = base.getSampleSizeInBits();
		int ch = base.getChannels();
		float rate = base.getSampleRate();
		probe.close();

		AudioFormat pcm16 = new AudioFormat(
				AudioFormat.Encoding.PCM_SIGNED, rate, 16, ch, ch * 2, rate, false);

		if (bits <= 16) {
			AudioInputStream raw = new org.jflac.sound.spi.FlacAudioFileReader()
					.getAudioInputStream(file.toFile());
			return new org.jflac.sound.spi.FlacFormatConversionProvider()
					.getAudioInputStream(pcm16, raw);
		}

		// 24bit 及以上：直接返回原始位深的 PCM 流。
		// 位深转换交给 WavIo（纯手写），因为 Fabric 环境下 AudioSystem 的转换器不可用。
		java.io.InputStream fis = Files.newInputStream(file);
		AudioFormat rawBits = new AudioFormat(
				AudioFormat.Encoding.PCM_SIGNED, rate, bits, ch, ch * (bits / 8), rate, false);
		MyFabricMod.LOGGER.info("[{}] flac {} is {}bit, returning raw PCM stream",
				MyFabricMod.MOD_ID, file.getFileName(), bits);
		return new org.jflac.sound.spi.Flac2PcmAudioInputStream(fis, rawBits, -1);
	}

	/** 读时长（秒），失败返回 -1 */
	public static int durationSeconds(Path file) {
		String name = nameOf(file);

		// FLAC：直接解析 STREAMINFO（最准，且不受 SPI 影响）
		if (name.endsWith(".flac")) {
			int d = flacDurationSeconds(file);
			if (d > 0) {
				return d;
			}
		}

		// MP3：用 mp3spi 的 reader 拿帧数
		if (name.endsWith(".mp3")) {
			try {
				javax.sound.sampled.AudioFileFormat aff =
						new javazoom.spi.mpeg.sampled.file.MpegAudioFileReader()
								.getAudioFileFormat(file.toFile());
				if (aff.getFrameLength() > 0 && aff.getFormat().getFrameRate() > 0) {
					return (int) Math.ceil(aff.getFrameLength() / (double) aff.getFormat().getFrameRate());
				}
			} catch (Exception ignored) {
			}
		}

		// 通用退路
		try {
			javax.sound.sampled.AudioFileFormat aff = AudioSystem.getAudioFileFormat(file.toFile());
			long frames = aff.getFrameLength();
			float rate = aff.getFormat().getFrameRate();
			if (frames > 0 && rate > 0) {
				return (int) Math.ceil(frames / rate);
			}
		} catch (Exception ignored) {
		}
		try (AudioInputStream ais = AudioSystem.getAudioInputStream(file.toFile())) {
			long frames = ais.getFrameLength();
			float rate = ais.getFormat().getFrameRate();
			if (frames > 0 && rate > 0) {
				return (int) Math.ceil(frames / rate);
			}
		} catch (Exception ignored) {
		}
		return -1;
	}

	/**
	 * 直接解析 FLAC 文件头的 STREAMINFO，拿到精确时长。
	 *
	 * 4 字节 magic "fLaC" + 4 字节 block header 之后才是 STREAMINFO 数据；
	 * 采样率/声道/位深/总采样数又位于 STREAMINFO 内偏移 10，
	 * 合计文件偏移 8 + 10 = 18。
	 */
	public static int flacDurationSeconds(Path file) {
		try (java.io.InputStream in = Files.newInputStream(file)) {
			byte[] h = new byte[42];
			int n = 0;
			while (n < h.length) {
				int r = in.read(h, n, h.length - n);
				if (r <= 0) {
					break;
				}
				n += r;
			}
			if (n < h.length) {
				return -1;
			}
			if (h[0] != 'f' || h[1] != 'L' || h[2] != 'a' || h[3] != 'C') {
				return -1;
			}
			int blockType = h[4] & 0x7F;
			if (blockType != 0) {
				return -1;
			}
			long v = 0;
			for (int i = 0; i < 8; i++) {
				v = (v << 8) | (h[18 + i] & 0xFFL);
			}
			int sampleRate = (int) ((v >>> 44) & 0xFFFFFL);
			long totalSamples = v & 0xFFFFFFFFFL;
			if (sampleRate > 0 && totalSamples > 0) {
				return (int) Math.ceil((double) totalSamples / sampleRate);
			}
		} catch (Exception ignored) {
		}
		return -1;
	}
}
