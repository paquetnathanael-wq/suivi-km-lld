package fr.kmlld.suivi;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Calcul de distance routière entre deux adresses via l'API Google Routes (Compute Routes Essentials). */
final class Routes {
    private Routes() { }

    static String key(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("mapsKey", "");
    }

    static void setKey(Context c, String k) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("mapsKey", k == null ? "" : k.trim()).apply();
    }

    /** Empreinte SHA-1 du certificat de signature de l'appli (hexadécimal, sans « : »). */
    @SuppressWarnings("deprecation")
    static String sha1(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            byte[] sig;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sig = pi.signingInfo.getApkContentsSigners()[0].toByteArray();
            } else {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
                Signature s = pi.signatures[0];
                sig = s.toByteArray();
            }
            byte[] h = MessageDigest.getInstance("SHA-1").digest(sig);
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02X", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toString("UTF-8");
    }

    private static String err(String m) {
        try {
            return new JSONObject().put("error", m).toString();
        } catch (Exception e) {
            return "{\"error\":\"Erreur\"}";
        }
    }

    /** Retourne {"km":..,"minutes":..} ou {"error":".."} (JSON sous forme de texte). */
    static String compute(Context c, String origin, String dest) {
        String key = key(c);
        if (key.isEmpty()) return err("Clé Google Maps absente");
        HttpURLConnection h = null;
        try {
            JSONObject body = new JSONObject();
            body.put("origin", new JSONObject().put("address", origin));
            body.put("destination", new JSONObject().put("address", dest));
            body.put("travelMode", "DRIVE");
            body.put("routingPreference", "TRAFFIC_UNAWARE"); // SKU « Essentials » (10 000 appels gratuits / mois)
            body.put("languageCode", "fr-FR");
            body.put("regionCode", "FR");
            body.put("units", "METRIC");

            h = (HttpURLConnection) new URL("https://routes.googleapis.com/directions/v2:computeRoutes").openConnection();
            h.setRequestMethod("POST");
            h.setConnectTimeout(15000);
            h.setReadTimeout(20000);
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            h.setRequestProperty("X-Goog-Api-Key", key);
            h.setRequestProperty("X-Goog-FieldMask", "routes.distanceMeters,routes.duration");
            // Permet de restreindre la clé à cette appli (package + empreinte du certificat)
            h.setRequestProperty("X-Android-Package", c.getPackageName());
            String sha = sha1(c);
            if (!sha.isEmpty()) h.setRequestProperty("X-Android-Cert", sha);

            try (OutputStream os = h.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = h.getResponseCode();
            String txt = readAll(code < 400 ? h.getInputStream() : h.getErrorStream());
            JSONObject r = txt.isEmpty() ? new JSONObject() : new JSONObject(txt);
            if (code != 200) {
                JSONObject e = r.optJSONObject("error");
                String m = e != null ? e.optString("message", "Erreur " + code) : "Erreur " + code;
                return err("Google : " + m);
            }
            JSONArray routes = r.optJSONArray("routes");
            if (routes == null || routes.length() == 0) return err("Aucun itinéraire trouvé entre ces deux adresses.");
            JSONObject route = routes.getJSONObject(0);
            double km = route.optLong("distanceMeters", 0) / 1000.0;
            String dur = route.optString("duration", "0s");
            long sec = 0;
            try {
                sec = Long.parseLong(dur.replace("s", ""));
            } catch (Exception ignored) { }
            return new JSONObject().put("km", km).put("minutes", Math.round(sec / 60.0)).toString();
        } catch (java.net.UnknownHostException | java.net.SocketTimeoutException e) {
            return err("Pas de connexion internet.");
        } catch (Exception e) {
            return err("Calcul impossible : " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        } finally {
            if (h != null) h.disconnect();
        }
    }
}
