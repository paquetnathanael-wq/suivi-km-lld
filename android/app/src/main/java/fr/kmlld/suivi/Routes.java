package fr.kmlld.suivi;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * Distance routière entre deux adresses, sans clé ni compte :
 * - Nominatim (OpenStreetMap) pour trouver les coordonnées des adresses ;
 * - OSRM (serveur public de démonstration) pour calculer l'itinéraire en voiture.
 */
final class Routes {
    private Routes() { }

    private static final String UA = "KmLLD/1.0 (application personnelle de suivi kilometrique)";

    private static String get(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(15000);
            h.setReadTimeout(25000);
            h.setRequestProperty("User-Agent", UA);
            h.setRequestProperty("Accept-Language", "fr");
            int code = h.getResponseCode();
            if (code == 429) throw new Exception("Service saturé, réessaie dans une minute.");
            if (code != 200) throw new Exception("Erreur " + code + " du service de cartographie.");
            InputStream is = h.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            return bo.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }

    /** Retourne {lat, lon, name} pour une adresse, ou null si introuvable. */
    private static String[] geocode(String q) throws Exception {
        String url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&accept-language=fr&q="
                + URLEncoder.encode(q, "UTF-8");
        JSONArray a = new JSONArray(get(url));
        if (a.length() == 0) return null;
        JSONObject o = a.getJSONObject(0);
        return new String[]{o.getString("lat"), o.getString("lon"), o.optString("display_name", q)};
    }

    private static String err(String m) {
        try {
            return new JSONObject().put("error", m).toString();
        } catch (Exception e) {
            return "{\"error\":\"Erreur\"}";
        }
    }

    /** Retourne {"km","minutes","from","to"} ou {"error"} sous forme de texte JSON. */
    static String compute(String origin, String dest) {
        try {
            String[] a = geocode(origin);
            if (a == null) return err("Adresse de départ introuvable : « " + origin + " ». Essaie avec la ville ou plus de précisions.");
            Thread.sleep(1100); // Nominatim : 1 requête par seconde maximum
            String[] b = geocode(dest);
            if (b == null) return err("Adresse d'arrivée introuvable : « " + dest + " ». Essaie avec la ville ou plus de précisions.");

            String url = "https://router.project-osrm.org/route/v1/driving/"
                    + a[1] + "," + a[0] + ";" + b[1] + "," + b[0] + "?overview=false";
            JSONObject r = new JSONObject(get(url));
            JSONArray routes = r.optJSONArray("routes");
            if (!"Ok".equals(r.optString("code")) || routes == null || routes.length() == 0) {
                return err("Aucun itinéraire routier trouvé entre ces deux adresses.");
            }
            JSONObject route = routes.getJSONObject(0);
            double km = route.getDouble("distance") / 1000.0;
            long minutes = Math.round(route.getDouble("duration") / 60.0);
            return new JSONObject().put("km", km).put("minutes", minutes)
                    .put("from", a[2]).put("to", b[2]).toString();
        } catch (java.net.UnknownHostException | java.net.SocketTimeoutException e) {
            return err("Pas de connexion internet.");
        } catch (Exception e) {
            return err("Calcul impossible : " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }
}
