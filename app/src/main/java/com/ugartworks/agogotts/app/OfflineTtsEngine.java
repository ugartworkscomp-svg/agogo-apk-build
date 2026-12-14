package com.ugartworks.agogotts.app;

import android.content.Context;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.File;
import java.io.FileOutputStream;
import java.io.BufferedReader;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class OfflineTtsEngine {
    public interface ProgressListener { void onProgress(String message); }

        private static final String G2P_FILE = "acoustic_g2p.onnx";
    private static final String VITS_FILE = "vits_chichewa_int8.onnx";
    private static final String MODEL_BUNDLE_VERSION = "v1.0";
    private static final long G2P_BYTES = 808335L;
    private static final long VITS_BYTES = 38063398L;
    private static final int SAMPLE_RATE = 22050;
    private static final String G2P_CHARS = "abcdefghijklmnoprstuvwyz";
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[.!?])\\s+");
    private static final int[] PHONEME_IDS = new int[128];
    private static OrtEnvironment sharedEnvironment;
    private static OrtSession sharedG2pSession;
    private static OrtSession sharedVitsSession;
    // ONNX Runtime requires SessionOptions to outlive sessions created from them.
    // Retain each options instance for the lifetime of its shared sessions.
    private static final java.util.List<OrtSession.SessionOptions> sharedSessionOptions =
            new java.util.ArrayList<>();

    static {
        Arrays.fill(PHONEME_IDS, -1);
        PHONEME_IDS['_'] = 0; PHONEME_IDS['^'] = 1; PHONEME_IDS['$'] = 2;
        PHONEME_IDS[' '] = 3; PHONEME_IDS['1'] = 4;
        String phonemes = "abcdefghijklmnoprstuvwyz";
        int id = 5;
        for (int i = 0; i < phonemes.length(); i++) {
            char c = phonemes.charAt(i);
            if (c < PHONEME_IDS.length) PHONEME_IDS[c] = id++;
        }
    }

    private OfflineTtsEngine() {}

    public static synchronized void prepareBundledModels(Context context,
                                                           ProgressListener progress) throws Exception {
        File modelDir = new File(context.getFilesDir(), "models");
        if (!modelDir.exists() && !modelDir.mkdirs())
            throw new IllegalStateException("Cannot create the offline model folder.");
        ensureBundledModel(context, new File(modelDir, G2P_FILE), G2P_BYTES, progress);
        ensureBundledModel(context, new File(modelDir, VITS_FILE), VITS_BYTES, progress);
    }

    public static synchronized void generate(Context context, String text, File output,
                                              String toneMode, ProgressListener progress) throws Exception {
        File modelDir = new File(context.getFilesDir(), "models");
        if (!modelDir.exists() && !modelDir.mkdirs())
            throw new IllegalStateException("Cannot create the offline model folder.");
        File g2pFile = new File(modelDir, G2P_FILE);
        File vitsFile = new File(modelDir, VITS_FILE);

        boolean useNeuralG2p = !"hardcoded".equals(toneMode);
        android.app.ActivityManager.MemoryInfo memoryInfo = new android.app.ActivityManager.MemoryInfo();
        android.app.ActivityManager activityManager =
                (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (activityManager != null) activityManager.getMemoryInfo(memoryInfo);
        // Keep VITS output tensors smaller on low-RAM phones; larger devices retain
        // wider chunks to avoid unnecessary prosodic fragmentation.
        final int wordsPerInference = memoryInfo.totalMem > 0 && memoryInfo.totalMem <= 3L * 1024L * 1024L * 1024L ? 1 : 3;
        if (useNeuralG2p) ensureBundledModel(context, g2pFile, G2P_BYTES, progress);
        ensureBundledModel(context, vitsFile, VITS_BYTES, progress);
        ensureSessions(context, g2pFile, vitsFile, useNeuralG2p, progress);

        File pcmFile = new File(output.getParentFile(), output.getName() + ".pcm");
        try (FileOutputStream pcmOut = new FileOutputStream(pcmFile)) {
            report(progress, "Preparing Chichewa pronunciation…");
            String normalized = text.toLowerCase(Locale.ROOT).trim();
            String[] sentences = SENTENCE_SPLIT.split(normalized);
            int totalChunks = 0;
            for (String sentence : sentences) {
                String trimmed = sentence.trim();
                if (!trimmed.isEmpty()) totalChunks += (trimmed.split("\\s+").length + wordsPerInference - 1) / wordsPerInference;
            }
            int completed = 0;
            for (String sentence : sentences) {
                if (sentence.trim().isEmpty()) continue;
                String[] words = sentence.trim().split("\\s+");
                // Bound each VITS request so long input cannot create a huge native tensor
                // or a large Java-side audio buffer on low-memory Android devices.
                for (int start = 0; start < words.length; start += wordsPerInference) {
                    int end = Math.min(words.length, start + wordsPerInference);
                    StringBuilder toned = new StringBuilder();
                    for (int w = start; w < end; w++) {
                        if (toned.length() > 0) toned.append(' ');
                        toned.append("hardcoded".equals(toneMode) ?
                                getHardcodedTones(words[w]) :
                                getTones(words[w], sharedG2pSession, sharedEnvironment));
                    }
                    int[] ids = encodePhonemes(toned.toString());
                    long[] longIds = new long[ids.length];
                    for (int i = 0; i < ids.length; i++) longIds[i] = ids[i];
                    long[] lengths = new long[]{ids.length};
                    float[] scales = new float[]{0.6f, 1.15f, 0.8f};

                    try (OnnxTensor input = OnnxTensor.createTensor(sharedEnvironment,
                                LongBuffer.wrap(longIds), new long[]{1, longIds.length});
                         OnnxTensor inputLengths = OnnxTensor.createTensor(sharedEnvironment,
                                LongBuffer.wrap(lengths), new long[]{1});
                         OnnxTensor scaleTensor = OnnxTensor.createTensor(sharedEnvironment,
                                FloatBuffer.wrap(scales), new long[]{3})) {
                        java.util.Map<String, OnnxTensor> feeds = new java.util.HashMap<>();
                        feeds.put("input", input);
                        feeds.put("input_lengths", inputLengths);
                        feeds.put("scales", scaleTensor);
                        try (OrtSession.Result result = sharedVitsSession.run(feeds)) {
                            appendNormalizedWithFade(pcmOut, result.get(0).getValue());
                        }
                    }
                    pcmOut.write(new byte[(int) (SAMPLE_RATE * 0.12) * 2]);
                    completed++;
                    report(progress, "Generating offline speech… " + completed + "/" + totalChunks);
                }
                // Preserve a slightly longer pause at sentence boundaries.
                pcmOut.write(new byte[(int) (SAMPLE_RATE * 0.28) * 2]);
            }
            pcmOut.flush();
            pcmOut.getFD().sync();
        } catch (Exception e) {
            pcmFile.delete();
            throw e;
        }
        if (pcmFile.length() == 0) {
            pcmFile.delete();
            throw new IllegalStateException("No speech audio was produced.");
        }
        report(progress, "Writing WAV recording…");
        try {
            writeWav(pcmFile, output);
        } finally {
            pcmFile.delete();
        }
    }

    private static synchronized void ensureSessions(Context context, File g2pFile, File vitsFile,
                                                     boolean useG2p,
                                                     ProgressListener progress) throws Exception {
        if (sharedVitsSession != null && (!useG2p || sharedG2pSession != null)) return;
        report(progress, "Loading Chichewa pronunciation and INT8 voice models…");
        OrtEnvironment env = OrtEnvironment.getEnvironment();

        OrtSession.SessionOptions options;
        boolean xnnpackEnabled = true;
        try {
            options = createSessionOptions(context, true);
        } catch (Exception providerError) {
            xnnpackEnabled = false;
            android.util.Log.w("agogoTTS", "XNNPACK unavailable; using CPU execution provider.",
                    providerError);
            options = createSessionOptions(context, false);
        }

        OrtSession[] created;
        try {
            created = createMissingSessions(env, g2pFile, vitsFile, useG2p, options);
        } catch (Exception xnnpackError) {
            options.close();
            if (!xnnpackEnabled) throw xnnpackError;

            android.util.Log.w("agogoTTS",
                    "XNNPACK session creation failed; retrying with CPU execution provider.",
                    xnnpackError);
            options = createSessionOptions(context, false);
            try {
                created = createMissingSessions(env, g2pFile, vitsFile, useG2p, options);
            } catch (Exception cpuError) {
                options.close();
                throw cpuError;
            }
        }

        sharedEnvironment = env;
        if (created[0] != null) sharedG2pSession = created[0];
        if (created[1] != null) sharedVitsSession = created[1];
        sharedSessionOptions.add(options);
    }

    private static OrtSession.SessionOptions createSessionOptions(Context context,
                                                                    boolean useXnnpack)
            throws Exception {
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        try {
            int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
            options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
            options.setIntraOpNumThreads(useXnnpack ? 1 : (cores <= 4 ? 1 : Math.min(4, cores)));
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");

            android.app.ActivityManager.MemoryInfo memoryInfo =
                    new android.app.ActivityManager.MemoryInfo();
            android.app.ActivityManager am = (android.app.ActivityManager)
                    context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) am.getMemoryInfo(memoryInfo);

            // Keep the CPU arena enabled for allocation reuse. Disable memory-pattern
            // caching on low-RAM devices because VITS input shapes vary by word length.
            if (memoryInfo.totalMem > 0 &&
                    memoryInfo.totalMem <= 3L * 1024L * 1024L * 1024L) {
                options.setMemoryPatternOptimization(false);
            }

            if (useXnnpack) {
                int xnnThreads = cores <= 4 ? 2 : Math.min(4, cores - 1);
                options.addXnnpack(java.util.Collections.singletonMap(
                        "intra_op_num_threads", Integer.toString(xnnThreads)));
            }
            return options;
        } catch (Exception error) {
            options.close();
            throw error;
        }
    }

    private static OrtSession[] createMissingSessions(OrtEnvironment env, File g2pFile,
                                                        File vitsFile, boolean useG2p,
                                                        OrtSession.SessionOptions options)
            throws Exception {
        OrtSession newG2p = null;
        OrtSession newVits = null;
        try {
            if (useG2p && sharedG2pSession == null) {
                newG2p = env.createSession(g2pFile.getAbsolutePath(), options);
            }
            if (sharedVitsSession == null) {
                newVits = env.createSession(vitsFile.getAbsolutePath(), options);
            }
            return new OrtSession[]{newG2p, newVits};
        } catch (Exception error) {
            if (newG2p != null) newG2p.close();
            if (newVits != null) newVits.close();
            throw error;
        }
    }

    public static boolean isModelReady(Context context) {
        // VITS is required for every offline request. Neural G2P is optional:
        // hardcoded tone mode does not need it and neural mode downloads it lazily.
        File modelDir = new File(context.getFilesDir(), "models");
        File vits = new File(modelDir, VITS_FILE);
        return vits.isFile() && vits.length() == VITS_BYTES;
    }

    private static void ensureBundledModel(Context context, File target,
                                           long expectedBytes,
                                           ProgressListener progress) throws Exception {
        File versionFile = new File(target.getParentFile(), target.getName() + ".version");
        String installedVersion = "";
        if (versionFile.isFile()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(versionFile))) {
                installedVersion = reader.readLine();
            } catch (Exception ignored) {}
        }
        if (target.isFile() && target.length() == expectedBytes &&
                MODEL_BUNDLE_VERSION.equals(installedVersion)) return;

        File partial = new File(target.getParentFile(), target.getName() + ".part");
        if (partial.exists()) partial.delete();
        report(progress, "Preparing bundled " + target.getName() + "…");
        try (InputStream in = context.getAssets().open("models/" + target.getName());
             FileOutputStream out = new FileOutputStream(partial)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            out.getFD().sync();
        }
        if (partial.length() != expectedBytes) {
            partial.delete();
            throw new IllegalStateException("Bundled model failed its size check: " + target.getName());
        }
        if (!partial.renameTo(target)) {
            partial.delete();
            throw new IllegalStateException("Could not install bundled model: " + target.getName());
        }
        try (FileOutputStream marker = new FileOutputStream(versionFile)) {
            marker.write(MODEL_BUNDLE_VERSION.getBytes(StandardCharsets.UTF_8));
            marker.getFD().sync();
        }
        report(progress, target.getName() + " is ready offline.");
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
             OrtSession.Result result = g2p.run(java.util.Collections.singletonMap("input", input))) {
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

    private static String getHardcodedTones(String word) {
        String clean = word.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        StringBuilder toned = new StringBuilder();
        for (int i = 0; i < clean.length(); i++) {
            char ch = clean.charAt(i);
            toned.append(ch);
            if ("aeiou".indexOf(ch) >= 0) toned.append('1');
        }
        return toned.toString();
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

    private static float[] flattenFloats(Object value) {
        int count = countFloats(value);
        float[] output = new float[count];
        copyFloats(value, output, new int[]{0});
        return output;
    }

    private static int countFloats(Object value) {
        if (value instanceof float[]) return ((float[]) value).length;
        if (value != null && value.getClass().isArray()) {
            int count = 0;
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++) count += countFloats(java.lang.reflect.Array.get(value, i));
            return count;
        }
        throw new IllegalStateException("Unexpected VITS output tensor.");
    }

    private static void copyFloats(Object value, float[] output, int[] offset) {
        if (value instanceof float[]) {
            float[] source = (float[]) value;
            System.arraycopy(source, 0, output, offset[0], source.length);
            offset[0] += source.length;
            return;
        }
        if (value != null && value.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++) copyFloats(java.lang.reflect.Array.get(value, i), output, offset);
            return;
        }
        throw new IllegalStateException("Unexpected VITS output tensor.");
    }

    private static void appendNormalizedWithFade(OutputStream target,
                                                 Object audio) throws Exception {
        int totalSamples = countFloats(audio);
        if (totalSamples <= 0) return;
        float peak = maxAbs(audio);
        float gain = peak > 0f ? 0.95f / peak : 1f;
        PcmWriteState state = new PcmWriteState(target, gain, totalSamples);
        writePcmValues(audio, state);
        if (state.offset > 0) target.write(state.buffer, 0, state.offset);
    }

    private static float maxAbs(Object value) {
        float peak = 0f;
        if (value instanceof float[]) {
            for (float sample : (float[]) value) peak = Math.max(peak, Math.abs(sample));
            return peak;
        }
        if (value != null && value.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++)
                peak = Math.max(peak, maxAbs(java.lang.reflect.Array.get(value, i)));
            return peak;
        }
        throw new IllegalStateException("Unexpected VITS output tensor.");
    }

    private static void writePcmValues(Object value, PcmWriteState state) throws Exception {
        if (value instanceof float[]) {
            for (float sample : (float[]) value) state.write(sample);
            return;
        }
        if (value != null && value.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < n; i++)
                writePcmValues(java.lang.reflect.Array.get(value, i), state);
            return;
        }
        throw new IllegalStateException("Unexpected VITS output tensor.");
    }

    private static final class PcmWriteState {
        final OutputStream target;
        final float gain;
        final long totalSamples;
        final byte[] buffer = new byte[8192];
        int offset;
        long index;

        PcmWriteState(OutputStream target, float gain, long totalSamples) {
            this.target = target;
            this.gain = gain;
            this.totalSamples = totalSamples;
        }

        void write(float value) throws Exception {
            float envelope = 1f;
            int fade = (int) (SAMPLE_RATE * 0.08);
            if (totalSamples > fade * 2L) {
                if (index < fade) envelope = (float) index / fade;
                else if (index >= totalSamples - fade)
                    envelope = (float) (totalSamples - 1 - index) / fade;
            }
            float sample = Math.max(-1f, Math.min(1f, value * gain * envelope));
            short pcm = (short) Math.round(sample * 32767f);
            buffer[offset++] = (byte) (pcm & 0xff);
            buffer[offset++] = (byte) ((pcm >> 8) & 0xff);
            index++;
            if (offset == buffer.length) {
                target.write(buffer, 0, offset);
                offset = 0;
            }
        }
    }

    private static void writeWav(File pcm, File output) throws Exception {
        long dataBytes = pcm.length();
        try (InputStream in = new java.io.FileInputStream(pcm);
             FileOutputStream stream = new FileOutputStream(output)) {
            ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            header.put(new byte[]{'R','I','F','F'}).putInt((int) (36 + dataBytes));
            header.put(new byte[]{'W','A','V','E'}).put(new byte[]{'f','m','t',' '});
            header.putInt(16).putShort((short) 1).putShort((short) 1);
            header.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2);
            header.putShort((short) 2).putShort((short) 16);
            header.put(new byte[]{'d','a','t','a'}).putInt((int) dataBytes);
            stream.write(header.array());
            byte[] buffer = new byte[16384]; int n;
            while ((n = in.read(buffer)) != -1) stream.write(buffer, 0, n);
            stream.flush();
            stream.getFD().sync();
        }
    }

    private static void report(ProgressListener listener, String message) {
        if (listener != null) listener.onProgress(message);
    }
}
