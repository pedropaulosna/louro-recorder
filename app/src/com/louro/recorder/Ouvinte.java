package com.louro.recorder;

import android.app.Notification;
import android.app.Person;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Le so a notificacao de CHAMADA do WhatsApp e guarda o nome do contato em /sdcard/Louro/.chamada
 * ("hora<TAB>tipo<TAB>nome<TAB>pacote"), para o gravador dar nome ao arquivo. Nao guarda mais nada.
 * (No Android 13 o WhatsApp poe o nome so no objeto Person da notificacao, que o dumpsys nao mostra.)
 */
public class Ouvinte extends NotificationListenerService {
    @Override
    public void onListenerConnected() {
        try {
            StatusBarNotification[] l = getActiveNotifications();
            if (l != null) for (StatusBarNotification s : l) ver(s);
        } catch (Throwable t) { }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        ver(sbn);
    }

    static void ver(StatusBarNotification sbn) {
        try {
            String pkg = sbn.getPackageName();
            if (pkg == null || !pkg.startsWith("com.whatsapp")) return;
            Notification n = sbn.getNotification();
            if (n == null || !"call".equals(n.category) || n.extras == null) return;
            Bundle e = n.extras;
            String nome = null;
            Object p = e.get("android.callPerson");
            if (p instanceof Person && ((Person) p).getName() != null) nome = ((Person) p).getName().toString();
            if (nome == null || nome.trim().isEmpty()) return;
            int tipo = e.getInt("android.callType", 0);
            String linha = System.currentTimeMillis() + "\t" + tipo + "\t" + nome.replace('\t', ' ').replace('\n', ' ').trim() + "\t" + pkg + "\n";
            File d = new File("/sdcard/Louro");
            File tmp = new File(d, ".chamada.tmp"), f = new File(d, ".chamada");
            FileOutputStream o = new FileOutputStream(tmp);
            o.write(linha.getBytes("UTF-8"));
            o.close();
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
        } catch (Throwable t) { }
    }
}
