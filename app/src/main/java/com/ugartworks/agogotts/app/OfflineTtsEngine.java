package com.ugartworks.agogotts.app;

import android.content.Context;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class OfflineTtsEngine {
    public interface ProgressListener { void onProgress(String message); }

    private static final String RELEASE =
            "https://github.com/ugartworkscomp-svg/agogo-tts/releases/download/v1.0/";
    private static final String G2P_FILE = "acoustic_g2p.onnx";
    private static final String VITS_FILE = "vits_chichewa_int8.onnx";
    private static final long G2P_BYTES = 808335L;
    private static final long VITS_BYTES = 38063398L;
    private static final int SAMPLE_RATE = 22050;
    private static final String G2P_CHARS = "abcdefghijklmnoprstuvwyz";
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[.!?])\\\\s+");
    private static final int[] PHONEME_IDS = new int[128];

    static {
        Arrays.fill(PHONEME_IDS, -1);
        PHONEME_IDS['_'] = 0; PHONEME_IDS['^'] = 1; PHONEME_IDS['$'] = 2;
        PHONEME_IDS[' '] = 3; PHONEME_IDS['1'] = 4;
        String phonemes = "abcdefghijklmnoprstuvwxyz";
        int id = 5;
        for (int i = 0; i < phonemes.length(); i++) {
            char c = phonemes.charAt(i);
            if (c < PHONEME_IDS.length) PHONEME_IDS[c] = id++;
        }
    }

    private OfflineTtsEngine() {}

    public static void generate(Context context, String text, File output,
                                ProgressListener progress) throws Exception {
        File modelDir = new File(context.getFilesDir(), "models");
        if (!modelDir.exists() && !modelDir.mkdirs())
            throw new IllegalStateException("Cannot create the offline model folder.");
        File g2pFile = new File(modelDir, G2P_FILE);
        File vitsFile = new File(modelDir, VITS_FILE);

        ensureModel(g2pFile, G2P_BYTES, progress);
        ensureModel(vitsFile, VITS_BYTES, progress);
        report(progress, "Loading Chichewa pronunciation and INT8 voice models…");

        OrtEnvironment environment = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setIntraOpNumThreads(2);
        options.setInterOpNumThreads(1);
        try (OrtSession g2p = environment.createSession(g2pFile.getAbsolutePath(), options);
             OrtSession vits = environment.createSession(vitsFile.getAbsolutePath(), options)) {
            report(progress, "Preparing Chichewa pronunciation…");
            List<Float> samples = new ArrayList<>();
            String normalized = text.toLowerCase(Locale.ROOT).trim();
            String[] sentences = SENTENCE_SPLIT.split(normalized);
            int completed = 0;
            for (String sentence : sentences) {
                if (sentence.trim().isEmpty()) continue;
                StringBuilder toned = new StringBuilder();
                String[] words = sentence.trim().split("\\\\s+");
                for (String word : words) {
                    if (toned.length() > 0) toned.append(' ');
                    toned.append(getTones(word, g2p, environment));
                }
                int[] ids = encodePhonemes(toned.toString());
                long[] longIds = new long[ids.length];
                for (int i = 0; i < ids.length; i++) longIds[i] = ids[i];
                long[] lengths = new long[]{ids.length};
                float[] scales = new float[]{0.6f, 1.15f, 0.8f};

                try (OnnxTensor input = OnnxTensor.createTensor(environment,
                            LongBuffer.wrap(longIds), new long[]{1, longIds.length});
                     OnnxTensor inputLengths = OnnxTensor.createTensor(environment,
                            LongBuffer.wrap(lengths), new long[]{1});
                     OnnxTensor scaleTensor = OnnxTensor.createTensor(environment,
                            FloatBuffer.wrap(scales), new long[]{3});
                     OrtSession.Result result = vits.run(Map.of(
                            "input", input, "input_lengths", inputLengths, "scales", scaleTensor))) {
                    Object value = result.get(0).getValue();
                    List<Float> sentenceAudio = new ArrayList<>();
                    flattenFloats(value, sentenceAudio);
                    appendNormalizedWithFade(samples, sentenceAudio);
                }
                int silence = (int) (SAMPLE_RATE * 0.4);
                for (int i = 0; i < silence; i++) samples.add(0f);
                completed++;
                report(progress, "Generating offline speech… " + completed + "/" + sentences.length);
            }
            if (samples.isEmpty()) throw new IllegalStateException("No speech audio was produced.");
            report(progress, "Writing WAV recording…");
            writeWav(samples, output);
        } finally {
            options.close();
        }
    }

    private static void ensureModel(File target, long expectedBytes,
                                    ProgressListener progress) throws Exception {
        if (target.exists() && target.length() == expectedBytes) return;
        if (target.exists()) target.delete();
        File partial = new File(target.getParentFile(), target.getName() + ".part");
        if (partial.exists()) partial.delete();
        report(progress, "Downloading " + target.getName() + " for offline use…");
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(RELEASE + target.getName()).openConnection();
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(120000);
            connection.setRequestProperty("User-Agent", "agogoTTS-Android");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300)
                throw new IllegalStateException("Model download failed (HTTP " + code + ").");
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(partial)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    total += n;
                    if (total > expectedBytes)
                        throw new IllegalStateException("Downloaded model is larger than expected.");
                }
                out.getFD().sync();
            }
            if (partial.length() != expectedBytes)
                throw new IllegalStateException("Model download is incomplete. Expected " +
                        expectedBytes + " bytes, received " + partial.length() + ".");
            if (!partial.renameTo(target))
                throw new IllegalStateException("Could not finalize the offline model download.");
            report(progress, target.getName() + " is ready.");
        } catch (Exception e) {
            partial.delete();
            throw e;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String getTones(String word, OrtSession g2p,
                                   OrtEnvironment environment) throws Exception {
        String clean = word.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        if (clean.isEmpty()) return "";
        long[] chars = new long[clean.length()];
        for (int i = 0; i < clean.length(); i++) {
            int index = G2P_CHARS.indexOf(clean.charAt(i));
            chars[i] = index < 0 ? 0 : index + 1;
        }
        try (OnnxTensor input = OnnxTensor.createTensor(environment,
                    LongBuffer.wrap(chars), new long[]{1, chars.length});
             OrtSession.Result result = g2p.run(Map.of("input", input))) {
            Object output = result.get(0).getValue();
            float[][] logits = firstMatrix(output);
            StringBuilder toned = new StringBuilder();
            int count = Math.min(clean.length(), logits.length);
            for (int i = 0; i < count; i++) {
                int best = 0;
                for (int j = 1; j < logits[i].length; j++)
                    if (logits[i][j] > logits[i][best]) best = j;
                char ch = clean.charAt(i);
                toned.append(ch);
                if (best == 2 || best == 3 || best == 4) toned.append('1');
            }
            if (count < clean.length()) toned.append(clean.substring(count));
            return toned.toString();
        }
    }

    private static float[][] firstMatrix(Object value) {
        if (value instanceof float[][][]) {
            float[][][] a = (float[][][]) value;
            return a.length == 0 ? new float[0][0] : a[0];
        }
        if (value instanceof float[][]) return (float[][]) value;
        throw new IllegalStateException("Unexpected G2P output tensor: " +
                (value == null ? "null" : value.getClass().getName()));
    }

    private static int[] encodePhonemes(String text) {
        int count = 2;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < PHONEME_IDS.length && PHONEME_IDS[c] >= 0) count++;
        }
        int[] ids = new int[count];
        int p = 0;
        ids[p++] = 1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < PHONEME_IDS.length && PHONEME_IDS[c] >= 0)
                ids[p++] = PHONEME_IDS[c];
        }
        ids[p] = 2;
        return ids;
    }

    private static void flattenFloats(Object value, List<Float> target) {
        if (value instanceof float[]) {
            for (float f : (float[]) value) target.add(f);
            return;
        }
        if (value != null && value.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++)
                flattenFloats(java.lang.reflect.Array.get(value, i), target);
            return;
        }
        throw new IllegalStateException("Unexpected VITS output tensor.");
    }

    private static void appendNormalizedWithFade(List<Float> target, List<Float> audio) {
        float peak = 0f;
        for (float f : audio) peak = Math.max(peak, Math.abs(f));
        float gain = peak > 0f ? 0.95f / peak : 1f;
        int fade = (int) (SAMPLE_RATE * 0.08);
        for (int i = 0; i < audio.size(); i++) {
            float envelope = 1f;
            if (audio.size() > fade * 2) {
                if (i < fade) envelope = (float) i / fade;
                else if (i >= audio.size() - fade)
                    envelope = (float) (audio.size() - 1 - i) / fade;
            }
            target.add(Math.max(-1f, Math.min(1f, audio.get(i) * gain * envelope)));
        }
    }

    private static void writeWav(List<Float> samples, File output) throws Exception {
        long dataBytes = (long) samples.size() * 2L;
        try (FileOutputStream stream = new FileOutputStream(output);
             DataOutputStream out = new DataOutputStream(stream)) {
            ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            header.put(new byte[]{'R','I','F','F'}).putInt((int) (36 + dataBytes));
            header.put(new byte[]{'W','A','V','E'}).put(new byte[]{'f','m','t',' '});
            header.putInt(16).putShort((short) 1).putShort((short) 1);
            header.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2);
            header.putShort((short) 2).putShort((short) 16);
            header.put(new byte[]{'d','a','t','a'}).putInt((int) dataBytes);
            out.write(header.array());
            byte[] pcm = new byte[8192];
            int offset = 0;
            for (float sample : samples) {
                short value = (short) Math.round(sample * 32767f);
                pcm[offset++] = (byte) (value & 0xff);
                pcm[offset++] = (byte) ((value >> 8) & 0xff);
                if (offset == pcm.length) { out.write(pcm, 0, offset); offset = 0; }
            }
            if (offset > 0) out.write(pcm, 0, offset);
            out.flush();
            stream.getFD().sync();
        }
    }

    private static void report(ProgressListener listener, String message) {
        if (listener != null) listener.onProgress(message);
    }
}
