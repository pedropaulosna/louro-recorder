package louro;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Da o nome final a cada gravacao: "2026-12-08 13h46 WhatsApp eu → Maria.wav".
 * - WhatsApp: direcao pelo historico do Telecom (MO = eu liguei, MT = me ligaram); nome do contato pela
 *   notificacao da chamada (dumpsys notification --noredact), lida enquanto a chamada esta em andamento.
 * - Telefone (operadora): direcao e nome pelo registro de chamadas do Android.
 */
final class Chamadas {
    static final ExecutorService fila = Executors.newSingleThreadExecutor(new ThreadFactory() {
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "nomes");
            t.setDaemon(true);
            return t;
        }
    });
    static volatile String contato, contatoPkg;
    static volatile long procurarAte, inicioChamada;
    static final File CHAMADA = new File("/sdcard/Louro/.chamada");   // escrito pelo app Louro (acesso as notificacoes)
    static Thread procura;

    // ---------- chamada pela internet ----------

    /** Comecou a gravar uma chamada pela internet: procura o nome do contato na notificacao da chamada. */
    static synchronized void inicioInternet(long t0) {
        contato = null;
        contatoPkg = null;
        inicioChamada = t0;
        procurarAte = System.currentTimeMillis() + 120000;
        if (procura != null && procura.isAlive()) return;
        procura = new Thread(new Runnable() {
            public void run() { procurarNome(); }
        }, "contato");
        procura.setDaemon(true);
        procura.start();
    }

    static void procurarNome() {
        while (Main.running && System.currentTimeMillis() < procurarAte && contato == null) {
            try {
                String[] r = nomeDoApp(inicioChamada);
                if (r == null) r = nomeDaNotificacao();
                if (r != null) {
                    contatoPkg = r[0];
                    contato = r[1];
                    Main.log("contato da chamada: " + r[1]);
                    return;
                }
            } catch (Throwable t) {
                Main.log("contato: " + t);
            }
            dormir(3000);
        }
    }

    static void fimInternet(final File f, final long t0, final boolean viuChamada) {
        procurarAte = 0;
        String[] app = nomeDoApp(t0);   // a notificacao e atualizada quando a chamada conecta: pega o nome mais novo
        final String nome = app != null ? app[1] : contato, pkgN = app != null ? app[0] : contatoPkg;
        final String pkgV = Main.voipPkgEm >= t0 - 120000 ? Main.voipPkg : null;
        fila.execute(new Runnable() {
            public void run() {
                File novo = f;
                try {
                    dormir(1500);
                    String[] tel = telecom(t0, false);
                    String pkg = tel != null && tel[0] != null ? tel[0] : pkgV != null ? pkgV : pkgN;
                    if (tel == null && !viuChamada && nome == null) {
                        novo = renomear(f, t0, null, 0, null);
                    } else {
                        int dir = tel == null ? 0 : "out".equals(tel[1]) ? 1 : -1;
                        novo = renomear(f, t0, origem(pkg), dir, nome);
                    }
                } catch (Throwable t) {
                    Main.log("nome da gravacao: " + t);
                } finally {
                    Main.ocupados.remove(f.getPath());
                }
                Transcricao.enfileirar(novo);
            }
        });
    }

    // ---------- ligacao de operadora ----------

    static void fimOperadora(final File f, final long t0) {
        fila.execute(new Runnable() {
            public void run() {
                File novo = f;
                try {
                    dormir(3000);   // o registro de chamadas e gravado quando a ligacao termina
                    String[] r = registro(t0);
                    int dir = r == null || r[0] == null ? 0 : "out".equals(r[0]) ? 1 : -1;
                    novo = renomear(f, t0, "Telefone", dir, r == null ? null : r[1]);
                } catch (Throwable t) {
                    Main.log("nome da gravacao: " + t);
                } finally {
                    Main.ocupados.remove(f.getPath());
                }
                Transcricao.enfileirar(novo);
            }
        });
    }

    // ---------- nome do arquivo ----------

    static File renomear(File f, long t0, String origem, int dir, String quem) {
        String base = new SimpleDateFormat("yyyy-MM-dd HH'h'mm").format(new Date(t0));
        if (origem == null) {
            base += " Audio sem ligacao";
        } else {
            String q = limpa(quem);
            if (q.isEmpty()) q = "desconhecido";
            base += " " + origem + " " + (dir > 0 ? "eu → " + q : dir < 0 ? q + " → eu" : "eu ↔ " + q);
        }
        File pasta = f.getParentFile();
        File dst = new File(pasta, base + ".wav");
        for (int i = 2; dst.exists(); i++) dst = new File(pasta, base + " (" + i + ").wav");
        if (f.renameTo(dst)) {
            Main.log("gravacao salva como: " + dst.getName());
            return dst;
        }
        Main.log("nao consegui renomear " + f.getName() + " para " + dst.getName());
        return f;
    }

    /** Tira do nome o que atrapalha em nome de arquivo (Android e Windows) e emojis. */
    static String limpa(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || " .,-'()&+".indexOf(c) >= 0) b.append(c);
            else if (Character.isWhitespace(c)) b.append(' ');
        }
        String r = b.toString().replaceAll("\\s+", " ").trim();
        while (r.endsWith(".")) r = r.substring(0, r.length() - 1).trim();
        return r.length() > 40 ? r.substring(0, 40).trim() : r;
    }

    static String origem(String pkg) {
        if (pkg == null) return "Internet";
        if (pkg.startsWith("com.whatsapp")) return "WhatsApp";
        if (pkg.startsWith("org.telegram") || pkg.startsWith("org.thunderdog")) return "Telegram";
        if (pkg.equals("com.google.android.apps.tachyon")) return "Meet";
        if (pkg.startsWith("com.instagram")) return "Instagram";
        if (pkg.startsWith("com.facebook.orca")) return "Messenger";
        if (pkg.startsWith("com.microsoft.teams") || pkg.startsWith("com.skype")) return "Teams";
        if (pkg.startsWith("com.discord")) return "Discord";
        if (pkg.equals("com.android.phone")) return "Telefone";
        return "Internet";
    }

    // ---------- Telecom: quem ligou para quem ----------

    static final Pattern P_CALL = Pattern.compile("Call ?TC@\\d+ .*\\((MO|MT) - ");
    static final Pattern P_ACCT = Pattern.compile("Target PhoneAccount: ComponentInfo\\{([^/}]+)/");
    static final Pattern P_CREATED = Pattern.compile("^\\s*(\\d{2}):(\\d{2}):(\\d{2})\\.\\d+ - CREATED");

    /** {pacote, "out"|"in"} da chamada registrada no Telecom mais perto do inicio da gravacao. */
    static String[] telecom(long t0, boolean operadora) {
        String out = run(20000, "/system/bin/dumpsys", "telecom");
        if (out == null) return null;
        int h = out.indexOf("Historical Events:");
        if (h < 0) return null;
        int tod0 = horaDoDia(t0);
        String[] best = null;
        int bestD = Integer.MAX_VALUE;
        String dir = null, pkg = null;
        int created = -1;
        String[] lines = out.substring(h).split("\n");
        for (int i = 0; i <= lines.length; i++) {
            String l = i < lines.length ? lines[i] : null;
            Matcher m = l == null ? null : P_CALL.matcher(l);
            if (l == null || m.find()) {
                if (dir != null && created >= 0 && pkg != null && operadora == pkg.equals("com.android.phone")) {
                    int d = ((tod0 - created) % 86400 + 86400) % 86400;   // quanto antes da gravacao a chamada foi criada
                    int dist = d <= 600 ? d : d >= 86400 - 30 ? 86400 - d : -1;
                    if (dist >= 0 && dist < bestD) {
                        bestD = dist;
                        best = new String[] { pkg, dir };
                    }
                }
                if (l == null) break;
                dir = "MO".equals(m.group(1)) ? "out" : "in";
                pkg = null;
                created = -1;
                continue;
            }
            if (dir == null) continue;
            if (pkg == null) {
                Matcher a = P_ACCT.matcher(l);
                if (a.find()) pkg = a.group(1);
            }
            if (created < 0) {
                Matcher c = P_CREATED.matcher(l);
                if (c.find()) created = Integer.parseInt(c.group(1)) * 3600 + Integer.parseInt(c.group(2)) * 60 + Integer.parseInt(c.group(3));
            }
        }
        return best;
    }

    static int horaDoDia(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(Calendar.HOUR_OF_DAY) * 3600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND);
    }

    // ---------- notificacao da chamada: nome do contato ----------

    static final Pattern P_PKG = Pattern.compile("pkg=(\\S+)");
    static final Pattern P_CAT = Pattern.compile("category=(\\S+)");
    static final Pattern P_CANAL = Pattern.compile("channel=(\\S+)");

    /** {pacote, nome} da notificacao de chamada do WhatsApp; guarda um resumo em /data/local/tmp/louro_notif.txt. */
    static String[] nomeDaNotificacao() {
        String out = run(20000, "/system/bin/dumpsys", "notification", "--noredact");
        if (out == null) return null;
        StringBuilder diag = new StringBuilder();
        String[] best = null;
        String pkg = null, cat = null, canal = null, titulo = null, texto = null, modelo = null, tipo = null;
        String[] lines = out.split("\n");
        for (int i = 0; i <= lines.length; i++) {
            String l = i < lines.length ? lines[i] : null;
            if (l == null || l.contains("NotificationRecord(")) {
                if (pkg != null && pkg.startsWith("com.whatsapp")) {
                    boolean chamada = "call".equals(cat) || (modelo != null && modelo.contains("CallStyle")) || tipo != null;
                    diag.append(pkg).append(" | canal=").append(canal).append(" | categoria=").append(cat)
                            .append(" | modelo=").append(modelo).append(" | tipo=").append(tipo);
                    // titulo e texto so da notificacao de chamada (as de mensagem tem o conteudo das conversas)
                    if (chamada) diag.append(" | titulo=").append(titulo).append(" | texto=").append(texto);
                    diag.append('\n');
                    if (chamada && best == null && bom(titulo)) best = new String[] { pkg, titulo.trim() };
                }
                pkg = cat = canal = titulo = texto = modelo = tipo = null;
                if (l == null) break;
                Matcher m = P_PKG.matcher(l);
                if (m.find()) pkg = m.group(1);
                m = P_CAT.matcher(l);
                if (m.find()) cat = m.group(1);
                m = P_CANAL.matcher(l);
                if (m.find()) canal = m.group(1);
                continue;
            }
            if (pkg == null || !pkg.startsWith("com.whatsapp")) continue;
            String s = l.trim();
            if (s.startsWith("android.title=")) titulo = valor(s);
            else if (s.startsWith("android.text=")) texto = valor(s);
            else if (s.startsWith("android.template=")) modelo = valor(s);
            else if (s.startsWith("android.callType=")) tipo = valor(s);
        }
        if (diag.length() > 0) salvar(new File("/data/local/tmp/louro_notif.txt"), diag.toString());
        return best;
    }

    /** {pacote, nome} que o app Louro viu na notificacao de chamada do WhatsApp (objeto Person) perto de t0. */
    static String[] nomeDoApp(long t0) {
        try {
            if (!CHAMADA.exists()) return null;
            java.io.FileInputStream in = new java.io.FileInputStream(CHAMADA);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            String[] p = bo.toString("UTF-8").trim().split("	");
            if (p.length < 4) return null;
            long t = Long.parseLong(p[0].trim());
            if (t < t0 - 90000) return null;   // de uma chamada anterior
            String nome = p[2].trim();
            return nome.isEmpty() ? null : new String[] { p[3].trim(), nome };
        } catch (Throwable e) {
            return null;
        }
    }

    /** "String (Maria)" -> "Maria" */
    static String valor(String s) {
        int i = s.indexOf(" ("), j = s.lastIndexOf(')');
        return i < 0 || j <= i ? null : s.substring(i + 2, j);
    }

    static boolean bom(String s) {
        if (s == null) return false;
        String l = s.trim().toLowerCase();
        if (l.isEmpty() || l.length() > 80) return false;
        return !(l.contains("whatsapp") || l.startsWith("chamada") || l.startsWith("ligação") || l.startsWith("ligacao")
                || l.startsWith("chamando") || l.startsWith("tocando") || l.contains("em andamento")
                || l.startsWith("calling") || l.startsWith("ongoing") || l.startsWith("incoming"));
    }

    // ---------- registro de chamadas (operadora) ----------

    /** {"out"|"in"|null, nome ou numero} da ligacao de operadora que comecou perto de t0. */
    static String[] registro(long t0) {
        String out = run(20000, "/system/bin/content", "query", "--uri", "content://call_log/calls",
                "--projection", "date:type:number:name", "--where", "date>" + (t0 - 600000L), "--sort", "date DESC");
        if (out == null) return null;
        String[] best = null;
        long bestDate = -1;
        for (String l : out.split("\n")) {
            if (!l.startsWith("Row:")) continue;
            long date;
            try { date = Long.parseLong(entre(l, "date=", ", type=").trim()); } catch (Throwable t) { continue; }
            if (date > t0 + 60000 || date <= bestDate) continue;
            String tipo = entre(l, ", type=", ", number=");
            String num = entre(l, ", number=", ", name=");
            int k = l.indexOf(", name=");
            String nome = k < 0 ? null : l.substring(k + 7).trim();
            if (nome == null || nome.isEmpty() || nome.equals("NULL")) {
                nome = num == null || num.trim().isEmpty() || num.trim().equals("NULL") ? "numero privado" : fone(num.trim());
            }
            bestDate = date;
            best = new String[] { "1".equals(tipo) ? "in" : "2".equals(tipo) ? "out" : null, nome };
        }
        return best;
    }

    static String entre(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return null;
        i += a.length();
        int j = s.indexOf(b, i);
        return (j < 0 ? s.substring(i) : s.substring(i, j)).trim();
    }

    /** +5521999998888 -> (21) 99999-8888 */
    static String fone(String n) {
        String d = n.replaceAll("[^0-9+]", "");
        if (d.startsWith("+55") && (d.length() == 13 || d.length() == 14)) {
            String r = d.substring(5);
            return "(" + d.substring(3, 5) + ") " + r.substring(0, r.length() - 4) + "-" + r.substring(r.length() - 4);
        }
        return n;
    }

    // ---------- utilidades ----------

    static String run(long timeoutMs, String... cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            InputStream in = p.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            long fim = System.currentTimeMillis() + timeoutMs;
            int n;
            while ((n = in.read(b)) > 0) {
                bo.write(b, 0, n);
                if (System.currentTimeMillis() > fim) break;
            }
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            Main.log("comando " + cmd[0] + ": " + t);
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }

    static void salvar(File f, String s) {
        try {
            FileOutputStream o = new FileOutputStream(f);
            o.write(s.getBytes("UTF-8"));
            o.close();
        } catch (Throwable t) { }
    }

    static void dormir(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { }
    }

    /** Diagnostico: app_process / louro.Main --nomes  (mostra o que seria usado para dar nome agora). */
    static void cli() {
        long t0 = System.currentTimeMillis();
        String[] tel = telecom(t0 - 30000, false);
        System.out.println("telecom (internet): " + (tel == null ? "nenhuma chamada recente" : tel[0] + " " + tel[1]));
        String[] n = nomeDaNotificacao();
        System.out.println("notificacao de chamada: " + (n == null ? "nenhuma" : n[0] + " -> " + n[1]));
        String[] r = registro(t0);
        System.out.println("registro de chamadas: " + (r == null ? "nada recente" : r[0] + " " + r[1]));
    }
}
