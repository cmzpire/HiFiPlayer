package com.yourname.myfabricmod.client;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;

/**
 * 纯手写的 WAV 解析器。
 *
 * <h2>为什么不用 AudioSystem</h2>
 * {@code AudioSystem.getAudioInputStream(File)} 靠 ServiceLoader 找 {@code AudioFileReader}，
 * 而本 mod 的解码库以 jar-in-jar 形式打包，ServiceLoader 扫不到 services 文件 ——
 * 在 Fabric 的 Knot classloader 下这条路不可靠。所以 RIFF/WAVE 头自己解析。
 *
 * <h2>职责边界</h2>
 * 只做 <b>读取</b>：把 WAV（PCM 或 μ-law）解成 {@link AudioInputStream}。
 * 编码交给 ffmpeg（见 {@link Ffmpeg}），所以这里没有任何写文件的代码。
 */
public final class WavIo {
	private WavIo() {
	}

	/** 格式标签：线性 PCM */
	private static final int FORMAT_PCM = 1;
	/** 格式标签：μ-law（G.711） */
	private static final int FORMAT_ULAW = 7;

	/**
	 * 读 WAV 文件，返回 PCM 的 AudioInputStream。
	 *
	 * <p>μ-law 编码的 WAV 会自动解码成 16bit 线性 PCM；
	 * 其它位深（8/16/24/32）保持原样交给上层处理。
	 */
	public static AudioInputStream read(Path file) throws IOException {
		return read(Files.readAllBytes(file));
	}

	public static AudioInputStream read(byte[] all) throws IOException {
		// ---- 1. 校验 RIFF/WAVE 魔数 ----
		if (all.length < 12
				|| all[0] != 'R' || all[1] != 'I' || all[2] != 'F' || all[3] != 'F'
				|| all[8] != 'W' || all[9] != 'A' || all[10] != 'V' || all[11] != 'E') {
			throw new IOException("not a RIFF/WAVE file");
		}

		// ---- 2. 遍历块，找 fmt 和 data ----
		int pos = 12;
		int audioFormat = FORMAT_PCM;
		int channels = 0;
		int sampleRate = 0;
		int bits = 0;
		int dataOffset = -1;
		int dataLength = 0;

		while (pos + 8 <= all.length) {
			String id = new String(all, pos, 4, java.nio.charset.StandardCharsets.US_ASCII);
			int size = le32(all, pos + 4);
			int body = pos + 8;

			if ("fmt ".equals(id) && body + 16 <= all.length) {
				audioFormat = le16(all, body);
				channels = le16(all, body + 2);
				sampleRate = le32(all, body + 4);
				bits = le16(all, body + 14);
				if (audioFormat != FORMAT_PCM && audioFormat != FORMAT_ULAW) {
					throw new IOException("unsupported wav codec: " + audioFormat);
				}
			} else if ("data".equals(id)) {
				dataOffset = body;
				dataLength = Math.min(size, all.length - body);
				break;
			}

			// 块按偶数字节对齐
			pos = body + size + (size & 1);
		}

		if (dataOffset < 0 || channels <= 0 || sampleRate <= 0 || bits <= 0) {
			throw new IOException("incomplete wav header");
		}

		// ---- 3. μ-law 需要先解码成 16bit 线性 ----
		if (audioFormat == FORMAT_ULAW) {
			byte[] pcm = new byte[dataLength * 2];
			for (int i = 0; i < dataLength; i++) {
				short s = ulaw2linear(all[dataOffset + i]);
				pcm[i * 2] = (byte) (s & 0xFF);
				pcm[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
			}
			AudioFormat fmt = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
					sampleRate, 16, channels, channels * 2, sampleRate, false);
			return new AudioInputStream(new ByteArrayInputStream(pcm), fmt,
					dataLength / channels);
		}

		// ---- 4. 普通 PCM 直接包成流 ----
		int frameSize = channels * (bits / 8);
		AudioFormat fmt = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
				sampleRate, bits, channels, frameSize, sampleRate, false);
		ByteArrayInputStream data = new ByteArrayInputStream(all, dataOffset, dataLength);
		return new AudioInputStream(data, fmt, dataLength / frameSize);
	}

	// ================================================================================================
	//  μ-law 解码（G.711）
	// ================================================================================================

	/** 8bit μ-law 还原成 16bit 线性样本 */
	public static short ulaw2linear(byte u) {
		int v = (~u) & 0xFF;
		int sign = v & 0x80;
		int exponent = (v >> 4) & 0x07;
		int mantissa = v & 0x0F;
		int sample = ((mantissa << 3) + 0x84) << exponent;
		sample -= 0x84;
		return (short) (sign != 0 ? -sample : sample);
	}

	// ================================================================================================
	//  小端读取
	// ================================================================================================

	private static int le16(byte[] b, int p) {
		return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8);
	}

	private static int le32(byte[] b, int p) {
		return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8)
				| ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
	}
}
