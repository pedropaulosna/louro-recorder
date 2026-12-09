package louro;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Transcreve cada gravacao pela OpenRouter e salva "<mesmo nome>.txt" ao lado do audio.
 * Estereo (chamada pela internet): cada canal vai separado (esquerdo = outra pessoa, direito = dono do celular),
 * entao quem falou cada frase e certo; as frases sao juntadas pela hora em que comecam.
 * Mono (operadora e gravacoes antigas): um pedido so, o modelo indica quem fala.
 * Chave: /data/local/tmp/louro_openrouter.key (nunca vai para o log). Ajustes: /data/local/tmp/louro.conf
 * (modelo=..., dono=...).
 */
final class Transcricao {
    static final String CHAVE = "/data/local/tmp/louro_openrouter.key";
    static final String CONF = "/data/local/tmp/louro.conf";
    static final String API = "https://openrouter.ai/api/v1/chat/completions";
    static final String MODELO = "google/gemini-2.5-flash-lite";
    static final int SR = 16000;
    static final int TRECHO_S = 240;   // cada pedido leva no maximo 4 min de audio
    static final LinkedBlockingQueue<File> fila = new LinkedBlockingQueue<File>();
    static final Set<String> naFila = Collections.synchronizedSet(new HashSet<String>());
    static final Map<String, long[]> espera = new HashMap<String, long[]>();   // caminho -> {proxima tentativa, tentativas}
    static File pasta;
    static boolean avisouSemChave;

    static void iniciar(File dir) {
        pasta = dir;
        Thread t = new Thread(new Runnable() {
            public void run() { laco(); }
        }, "transcricao");
        t.setDaemon(true);
        t.start();
    }

    static void enfileirar(File f) {
        if (f != null && naFila.add(f.getPath())) fila.offer(f);
    }

    static void laco() {
        Chamadas.dormir(20000);
        long ultima = 0;
        while (Main.running) {
            long agora = System.currentTimeMillis();
            if (agora - ultima > 5 * 60000) {
                ultima = agora;
                varrer();
            }
            File f;
            try { f = fila.poll(30, TimeUnit.SECONDS); } catch (InterruptedException e) { return; }
            if (f == null) continue;
            naFila.remove(f.getPath());
            try { processar(f); } catch (Throwable t) { Main.log("transcricao: " + t); }
        }
    }

    /** Procura gravacoes sem transcricao (por exemplo, feitas sem internet). */
    static void varrer() {
        if (lerChave() == null) {
            if (!avisouSemChave) Main.log("transcricao: falta a chave da OpenRouter em " + CHAVE);
            avisouSemChave = true;
            return;
        }
        File[] l = pasta.listFiles();
        if (l == null) return;
        Arrays.sort(l);
        for (File f : l) if (f.getName().endsWith(".wav") && pendente(f)) enfileirar(f);
    }

    static File txt(File wav) {
        String n = wav.getName();
        return new File(wav.getParentFile(), n.substring(0, n.length() - 4) + ".txt");
    }

    static boolean pendente(File f) {
        if (Main.ocupados.contains(f.getPath()) || txt(f).exists() || f.length() < 44 + 32000) return false;
        synchronized (espera) {
            long[] e = espera.get(f.getPath());
            return e == null || e[0] <= System.currentTimeMillis();
        }
    }

    static void processar(File f) throws Exception {
        if (!f.exists() || !pendente(f)) return;
        String chave = lerChave();
        if (chave == null) {
            if (!avisouSemChave) Main.log("transcricao: falta a chave da OpenRouter em " + CHAVE);
            avisouSemChave = true;
            return;
        }
        avisouSemChave = false;
        try {
            Main.log("transcrevendo: " + f.getName());
            String texto = transcrever(f, chave, null);
            gravar(txt(f), texto);
            synchronized (espera) { espera.remove(f.getPath()); }
            Main.log("transcricao pronta: " + txt(f).getName());
        } catch (ErroDefinitivo e) {
            gravar(txt(f), "Não foi possível transcrever esta gravação: " + e.getMessage() + "\n");
            Main.log("transcricao de " + f.getName() + " desistiu: " + e.getMessage());
        } catch (Throwable e) {
            long min;
            synchronized (espera) {
                long[] st = espera.get(f.getPath());
                if (st == null) espera.put(f.getPath(), st = new long[2]);
                st[1]++;
                min = Math.min(60, 1L << Math.min(6, st[1]));
                st[0] = System.currentTimeMillis() + min * 60000;
            }
            Main.log("transcricao de " + f.getName() + " falhou (" + e.getMessage() + "); tento de novo em " + min + " min");
        }
    }

    // ---------- transcricao de um arquivo ----------

    static String transcrever(File f, String chave, String modeloForcado) throws Exception {
        Properties conf = lerConf();
        String modelo = modeloForcado != null ? modeloForcado : conf.getProperty("modelo", MODELO).trim();
        String dono = conf.getProperty("dono", "").trim();     // vazio: o dono aparece como "Eu"
        String rotDono = dono.isEmpty() ? "Eu" : dono;
        Meta m = Meta.de(f);
        String rotOutro = m.contato != null ? m.contato : "Outra pessoa";
        String outro = m.contato != null ? m.contato : "a outra pessoa";
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            Wav w = Wav.ler(r);
            if (w.bits != 16 || (w.rate != 16000 && w.rate != 48000) || w.ch < 1 || w.ch > 2)
                throw new ErroDefinitivo("formato de áudio inesperado (" + w.rate + " Hz, " + w.ch + " canais)");
            boolean separado = w.ch == 2 && w.rate == 16000;
            long total = w.quadros() * SR / w.rate;
            List<Fala> falas = new ArrayList<Fala>();
            double[] custo = { 0 };
            long s0 = 0;
            while (s0 < total) {
                long s1 = Math.min(total, s0 + TRECHO_S * (long) SR);
                short[][] c = w.trecho(r, s0, s1, separado);
                int n = c[0].length;
                if (s1 < total) {
                    n = quieto(c, Math.max(0, n - 30 * SR), n);
                    for (int k = 0; k < c.length; k++) c[k] = Arrays.copyOf(c[k], n);
                    s1 = s0 + n;
                }
                double base = s0 / (double) SR, dur = n / (double) SR;
                if (separado) {
                    for (int k = 0; k < 2; k++) {
                        if (!temVoz(c[k])) continue;
                        String resp = pedir(chave, modelo, promptCanal(m.origem, dono, outro, k == 1), c[k], custo);
                        List<Fala> fs = ler(resp, k == 0 ? rotOutro : rotDono, dur, false);
                        ajustar(fs, inicios(c[k]));
                        for (Fala x : fs) { x.t += base; x.canal = k; falas.add(x); }
                    }
                } else if (temVoz(c[0])) {
                    String resp = pedir(chave, modelo, promptMisto(m.origem, dono, rotDono, outro, rotOutro), c[0], custo);
                    for (Fala x : ler(resp, null, dur, true)) { x.t += base; falas.add(x); }
                }
                s0 = s1;
            }
            Collections.sort(falas, new Comparator<Fala>() {
                public int compare(Fala a, Fala b) { return Double.compare(a.t, b.t); }
            });
            return montar(m, separado, rotDono, rotOutro, modelo, custo[0], falas, total / (double) SR);
        } finally {
            r.close();
        }
    }

    static String promptCanal(String origem, String dono, String outro, boolean doDono) {
        String vozDe = doDono ? (dono.isEmpty() ? "do dono do celular" : "de " + dono + ", o dono do celular")
                : (outro.equals("a outra pessoa") ? "da outra pessoa" : "de " + outro);
        return "Transcreva este áudio. É um trecho de uma ligação de " + origem + " gravada no celular "
                + (dono.isEmpty() ? "do dono" : "de " + dono)
                + ", em português do Brasil. Neste áudio aparece somente a voz " + vozDe
                + "; a voz da outra pessoa da ligação foi separada e não está aqui.\n\n"
                + "Regras:\n"
                + "- Escreva exatamente o que é falado, palavra por palavra. Não resuma, não corrija e não traduza.\n"
                + "- Uma linha por frase, no formato: [mm:ss] texto\n"
                + "- [mm:ss] é o momento deste áudio em que a frase começa.\n"
                + "- Se um trecho não der para entender, escreva (inaudível). Não invente nada.\n"
                + "- Ignore toque de chamada, bipes e ruídos.\n"
                + "- Se não houver fala nenhuma, responda só: (sem fala)";
    }

    static String promptMisto(String origem, String dono, String rotDono, String outro, String rotOutro) {
        return "Transcreva este áudio. É um trecho de uma ligação de " + origem + " gravada no celular "
                + (dono.isEmpty() ? "do dono" : "de " + dono)
                + ", em português do Brasil. Falam " + (dono.isEmpty() ? "o dono do celular" : dono + " (o dono do celular)")
                + " e " + outro + ".\n\n"
                + "Regras:\n"
                + "- Escreva exatamente o que cada pessoa fala, palavra por palavra. Não resuma, não corrija e não traduza.\n"
                + "- Uma linha por fala, no formato: [mm:ss] Nome: texto\n"
                + "- [mm:ss] é o momento deste áudio em que a fala começa. Nome é " + rotDono + (dono.isEmpty() ? " (o dono do celular)" : "") + " ou " + rotOutro
                + "; se não der para saber quem falou, use ?.\n"
                + "- Se um trecho não der para entender, escreva (inaudível). Não invente nada.\n"
                + "- Ignore toque de chamada, bipes e ruídos.\n"
                + "- Se não houver fala nenhuma, responda só: (sem fala)";
    }

    static String montar(Meta m, boolean separado, String dono, String outro, String modelo, double custo,
                         List<Fala> falas, double durTotal) {
        StringBuilder sb = new StringBuilder();
        sb.append("Ligação: ").append(m.titulo).append('\n');
        sb.append("Início: ").append(m.quando).append(" · duração ").append(tempo(durTotal, durTotal >= 3600)).append('\n');
        if (separado) sb.append("Quem fala: ").append(outro).append(" (canal esquerdo) e ").append(dono)
                .append(" (canal direito, dono do celular)\n");
        else sb.append("Áudio com as vozes juntas: quem fala em cada linha foi deduzido pela transcrição.\n");
        sb.append("Transcrição automática: ").append(modelo).append(" (OpenRouter), ")
                .append(new SimpleDateFormat("dd/MM/yyyy HH:mm").format(new Date())).append(" · tempos aproximados");
        if (custo > 0) sb.append(String.format(Locale.US, " · custo US$ %.4f", custo));
        sb.append("\n\n");
        if (falas.isEmpty()) sb.append("(nenhuma fala reconhecida)\n");
        for (Fala x : falas) {
            sb.append('[').append(tempo(x.t, durTotal >= 3600)).append("] ")
                    .append(x.quem == null || x.quem.isEmpty() ? "?" : x.quem).append(": ").append(x.texto).append('\n');
        }
        return sb.toString();
    }

    static String tempo(double s, boolean horas) {
        long t = Math.max(0, Math.round(Math.floor(s)));
        if (horas) return String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60);
        return String.format(Locale.US, "%02d:%02d", t / 60, t % 60);
    }

    // ---------- resposta do modelo ----------

    static final class Fala {
        double t;
        String quem, texto;
        int canal = -1;

        Fala(double t, String quem, String texto) { this.t = t; this.quem = quem; this.texto = texto; }
    }

    static final Pattern P_LINHA = Pattern.compile(
            "^(?:[-*•]\\s*)?[\\[(]?\\s*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?:[.,]\\d+)?\\s*[\\])]?\\s*[-–—:]?\\s*(.*)$");
    static final Pattern P_NOME = Pattern.compile("^\\**([^:*\\[\\]]{1,40}?)\\**\\s*:\\s*(.+)$");

    static List<Fala> ler(String resp, String quem, double dur, boolean misto) {
        List<Fala> out = new ArrayList<Fala>();
        if (resp == null) return out;
        for (String l : resp.split("\n")) {
            String s = l.trim();
            if (s.isEmpty() || s.startsWith("```")) continue;
            Matcher m = P_LINHA.matcher(s);
            if (m.matches()) {
                int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
                double t = m.group(3) != null ? a * 3600 + b * 60 + Integer.parseInt(m.group(3)) : a * 60 + b;
                if (t > dur + 1) t = dur;
                String txt = m.group(4).trim(), q = quem;
                if (misto) {
                    Matcher n = P_NOME.matcher(txt);
                    if (n.matches()) { q = n.group(1).trim(); txt = n.group(2).trim(); } else q = "?";
                } else if (quem != null && txt.toLowerCase().startsWith(quem.toLowerCase() + ":")) {
                    txt = txt.substring(quem.length() + 1).trim();
                }
                if (!txt.isEmpty() && !semFala(txt)) out.add(new Fala(t, q, txt));
            } else if (!out.isEmpty() && !semFala(s)) {
                Fala x = out.get(out.size() - 1);
                x.texto += " " + s;
            }
        }
        return out;
    }

    static boolean semFala(String s) {
        return s.toLowerCase().replaceAll("[()\\[\\].]", "").trim().equals("sem fala");
    }

    // ---------- audio ----------

    /** O modelo erra o tempo em ate ~2 s: puxa cada frase para o inicio de fala mais proximo no proprio canal. */
    static void ajustar(List<Fala> fs, List<Double> inicios) {
        double ultimo = -1;
        for (Fala x : fs) {
            double best = -1, bd = 2.51;
            for (double o : inicios) {
                if (o < ultimo) continue;
                double d = Math.abs(o - x.t);
                if (d < bd) { bd = d; best = o; }
            }
            if (best >= 0) { x.t = best; ultimo = best; }
        }
    }

    /** Momentos (s) em que a fala comeca depois de pelo menos 260 ms de silencio. */
    static List<Double> inicios(short[] x) {
        int F = 320, nf = x.length / F;
        List<Double> on = new ArrayList<Double>();
        if (nf == 0) return on;
        double[] db = new double[nf];
        for (int i = 0; i < nf; i++) {
            double s = 0;
            for (int j = 0; j < F; j++) { double v = x[i * F + j]; s += v * v; }
            db[i] = 10 * Math.log10(s / F + 1);
        }
        double[] o = db.clone();
        Arrays.sort(o);
        double lim = Math.max(o[nf / 10] + 12, 49.5);
        int quieto = 1000;
        for (int i = 0; i < nf; i++) {
            if (db[i] > lim) {
                if (quieto >= 13) on.add(i * F / (double) SR);
                quieto = 0;
            } else quieto++;
        }
        return on;
    }

    static boolean temVoz(short[] x) {
        int F = 320, n = 0;
        for (int i = 0; i + F <= x.length; i += F) {
            double s = 0;
            for (int j = 0; j < F; j++) { double v = x[i + j]; s += v * v; }
            if (s / F > 300 * 300 && ++n >= 15) return true;   // 0,3 s com som
        }
        return false;
    }

    /** Fim do trecho no ponto mais quieto (janela de 300 ms) entre a e b. */
    static int quieto(short[][] c, int a, int b) {
        int W = 4800, best = b;
        double bestE = Double.MAX_VALUE;
        for (int i = a; i + W <= b; i += 1600) {
            double e = 0;
            for (short[] ch : c) for (int j = i; j < i + W; j++) e += (double) ch[j] * ch[j];
            if (e < bestE) { bestE = e; best = i + W / 2; }
        }
        return best;
    }

    static byte[] wav16(short[] pcm) {
        int n = pcm.length * 2;
        byte[] b = new byte[44 + n];
        Main.Wav.put(b, 0, "RIFF"); Main.Wav.le(b, 4, 36 + n, 4); Main.Wav.put(b, 8, "WAVE"); Main.Wav.put(b, 12, "fmt ");
        Main.Wav.le(b, 16, 16, 4); Main.Wav.le(b, 20, 1, 2); Main.Wav.le(b, 22, 1, 2); Main.Wav.le(b, 24, SR, 4);
        Main.Wav.le(b, 28, SR * 2, 4); Main.Wav.le(b, 32, 2, 2); Main.Wav.le(b, 34, 16, 2);
        Main.Wav.put(b, 36, "data"); Main.Wav.le(b, 40, n, 4);
        for (int i = 0; i < pcm.length; i++) { b[44 + 2 * i] = (byte) pcm[i]; b[45 + 2 * i] = (byte) (pcm[i] >> 8); }
        return b;
    }

    static final class Wav {
        int ch, rate, bits;
        long off, len;

        long quadros() { return len / (ch * 2); }

        static Wav ler(RandomAccessFile r) throws Exception {
            byte[] h = new byte[12];
            r.seek(0);
            r.readFully(h);
            if (!new String(h, 0, 4, "US-ASCII").equals("RIFF") || !new String(h, 8, 4, "US-ASCII").equals("WAVE"))
                throw new ErroDefinitivo("não é um arquivo WAV");
            Wav w = new Wav();
            long pos = 12, tam = r.length();
            while (pos + 8 <= tam) {
                byte[] c = new byte[8];
                r.seek(pos);
                r.readFully(c);
                String id = new String(c, 0, 4, "US-ASCII");
                long sz = (c[4] & 0xff) | (c[5] & 0xff) << 8 | (c[6] & 0xff) << 16 | (long) (c[7] & 0xff) << 24;
                if (id.equals("fmt ")) {
                    byte[] f = new byte[16];
                    r.readFully(f);
                    w.ch = (f[2] & 0xff) | (f[3] & 0xff) << 8;
                    w.rate = (f[4] & 0xff) | (f[5] & 0xff) << 8 | (f[6] & 0xff) << 16 | (f[7] & 0xff) << 24;
                    w.bits = (f[14] & 0xff) | (f[15] & 0xff) << 8;
                } else if (id.equals("data")) {
                    w.off = pos + 8;
                    w.len = tam - w.off;   // o arquivo pode ter sido fechado sem atualizar o cabecalho
                    break;
                }
                pos += 8 + sz + (sz & 1);
            }
            if (w.off == 0 || w.ch == 0) throw new ErroDefinitivo("WAV sem dados");
            return w;
        }

        /** Amostras s0..s1 a 16 kHz. Estereo separado: [0] = esquerdo, [1] = direito; senao [0] = mono. */
        short[][] trecho(RandomAccessFile r, long s0, long s1, boolean separado) throws IOException {
            int n = (int) (s1 - s0), fb = ch * 2;
            if (rate == 16000) {
                short[][] out = new short[separado ? 2 : 1][n];
                byte[] b = new byte[fb * 16000];
                r.seek(off + s0 * fb);
                for (int i = 0; i < n; ) {
                    int k = Math.min(16000, n - i);
                    r.readFully(b, 0, k * fb);
                    for (int j = 0; j < k; j++) {
                        int p = j * fb;
                        short a = (short) ((b[p] & 0xff) | (b[p + 1] << 8));
                        if (ch == 1) { out[0][i + j] = a; continue; }
                        short d = (short) ((b[p + 2] & 0xff) | (b[p + 3] << 8));
                        if (separado) { out[0][i + j] = a; out[1][i + j] = d; } else out[0][i + j] = (short) ((a + d) / 2);
                    }
                    i += k;
                }
                return out;
            }
            short[][] out = new short[1][n];   // 48 kHz -> 16 kHz
            Main.Dec3 dec = new Main.Dec3();
            byte[] b = new byte[fb * 4800], mono = new byte[2 * 4800];
            short[] tmp = new short[1700];
            r.seek(off + s0 * 3 * fb);
            long resta = (long) n * 3;
            for (int i = 0; i < n && resta > 0; ) {
                int k = (int) Math.min(4800, resta);
                r.readFully(b, 0, k * fb);
                int mb;
                if (ch == 1) { System.arraycopy(b, 0, mono, 0, k * 2); mb = k * 2; } else mb = Main.toMono(b, k * fb, mono);
                int got = dec.process(mono, mb, tmp);
                for (int j = 0; j < got && i < n; j++) out[0][i++] = tmp[j];
                resta -= k;
            }
            return out;
        }
    }

    // ---------- nome do arquivo -> dados da ligacao ----------

    static final class Meta {
        String origem = "internet", titulo, quando = "?", contato;

        static final Pattern P_NOVO = Pattern.compile(
                "^(\\d{4})-(\\d{2})-(\\d{2}) (\\d{2})h(\\d{2}) (\\S+) (.+?)(?: \\(\\d+\\))?\\.wav$");
        static final Pattern P_VELHO = Pattern.compile(
                "^(internet|operadora)_(\\d{4})-(\\d{2})-(\\d{2})_(\\d{2})-(\\d{2})-(\\d{2})\\.wav$");

        static Meta de(File f) {
            Meta m = new Meta();
            String n = f.getName();
            Matcher a = P_NOVO.matcher(n);
            if (a.matches()) {
                m.quando = a.group(3) + "/" + a.group(2) + "/" + a.group(1) + " " + a.group(4) + ":" + a.group(5);
                m.origem = a.group(6);
                String rel = a.group(7);
                m.titulo = m.origem + " · " + rel;
                String c = null;
                if (rel.startsWith("eu → ") || rel.startsWith("eu ↔ ")) c = rel.substring(5);
                else if (rel.endsWith(" → eu")) c = rel.substring(0, rel.length() - 5);
                if (c != null && !c.equals("desconhecido")) m.contato = c.trim();
                if (m.origem.equals("Audio")) { m.origem = "internet"; m.titulo = "som de chamada sem ligação"; }
                return m;
            }
            Matcher b = P_VELHO.matcher(n);
            if (b.matches()) {
                m.quando = b.group(4) + "/" + b.group(3) + "/" + b.group(2) + " " + b.group(5) + ":" + b.group(6);
                m.origem = b.group(1).equals("operadora") ? "telefone" : "internet (WhatsApp)";
                m.titulo = m.origem + " · gravação antiga, sem nome do contato";
                return m;
            }
            m.titulo = n;
            return m;
        }
    }

    // ---------- OpenRouter ----------

    static final class ErroDefinitivo extends Exception {
        ErroDefinitivo(String m) { super(m); }
    }

    static String pedir(String chave, String modelo, String prompt, short[] pcm, double[] custo) throws Exception {
        byte[] b64 = java.util.Base64.getEncoder().encode(wav16(pcm));
        byte[] pre = ("{\"model\":" + JSONObject.quote(modelo) + ",\"temperature\":0,\"usage\":{\"include\":true},"
                + "\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":" + JSONObject.quote(prompt)
                + "},{\"type\":\"input_audio\",\"input_audio\":{\"format\":\"wav\",\"data\":\"").getBytes("UTF-8");
        byte[] suf = "\"}}]}]}".getBytes("UTF-8");
        HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
        try {
            c.setConnectTimeout(30000);
            c.setReadTimeout(300000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Authorization", "Bearer " + chave);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("X-Title", "Louro Recorder");
            c.setFixedLengthStreamingMode((long) pre.length + b64.length + suf.length);
            OutputStream os = c.getOutputStream();
            os.write(pre);
            os.write(b64);
            os.write(suf);
            os.close();
            int code = c.getResponseCode();
            String body = lerTudo(code >= 400 ? c.getErrorStream() : c.getInputStream());
            JSONObject o = null;
            try { o = new JSONObject(body); } catch (Throwable t) { }
            JSONObject err = o == null ? null : o.optJSONObject("error");
            if (code != 200 || err != null) {
                String msg = err != null ? err.optString("message") : body;
                int cod = err != null && code == 200 ? err.optInt("code", 500) : code;
                msg = "HTTP " + cod + (msg == null || msg.isEmpty() ? "" : ": " + (msg.length() > 200 ? msg.substring(0, 200) : msg));
                if (cod == 400 || cod == 413) throw new ErroDefinitivo(msg);
                throw new IOException(msg);
            }
            if (o == null) throw new IOException("resposta que não é JSON");
            JSONObject u = o.optJSONObject("usage");
            if (u != null) custo[0] += u.optDouble("cost", 0);
            JSONArray ch = o.optJSONArray("choices");
            JSONObject msg = ch == null || ch.length() == 0 ? null : ch.optJSONObject(0).optJSONObject("message");
            Object cont = msg == null ? null : msg.opt("content");
            if (cont instanceof String) return (String) cont;
            if (cont instanceof JSONArray) {
                StringBuilder sb = new StringBuilder();
                JSONArray a = (JSONArray) cont;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject p = a.optJSONObject(i);
                    if (p != null) sb.append(p.optString("text"));
                }
                return sb.toString();
            }
            return "";
        } finally {
            c.disconnect();
        }
    }

    static String lerTudo(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }

    static String lerChave() {
        try {
            File f = new File(CHAVE);
            if (!f.exists()) return null;
            String k = lerTudo(new FileInputStream(f)).trim();
            return k.isEmpty() ? null : k;
        } catch (Throwable t) {
            return null;
        }
    }

    static Properties lerConf() {
        Properties p = new Properties();
        try {
            File f = new File(CONF);
            if (f.exists()) {
                InputStream in = new FileInputStream(f);
                p.load(new java.io.InputStreamReader(in, "UTF-8"));
                in.close();
            }
        } catch (Throwable t) { }
        return p;
    }

    /** Grava num arquivo temporario e troca no fim, para o app nunca ler pela metade. */
    static void gravar(File destino, String texto) throws IOException {
        File tmp = new File(destino.getParentFile(), "." + destino.getName() + ".tmp");
        FileOutputStream o = new FileOutputStream(tmp);
        o.write(texto.getBytes("UTF-8"));
        o.close();
        if (!tmp.renameTo(destino)) {
            destino.delete();
            if (!tmp.renameTo(destino)) throw new IOException("não consegui salvar " + destino.getName());
        }
    }

    /** Teste de rede: app_process / louro.Main --rede (lista publica de modelos, sem chave). */
    static void testeRede() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("https://openrouter.ai/api/v1/models").openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        int code = c.getResponseCode();
        String body = lerTudo(code >= 400 ? c.getErrorStream() : c.getInputStream());
        System.out.println("OpenRouter respondeu HTTP " + code + ", " + body.length() + " caracteres");
    }

    /** Teste: app_process / louro.Main --transcrever <arquivo.wav> [modelo] [saida.txt] */
    static void cli(String[] args) throws Exception {
        String chave = lerChave();
        if (chave == null) { System.out.println("falta a chave em " + CHAVE); return; }
        File f = new File(args[1]);
        String modelo = args.length > 2 && !args[2].isEmpty() ? args[2] : null;
        long t0 = System.currentTimeMillis();
        String texto = transcrever(f, chave, modelo);
        File saida = args.length > 3 ? new File(args[3]) : txt(f);
        gravar(saida, texto);
        System.out.println("salvo em " + saida + " (" + (System.currentTimeMillis() - t0) / 1000 + " s)");
    }
}
