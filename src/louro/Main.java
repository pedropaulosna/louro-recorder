package louro;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Louro Recorder v4. Roda como shell (app_process), sem root.
 * - Chamadas pela internet (WhatsApp etc.): desvia o audio de chamada de voz (USAGE_VOICE_COMMUNICATION)
 *   para este processo, grava o lado de la e devolve o som ao fone na hora.
 * - Voz local nessas chamadas: captura VOICE_COMMUNICATION que entra na mesma entrada de microfone ja aberta
 *   pelo app da chamada (mesmo patch). Para sozinha se cair numa entrada separada, se o app da chamada for
 *   silenciado ou se so vierem zeros.
 * - Arquivo internet_*.wav: 16 kHz estereo; canal esquerdo = a outra pessoa, canal direito = o dono do celular.
 * - Ligacao de operadora: grava a fonte VOICE_CALL (48 kHz mono) enquanto o modo de audio for MODE_IN_CALL.
 * - v4: no fim de cada ligacao o arquivo ganha o nome "2026-12-08 13h46 WhatsApp eu → Maria.wav" (Chamadas) e e
 *   transcrito pela OpenRouter em "<mesmo nome>.txt" (Transcricao).
 * Log na saida padrao. Para parar: criar <pasta>/parar.
 */
public final class Main {
    static final int RATE = 48000;      // desvio e operadora
    static final int OUT_RATE = 16000;  // arquivos de chamada pela internet (estereo)
    static final int CHUNK = 1920;      // 10 ms do desvio, estereo, 16 bits
    static final long FIM_MS = 4000;    // silencio fora de chamada que fecha o arquivo
    static final int SRC_VOICE_COMMUNICATION = 7;
    static volatile boolean running = true;
    static volatile int mode = AudioManager.MODE_NORMAL;
    static volatile long micLastSound = 0;
    static final short[] ring = new short[OUT_RATE * 2];   // voz local a 16 kHz ainda nao gravada (ate 2 s)
    static long ringW = 0, ringR = 0;                       // guardados por ring
    static boolean primed = false;                          // guardado por ring
    static String dir;
    static volatile String voipPkg;     // app da chamada pela internet (visto pela captura do microfone)
    static volatile long voipPkgEm;
    static final Set<String> ocupados = Collections.synchronizedSet(new HashSet<String>());   // gravando ou ainda sem nome

    static synchronized void log(String s) {
        System.out.println(new SimpleDateFormat("dd/MM HH:mm:ss").format(new Date()) + " " + s);
        System.out.flush();
    }

    static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss").format(new Date());
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 1 && args[0].equals("--transcrever")) { Transcricao.cli(args); System.exit(0); }
        if (args.length > 0 && args[0].equals("--nomes")) { Chamadas.cli(); System.exit(0); }
        if (args.length > 0 && args[0].equals("--rede")) { Transcricao.testeRede(); System.exit(0); }
        dir = args.length > 0 ? args[0] : "/sdcard/Louro";
        int maxSeconds = args.length > 1 ? Integer.parseInt(args[1]) : 0;
        File d = new File(dir);
        d.mkdirs();
        try { new File(d, ".nomedia").createNewFile(); } catch (IOException e) { }
        File stop = new File(d, "parar");

        // como o scrcpy: o Looper principal precisa existir antes dos Workarounds
        Class.forName("android.os.Looper").getMethod("prepareMainLooper").invoke(null);
        Class.forName("com.genymobile.scrcpy.Workarounds").getMethod("apply").invoke(null);
        final Context ctx = (Context) Class.forName("com.genymobile.scrcpy.FakeContext").getMethod("get").invoke(null);
        final int myUid = android.os.Process.myUid();
        log("Louro v4 iniciando (uid " + myUid + ", pasta " + dir + ")");

        AudioFormat fmt = new AudioFormat.Builder().setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
        Object[] reg = registerDivert(ctx, fmt, myUid);
        Object policy = reg[0];
        Class<?> polC = (Class<?>) reg[2];
        AudioRecord far = (AudioRecord) polC.getMethod("createAudioRecordSink", (Class<?>) reg[3]).invoke(policy, reg[1]);
        AudioTrack track = makeTrack(fmt);

        Thread op = new Thread(new Runnable() {
            public void run() { operadora(ctx); }
        }, "operadora");
        op.setDaemon(true);
        op.start();
        Thread eu = new Thread(new Runnable() {
            public void run() { vozLocal(ctx, myUid); }
        }, "voz-local");
        eu.setDaemon(true);
        eu.start();

        byte[] buf = new byte[CHUNK];
        byte[] mono = new byte[CHUNK / 2];
        short[] farS = new short[CHUNK / 12 + 8];
        short[] micS = new short[farS.length];
        byte[] st = new byte[farS.length * 4];
        Dec3 dec = new Dec3();
        far.startRecording();
        log("pronto: chamadas pela internet (esquerda = outra pessoa, direita = voce) e de operadora serao gravadas");
        Transcricao.iniciar(d);
        long end = maxSeconds > 0 ? System.currentTimeMillis() + maxSeconds * 1000L : Long.MAX_VALUE;
        Wav wav = null;
        long wavInicio = 0;
        boolean viuChamada = false;
        boolean playing = false;
        long lastSound = 0, lastCheck = 0;
        int errors = 0;
        while (running && System.currentTimeMillis() < end) {
            long now = System.currentTimeMillis();
            if (now - lastCheck >= 1000) {
                lastCheck = now;
                if (stop.exists()) { log("pedido de parada encontrado"); break; }
            }
            int n = far.read(buf, 0, buf.length);
            if (n <= 0) {
                if (++errors > 100) { log("desvio parou de entregar audio (" + n + "), saindo para reiniciar"); break; }
                Thread.sleep(20);
                continue;
            }
            errors = 0;
            boolean farSound = false;
            for (int i = 0; i < n; i++) if (buf[i] != 0) { farSound = true; break; }
            boolean inComm = mode == AudioManager.MODE_IN_COMMUNICATION;
            boolean micSound = inComm && now - micLastSound < 500;
            if (farSound || micSound) {
                lastSound = now;
                if (wav == null) {
                    File nf = new File(d, "internet_" + stamp() + ".wav");
                    ocupados.add(nf.getPath());
                    wav = new Wav(nf, OUT_RATE, 2);
                    wavInicio = now;
                    viuChamada = false;
                    Chamadas.inicioInternet(now);
                    log("chamada pela internet: gravando " + wav.name());
                }
            }
            if (farSound && !playing) {
                try { track.play(); playing = true; } catch (Throwable t) { log("erro ao devolver som: " + t); }
            }
            if (playing) {
                int w = track.write(buf, 0, n, AudioTrack.WRITE_NON_BLOCKING);
                if (w < 0) {
                    log("devolucao do som falhou (" + w + "), recriando");
                    try { track.release(); } catch (Throwable t) { }
                    track = makeTrack(fmt);
                    try { track.play(); } catch (Throwable t) { log("erro ao devolver som: " + t); playing = false; }
                }
            }
            int k = dec.process(mono, toMono(buf, n, mono), farS);
            pullMic(micS, k);
            int sb = interleave(farS, micS, k, st);
            if (wav != null) { wav.write(st, 0, sb); if (inComm) viuChamada = true; }
            if (!inComm && now - lastSound > FIM_MS) {
                if (wav != null) {
                    log(String.format("fim: %s (%.0f s)", wav.name(), wav.seconds()));
                    wav.close();
                    Chamadas.fimInternet(wav.file, wavInicio, viuChamada);
                    wav = null;
                }
                if (playing) { try { track.pause(); track.flush(); } catch (Throwable t) { } playing = false; }
            }
        }
        running = false;
        if (wav != null) { log(String.format("fim: %s (%.0f s)", wav.name(), wav.seconds())); wav.close(); }
        try { far.stop(); } catch (Throwable t) { }
        far.release();
        try { track.stop(); } catch (Throwable t) { }
        track.release();
        try {
            Method un = Class.forName("android.media.AudioManager").getDeclaredMethod("unregisterAudioPolicyAsyncStatic", polC);
            un.setAccessible(true);
            un.invoke(null, policy);
        } catch (Throwable t) { log("aviso ao desligar o desvio: " + t); }
        op.join(3000);
        eu.join(3000);
        log("Louro parado");
        System.exit(0);
    }

    static Object[] registerDivert(Context ctx, AudioFormat fmt, int myUid) throws Exception {
        Class<?> ruleC = Class.forName("android.media.audiopolicy.AudioMixingRule");
        Class<?> ruleBC = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object rb = ruleBC.getConstructor().newInstance();
        ruleBC.getMethod("setTargetMixRole", int.class).invoke(rb, ruleC.getField("MIX_ROLE_PLAYERS").getInt(null));
        AudioAttributes voip = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build();
        ruleBC.getMethod("addMixRule", int.class, Object.class)
                .invoke(rb, ruleC.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null), voip);
        ruleBC.getMethod("excludeMixRule", int.class, Object.class)
                .invoke(rb, ruleC.getField("RULE_MATCH_UID").getInt(null), Integer.valueOf(myUid));
        Object rule = ruleBC.getMethod("build").invoke(rb);
        Class<?> mixC = Class.forName("android.media.audiopolicy.AudioMix");
        Class<?> mixBC = Class.forName("android.media.audiopolicy.AudioMix$Builder");
        Object mb = mixBC.getConstructor(ruleC).newInstance(rule);
        mixBC.getMethod("setFormat", AudioFormat.class).invoke(mb, fmt);
        mixBC.getMethod("setRouteFlags", int.class).invoke(mb, mixC.getField("ROUTE_FLAG_LOOP_BACK").getInt(null));
        Object mix = mixBC.getMethod("build").invoke(mb);
        Class<?> polC = Class.forName("android.media.audiopolicy.AudioPolicy");
        Class<?> polBC = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
        Object pb = polBC.getConstructor(Context.class).newInstance(ctx);
        polBC.getMethod("addMix", mixC).invoke(pb, mix);
        Object policy = polBC.getMethod("build").invoke(pb);
        Method reg = Class.forName("android.media.AudioManager").getDeclaredMethod("registerAudioPolicyStatic", polC);
        reg.setAccessible(true);
        int res = (Integer) reg.invoke(null, policy);
        if (res != 0) throw new IllegalStateException("registerAudioPolicy=" + res);
        log("desvio registrado");
        return new Object[] { policy, mix, polC, mixC };
    }

    static AudioTrack makeTrack(AudioFormat fmt) {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        return new AudioTrack.Builder().setAudioAttributes(aa).setAudioFormat(fmt)
                .setBufferSizeInBytes(Math.max(min, CHUNK * 6)).setTransferMode(AudioTrack.MODE_STREAM).build();
    }

    // ---------- voz local nas chamadas pela internet ----------

    static void vozLocal(Context ctx, int myUid) {
        AudioManager am = null;
        try { am = (AudioManager) ctx.getSystemService("audio"); } catch (Throwable t) { log("voz local: sem AudioManager: " + t); }
        if (am == null) { log("voz local: sem AudioManager, so o lado de la sera gravado"); return; }
        byte[] b = new byte[OUT_RATE / 50];   // 10 ms mono
        while (running) {
            AudioRecord r = null;
            try {
                if (mode != AudioManager.MODE_IN_COMMUNICATION) { Thread.sleep(300); continue; }
                Object other = voipCapture(am, myUid, false);
                if (other == null) { Thread.sleep(300); continue; }
                log("voz local: o app da chamada abriu o microfone: " + desc(other));
                Object pk = get(other, "getClientPackageName", "mClientPackageName");
                if (pk != null) { voipPkg = String.valueOf(pk); voipPkgEm = System.currentTimeMillis(); }
                r = micRecord(ctx);
                synchronized (ring) { ringR = ringW; primed = false; }
                r.startRecording();
                Thread.sleep(250);
                String why = check(am, myUid, true);
                diag();
                long t0 = System.currentTimeMillis(), lastChk = t0, total = 0, nz = 0;
                int peak = 0;
                boolean reported = false;
                while (why == null && running && mode == AudioManager.MODE_IN_COMMUNICATION) {
                    int k = r.read(b, 0, b.length);
                    if (k <= 0) { why = "leitura falhou (" + k + ")"; break; }
                    boolean any = false;
                    for (int i = 0; i + 1 < k; i += 2) {
                        int v = (short) ((b[i] & 0xff) | (b[i + 1] << 8));
                        if (v != 0) { any = true; nz++; if (v < 0) v = -v; if (v > peak) peak = v; }
                    }
                    total += k / 2;
                    long now = System.currentTimeMillis();
                    if (any) micLastSound = now;
                    ringPut(b, k);
                    if (now - lastChk >= 1000) {
                        lastChk = now;
                        why = check(am, myUid, false);
                        if (why == null && now - t0 > 6000 && nz == 0) why = "so chegaram zeros";
                        if (!reported && now - t0 > 3000) {
                            reported = true;
                            log(String.format("voz local: primeiros 3 s, %.0f%% com som, pico %d", 100.0 * nz / Math.max(total, 1), peak));
                        }
                    }
                }
                try { r.stop(); } catch (Throwable t) { }
                r.release();
                r = null;
                log(String.format("voz local: fim (%.0f s, %.0f%% com som, pico %d)%s", total / (double) OUT_RATE,
                        100.0 * nz / Math.max(total, 1), peak, why == null ? "" : " - PAREI para nao atrapalhar: " + why));
                if (why != null) {
                    while (running && mode == AudioManager.MODE_IN_COMMUNICATION) Thread.sleep(500);
                }
            } catch (Throwable t) {
                log("voz local: " + t);
                if (r != null) { try { r.stop(); } catch (Throwable e) { } r.release(); r = null; }
                try { Thread.sleep(3000); } catch (InterruptedException e) { }
            }
        }
    }

    static AudioRecord micRecord(Context ctx) throws Exception {
        AudioFormat f = new AudioFormat.Builder().setSampleRate(OUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
        int min = AudioRecord.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord.Builder b = new AudioRecord.Builder().setContext(ctx).setAudioSource(SRC_VOICE_COMMUNICATION)
                .setAudioFormat(f).setBufferSizeInBytes(Math.max(min, 3200) * 4);
        try { b.getClass().getMethod("setPrivacySensitive", boolean.class).invoke(b, false); }
        catch (Throwable t) { log("voz local: sem setPrivacySensitive: " + t); }
        return b.build();
    }

    /** null se esta tudo certo; senao, o motivo para parar a captura local. */
    static String check(AudioManager am, int myUid, boolean first) throws Exception {
        Object mine = voipCapture(am, myUid, true), other = voipCapture(am, myUid, false);
        if (first) log("voz local: minha captura: " + desc(mine) + " | app da chamada: " + desc(other));
        if (other == null) return null;
        if (Boolean.TRUE.equals(get(other, "isClientSilenced", "mClientSilenced"))) return "o app da chamada ficou silenciado";
        Object pm = get(mine, null, "mPatchHandle"), po = get(other, null, "mPatchHandle");
        if (pm != null && po != null && !pm.equals(po)) return "entrada de microfone separada (" + pm + " x " + po + ")";
        return null;
    }

    static Object voipCapture(AudioManager am, int myUid, boolean mine) throws Exception {
        List<?> l = (List<?>) am.getClass().getMethod("getActiveRecordingConfigurations").invoke(am);
        if (l == null) return null;
        for (Object c : l) {
            Object src = get(c, "getClientAudioSource", "mClientSource");
            if (!(src instanceof Integer) || ((Integer) src).intValue() != SRC_VOICE_COMMUNICATION) continue;
            Object uid = get(c, "getClientUid", "mClientUid");
            boolean isMine = uid instanceof Integer && ((Integer) uid).intValue() == myUid;
            if (isMine == mine) return c;
        }
        return null;
    }

    static String desc(Object c) {
        if (c == null) return "nenhuma";
        return "uid " + get(c, "getClientUid", "mClientUid") + " " + get(c, "getClientPackageName", "mClientPackageName")
                + ", cliente " + fmtStr(get(c, "getClientFormat", "mClientFormat"))
                + ", entrada " + fmtStr(get(c, "getFormat", "mDeviceFormat"))
                + ", patch " + get(c, null, "mPatchHandle")
                + ", silenciado " + get(c, "isClientSilenced", "mClientSilenced");
    }

    static String fmtStr(Object f) {
        if (f == null) return "?";
        return get(f, "getSampleRate", "mSampleRate") + "Hz/" + get(f, "getChannelCount", null) + "ch";
    }

    static Object get(Object o, String method, String field) {
        if (o == null) return null;
        if (method != null) {
            try { return o.getClass().getMethod(method).invoke(o); } catch (Throwable t) { }
        }
        if (field != null) {
            for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
                try { Field f = c.getDeclaredField(field); f.setAccessible(true); return f.get(o); } catch (Throwable t) { }
            }
        }
        return null;
    }

    /** Copia o estado do audio para /data/local/tmp (diagnostico), sem esperar. */
    static void diag() {
        try {
            String t = "/data/local/tmp/louro_diag_";
            new ProcessBuilder("sh", "-c", "dumpsys media.audio_policy > " + t + "policy.txt 2>&1; "
                    + "dumpsys media.audio_flinger > " + t + "flinger.txt 2>&1").start();
        } catch (Throwable t) { log("diag: " + t); }
    }

    static void ringPut(byte[] b, int n) {
        synchronized (ring) {
            int len = ring.length;
            for (int i = 0; i + 1 < n; i += 2) {
                ring[(int) (ringW % len)] = (short) ((b[i] & 0xff) | (b[i + 1] << 8));
                ringW++;
            }
            if (ringW - ringR > len) ringR = ringW - len;
        }
    }

    /** Entrega n amostras da voz local (16 kHz), com folga de 40 ms; zeros quando nao ha voz local. */
    static void pullMic(short[] dst, int n) {
        synchronized (ring) {
            long avail = ringW - ringR;
            if (avail > OUT_RATE / 4) { ringR = ringW - OUT_RATE / 25; avail = OUT_RATE / 25; }
            if (!primed && avail >= OUT_RATE / 25) primed = true;
            if (primed && avail >= n) {
                int len = ring.length;
                for (int i = 0; i < n; i++) dst[i] = ring[(int) ((ringR + i) % len)];
                ringR += n;
                return;
            }
            if (avail < n) primed = false;
            for (int i = 0; i < n; i++) dst[i] = 0;
        }
    }

    static int interleave(short[] l, short[] r, int n, byte[] out) {
        int j = 0;
        for (int i = 0; i < n; i++) {
            out[j++] = (byte) l[i];
            out[j++] = (byte) (l[i] >> 8);
            out[j++] = (byte) r[i];
            out[j++] = (byte) (r[i] >> 8);
        }
        return j;
    }

    /** 48 kHz -> 16 kHz com filtro passa-baixa (31 coeficientes, corte em 7 kHz). */
    static final class Dec3 {
        static final float[] H = lowpass(31, 7000f / RATE);
        final float[] hist = new float[H.length];
        int pos = 0, phase = 0;

        int process(byte[] in, int nbytes, short[] out) {
            int j = 0, len = H.length;
            for (int i = 0; i + 1 < nbytes; i += 2) {
                hist[pos] = (short) ((in[i] & 0xff) | (in[i + 1] << 8));
                pos = (pos + 1) % len;
                if (++phase == 3) {
                    phase = 0;
                    float y = 0;
                    for (int t = 0; t < len; t++) y += H[t] * hist[(pos + t) % len];
                    int v = Math.round(y);
                    out[j++] = (short) (v > 32767 ? 32767 : (v < -32768 ? -32768 : v));
                }
            }
            return j;
        }

        static float[] lowpass(int n, float fc) {
            float[] h = new float[n];
            double m = (n - 1) / 2.0, sum = 0;
            for (int i = 0; i < n; i++) {
                double x = i - m;
                double s = x == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x);
                double w = 0.54 - 0.46 * Math.cos(2 * Math.PI * i / (n - 1));
                h[i] = (float) (s * w);
                sum += h[i];
            }
            for (int i = 0; i < n; i++) h[i] /= sum;
            return h;
        }
    }

    // ---------- operadora ----------

    static void operadora(Context ctx) {
        AudioManager am = null;
        try { am = (AudioManager) ctx.getSystemService("audio"); } catch (Throwable t) { log("sem AudioManager: " + t); }
        if (am == null) { log("sem AudioManager: ligacao de operadora nao sera gravada"); return; }
        AudioRecord rec = null;
        Wav wav = null;
        byte[] b = new byte[4800];
        long lastPoll = 0, inicio = 0;
        while (running) {
            try {
                long now = System.currentTimeMillis();
                if (rec == null || now - lastPoll >= 500) { lastPoll = now; mode = am.getMode(); }
                boolean inCall = mode == AudioManager.MODE_IN_CALL;
                if (inCall && rec == null) {
                    AudioFormat f = new AudioFormat.Builder().setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
                    int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    AudioRecord r = new AudioRecord.Builder().setContext(ctx).setAudioSource(4)
                            .setAudioFormat(f).setBufferSizeInBytes(Math.max(min, 9600) * 4).build();
                    try {
                        r.startRecording();
                        File nf = new File(dir, "operadora_" + stamp() + ".wav");
                        ocupados.add(nf.getPath());
                        wav = new Wav(nf, RATE, 1);
                        inicio = now;
                        rec = r;
                        log("ligacao de operadora: gravando " + wav.name());
                    } catch (Throwable t) {
                        r.release();
                        throw t;
                    }
                } else if (!inCall && rec != null) {
                    try { rec.stop(); } catch (Throwable t) { }
                    rec.release();
                    rec = null;
                    log(String.format("fim: %s (%.0f s)", wav.name(), wav.seconds()));
                    wav.close();
                    Chamadas.fimOperadora(wav.file, inicio);
                    wav = null;
                }
                if (rec != null) {
                    int n = rec.read(b, 0, b.length);
                    if (n > 0) wav.write(b, 0, n); else Thread.sleep(20);
                } else {
                    Thread.sleep(250);
                }
            } catch (Throwable t) {
                log("operadora: " + t);
                try { Thread.sleep(3000); } catch (InterruptedException e) { }
            }
        }
        if (rec != null) { try { rec.stop(); } catch (Throwable t) { } rec.release(); }
        if (wav != null) wav.close();
    }

    static int toMono(byte[] st, int n, byte[] out) {
        int j = 0;
        for (int i = 0; i + 3 < n; i += 4) {
            int l = (short) ((st[i] & 0xff) | (st[i + 1] << 8));
            int r = (short) ((st[i + 2] & 0xff) | (st[i + 3] << 8));
            int m = (l + r) / 2;
            out[j++] = (byte) m;
            out[j++] = (byte) (m >> 8);
        }
        return j;
    }

    static final class Wav {
        final File file;
        final RandomAccessFile f;
        final int rate, ch;
        long data, lastPatch;

        Wav(File file, int rate, int ch) throws IOException {
            this.file = file; this.rate = rate; this.ch = ch;
            f = new RandomAccessFile(file, "rw");
            f.setLength(0);
            header();
        }

        String name() { return file.getName(); }

        double seconds() { return data / (double) (rate * ch * 2); }

        void write(byte[] b, int off, int n) throws IOException {
            f.write(b, off, n);
            data += n;
            long now = System.currentTimeMillis();
            if (now - lastPatch > 5000) { patch(); lastPatch = now; }
        }

        void close() {
            try { patch(); f.close(); } catch (IOException e) { log("erro ao fechar " + name() + ": " + e); }
        }

        private void patch() throws IOException {
            long p = f.getFilePointer();
            f.seek(0);
            header();
            f.seek(p);
        }

        private void header() throws IOException {
            byte[] h = new byte[44];
            put(h, 0, "RIFF"); le(h, 4, 36 + data, 4); put(h, 8, "WAVE"); put(h, 12, "fmt ");
            le(h, 16, 16, 4); le(h, 20, 1, 2); le(h, 22, ch, 2); le(h, 24, rate, 4);
            le(h, 28, rate * ch * 2, 4); le(h, 32, ch * 2, 2); le(h, 34, 16, 2);
            put(h, 36, "data"); le(h, 40, data, 4);
            f.write(h);
        }

        static void put(byte[] h, int o, String s) { for (int i = 0; i < 4; i++) h[o + i] = (byte) s.charAt(i); }

        static void le(byte[] h, int o, long v, int bytes) { for (int i = 0; i < bytes; i++) h[o + i] = (byte) (v >> (8 * i)); }
    }
}
