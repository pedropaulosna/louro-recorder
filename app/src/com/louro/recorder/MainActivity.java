package com.louro.recorder;

import android.app.Activity;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Louro Recorder 1.3: lista as gravacoes de /sdcard/Louro, toca e mostra a transcricao de cada uma. */
public class MainActivity extends Activity {
    static final File DIR = new File("/sdcard/Louro");
    static final Pattern NOVO = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2}) (\\d{2})h(\\d{2}) (\\S+) (.+?)(?: \\(\\d+\\))?\\.wav$");
    static final Pattern VELHO = Pattern.compile("^(internet|operadora)_(\\d{4})-(\\d{2})-(\\d{2})_(\\d{2})-(\\d{2})-(\\d{2})\\.wav$");
    LinearLayout list;
    TextView status, now, transcricao;
    ScrollView caixaTranscricao;
    Button playPause;
    SeekBar seek;
    MediaPlayer player;
    Handler handler;
    boolean userSeeking;
    File atual;

    final Runnable tick = new Runnable() {
        public void run() {
            if (player != null && !userSeeking) {
                try { seek.setProgress(player.getCurrentPosition()); } catch (Throwable t) { }
            }
            handler.postDelayed(this, 250);
        }
    };

    static final class Item {
        File f;
        long quando;
        String titulo, detalhe;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        handler = new Handler(Looper.getMainLooper());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(16));

        status = new TextView(this);
        status.setTextSize(13);
        status.setPadding(0, 0, 0, dp(8));
        root.addView(status);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        now = new TextView(this);
        now.setTextSize(15);
        now.setPadding(0, dp(12), 0, dp(4));
        now.setText("Toque numa gravação para ouvir e ler a transcrição");
        root.addView(now);

        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) { }
            public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                if (player != null) player.seekTo(s.getProgress());
            }
        });
        root.addView(seek);

        playPause = new Button(this);
        playPause.setText("Pausar");
        playPause.setEnabled(false);
        playPause.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (player == null) return;
                if (player.isPlaying()) { player.pause(); playPause.setText("Continuar"); }
                else { player.start(); playPause.setText("Pausar"); }
            }
        });
        root.addView(playPause);

        caixaTranscricao = new ScrollView(this);
        transcricao = new TextView(this);
        transcricao.setTextSize(14);
        transcricao.setPadding(0, dp(8), 0, dp(8));
        transcricao.setTextIsSelectable(true);
        caixaTranscricao.addView(transcricao);
        caixaTranscricao.setVisibility(View.GONE);
        root.addView(caixaTranscricao, new LinearLayout.LayoutParams(-1, 0, 1.2f));

        LinearLayout outer = new LinearLayout(this);
        outer.setFitsSystemWindows(true);
        outer.addView(root, new LinearLayout.LayoutParams(-1, -1, 1f));
        setContentView(outer);
        handler.post(tick);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (atual != null) mostrarTranscricao(atual);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        if (player != null) player.release();
        super.onDestroy();
    }

    int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    void refresh() {
        list.removeAllViews();
        File[] files = DIR.listFiles();
        if (files == null) {
            status.setText("Não consegui abrir a pasta " + DIR + ". Falta liberar o acesso a arquivos.");
            return;
        }
        List<Item> itens = new ArrayList<Item>();
        int transcritas = 0;
        for (File f : files) {
            if (!f.getName().endsWith(".wav")) continue;
            Item it = item(f);
            if (txt(f).exists()) transcritas++;
            itens.add(it);
        }
        Collections.sort(itens, new Comparator<Item>() {
            public int compare(Item a, Item b) { return a.quando == b.quando ? 0 : a.quando < b.quando ? 1 : -1; }
        });
        status.setText(itens.size() + (itens.size() == 1 ? " gravação" : " gravações") + ", " + transcritas
                + (transcritas == 1 ? " transcrita" : " transcritas") + "  •  " + lastLog());
        if (itens.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("Nenhuma gravação ainda.");
            t.setTextSize(16);
            list.addView(t);
        }
        for (final Item it : itens) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(4), dp(10), dp(4), dp(10));
            TextView t1 = new TextView(this);
            t1.setText(it.titulo);
            t1.setTextSize(17);
            t1.setTypeface(Typeface.DEFAULT_BOLD);
            TextView t2 = new TextView(this);
            t2.setText(it.detalhe);
            t2.setTextSize(13);
            row.addView(t1);
            row.addView(t2);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { play(it.f); }
            });
            list.addView(row);
        }
    }

    static Item item(File f) {
        Item it = new Item();
        it.f = f;
        it.quando = f.lastModified();
        String n = f.getName(), hora = "";
        Matcher m = NOVO.matcher(n);
        Matcher v = VELHO.matcher(n);
        if (m.matches()) {
            it.quando = data(m.group(1), m.group(2), m.group(3), m.group(4), m.group(5), "0");
            hora = m.group(3) + "/" + m.group(2) + "  " + m.group(4) + ":" + m.group(5);
            it.titulo = m.group(6).equals("Audio") ? "Som de chamada (sem ligação)" : m.group(6) + "  ·  " + m.group(7);
        } else if (v.matches()) {
            it.quando = data(v.group(2), v.group(3), v.group(4), v.group(5), v.group(6), v.group(7));
            hora = v.group(4) + "/" + v.group(3) + "  " + v.group(5) + ":" + v.group(6);
            it.titulo = v.group(1).equals("operadora") ? "Telefone" : "WhatsApp / internet";
        } else {
            it.titulo = n.substring(0, n.length() - 4);
        }
        boolean gravando = System.currentTimeMillis() - f.lastModified() < 15000;
        long secs = seconds(f);
        String est = gravando ? "gravando agora…" : txt(f).exists() ? "transcrição pronta" : "sem transcrição ainda";
        it.detalhe = hora + "   " + secs / 60 + ":" + (secs % 60 < 10 ? "0" : "") + secs % 60 + "   " + est;
        return it;
    }

    static long data(String y, String mo, String d, String h, String mi, String s) {
        Calendar c = Calendar.getInstance();
        c.set(Integer.parseInt(y), Integer.parseInt(mo) - 1, Integer.parseInt(d), Integer.parseInt(h), Integer.parseInt(mi), Integer.parseInt(s));
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static File txt(File wav) {
        String n = wav.getName();
        return new File(wav.getParentFile(), n.substring(0, n.length() - 4) + ".txt");
    }

    static long seconds(File f) {
        long bps = 96000;
        try {
            RandomAccessFile r = new RandomAccessFile(f, "r");
            byte[] h = new byte[44];
            r.readFully(h);
            r.close();
            int ch = (h[22] & 0xff) | (h[23] & 0xff) << 8;
            long rate = (h[24] & 0xff) | (h[25] & 0xff) << 8 | (h[26] & 0xff) << 16 | (long) (h[27] & 0xff) << 24;
            int bits = (h[34] & 0xff) | (h[35] & 0xff) << 8;
            if (ch > 0 && rate > 0 && bits > 0) bps = rate * ch * bits / 8;
        } catch (Throwable t) { }
        return Math.max(0, (f.length() - 44) / bps);
    }

    static String lastLog() {
        try {
            RandomAccessFile r = new RandomAccessFile(new File(DIR, "louro.log"), "r");
            long len = r.length(), start = Math.max(0, len - 400);
            byte[] b = new byte[(int) (len - start)];
            r.seek(start);
            r.readFully(b);
            r.close();
            String s = new String(b, "UTF-8").trim();
            int i = s.lastIndexOf('\n');
            return "gravador: " + (i >= 0 ? s.substring(i + 1) : s);
        } catch (Throwable t) {
            return "sem registro do gravador";
        }
    }

    static String ler(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            return "Não consegui ler a transcrição: " + t;
        }
    }

    void mostrarTranscricao(File f) {
        File t = txt(f);
        if (t.exists()) transcricao.setText(ler(t));
        else transcricao.setText("A transcrição desta gravação ainda não foi feita. O gravador transcreve sozinho depois "
                + "de cada ligação, quando há internet e a chave da OpenRouter está configurada.");
        caixaTranscricao.setVisibility(View.VISIBLE);
    }

    void play(File f) {
        atual = f;
        mostrarTranscricao(f);
        try {
            if (player != null) player.release();
            player = null;
            MediaPlayer p = new MediaPlayer();
            p.setDataSource(f.getPath());
            p.prepare();
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) { playPause.setText("Tocar de novo"); }
            });
            seek.setMax(p.getDuration());
            seek.setProgress(0);
            p.start();
            player = p;
            Item it = item(f);
            now.setText("Tocando: " + it.titulo);
            playPause.setText("Pausar");
            playPause.setEnabled(true);
        } catch (Throwable t) {
            now.setText("Erro ao tocar " + f.getName() + ": " + t);
        }
    }
}
