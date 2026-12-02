package fr.kmlld.suivi;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Sauvegarde automatique hebdomadaire de la base dans un dossier choisi par l'utilisateur. */
final class Backup {
    private static final String PREFIX = "suivi-km-lld-auto-";
    private static final int JOB_ID = 42;
    private static final int KEEP = 8;
    private static final long WEEK_MS = 7L * 24 * 3600 * 1000;

    private Backup() { }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("backup", Context.MODE_PRIVATE);
    }

    static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    static boolean enabled(Context c) {
        return prefs(c).getString("tree", null) != null;
    }

    /** Vrai si la dernière sauvegarde automatique date de plus de 7 jours (ou n'existe pas). */
    static boolean due(Context c) {
        if (!enabled(c)) return false;
        String last = prefs(c).getString("last", "");
        if (last.isEmpty()) return true;
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(last);
            return d == null || System.currentTimeMillis() - d.getTime() >= WEEK_MS;
        } catch (Exception e) {
            return true;
        }
    }

    static String statusJson(Context c) {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences p = prefs(c);
            String t = p.getString("tree", null);
            o.put("enabled", t != null);
            if (t != null) {
                String id = DocumentsContract.getTreeDocumentId(Uri.parse(t));
                int i = id.indexOf(':');
                o.put("folder", i >= 0 && i + 1 < id.length() ? id.substring(i + 1) : id);
            }
            o.put("last", p.getString("last", ""));
            o.put("error", p.getString("error", ""));
        } catch (Exception ignored) { }
        return o.toString();
    }

    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, BackupJobService.class))
                .setPeriodic(WEEK_MS)
                .setPersisted(true);
        if (Build.VERSION.SDK_INT >= 26) b.setRequiresBatteryNotLow(true);
        js.schedule(b.build());
    }

    static void disable(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null) js.cancel(JOB_ID);
        String t = prefs(c).getString("tree", null);
        if (t != null) {
            try {
                c.getContentResolver().releasePersistableUriPermission(Uri.parse(t),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) { }
        }
        prefs(c).edit().clear().apply();
    }

    /** Écrit un fichier de sauvegarde dans le dossier choisi. Retourne null si OK, sinon un message d'erreur. */
    static synchronized String run(Context c) {
        String t = prefs(c).getString("tree", null);
        if (t == null) return "Aucun dossier choisi";
        DbHelper helper = new DbHelper(c.getApplicationContext());
        try {
            Uri tree = Uri.parse(t);
            ContentResolver r = c.getContentResolver();
            String treeId = DocumentsContract.getTreeDocumentId(tree);
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeId);
            String json = helper.loadJson();
            String name = PREFIX + today() + ".json";

            // Fichiers de sauvegarde existants
            List<String[]> files = new ArrayList<>(); // {nom, id}
            Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId);
            try (Cursor q = r.query(kids, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                while (q != null && q.moveToNext()) {
                    String n = q.getString(1);
                    if (n != null && n.startsWith(PREFIX)) files.add(new String[]{n, q.getString(0)});
                }
            }
            // Une seule sauvegarde par jour : on remplace celle du jour
            for (String[] f : files) {
                if (f[0].equals(name)) {
                    DocumentsContract.deleteDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, f[1]));
                }
            }
            Uri doc = DocumentsContract.createDocument(r, parent, "application/json", name);
            if (doc == null) throw new IOException("Création du fichier impossible");
            try (OutputStream os = r.openOutputStream(doc, "wt")) {
                if (os == null) throw new IOException("Écriture impossible");
                os.write(json.getBytes(StandardCharsets.UTF_8));
            }
            // Conserver les 8 plus récentes
            Collections.sort(files, (a, b) -> b[0].compareTo(a[0]));
            int kept = 1; // celle qui vient d'être créée
            for (String[] f : files) {
                if (f[0].equals(name)) continue;
                if (kept < KEEP) { kept++; continue; }
                try {
                    DocumentsContract.deleteDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, f[1]));
                } catch (Exception ignored) { }
            }
            prefs(c).edit().putString("last", today()).remove("error").apply();
            return null;
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            prefs(c).edit().putString("error", msg).apply();
            return msg;
        } finally {
            helper.close();
        }
    }
}
