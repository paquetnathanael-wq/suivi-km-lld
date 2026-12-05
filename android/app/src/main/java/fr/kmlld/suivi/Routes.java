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
 * - OSRM (serveur public de démonstration) : itinéraire le plus rapide ;
 * - Valhalla (serveur public OpenStreetMap) : itinéraire le plus court en distance.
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

    /** Itinéraire OSRM : retourne {km, minutes}. Avec alternatives > 1, retourne le plus court parmi ceux proposés. */
    private static double[] osrm(String[] a, String[] b, boolean shortestOfAlternatives) throws Exception {
        String url = "https://router.project-osrm.org/route/v1/driving/"
                + a[1] + "," + a[0] + ";" + b[1] + "," + b[0]
                + "?overview=false" + (shortestOfAlternatives ? "&alternatives=3" : "");
        JSONObject r = new JSONObject(get(url));
        JSONArray routes = r.optJSONArray("routes");
        if (!"Ok".equals(r.optString("code")) || routes == null || routes.length() == 0) return null;
        JSONObject best = routes.getJSONObject(0);
        if (shortestOfAlternatives) {
            for (int i = 1; i < routes.length(); i++) {
                JSONObject o = routes.getJSONObject(i);
                if (o.getDouble("distance") < best.getDouble("distance")) best = o;
            }
        }
        return new double[]{best.getDouble("distance") / 1000.0, best.getDouble("duration") / 60.0};
    }

    /** Itinéraire Valhalla en mode « shortest » (calculé uniquement sur la distance). */
    private static double[] valhallaShortest(String[] a, String[] b) throws Exception {
        JSONObject req = new JSONObject();
        req.put("locations", new JSONArray()
                .put(new JSONObject().put("lat", Double.parseDouble(a[0])).put("lon", Double.parseDouble(a[1])))
                .put(new JSONObject().put("lat", Double.parseDouble(b[0])).put("lon", Double.parseDouble(b[1]))));
        req.put("costing", "auto");
        req.put("costing_options", new JSONObject().put("auto", new JSONObject().put("shortest", true)));
        req.put("directions_options", new JSONObject().put("units", "kilometers"));
        String url = "https://valhalla1.openstreetmap.de/route?json=" + URLEncoder.encode(req.toString(), "UTF-8");
        JSONObject sum = new JSONObject(get(url)).getJSONObject("trip").getJSONObject("summary");
        return new double[]{sum.getDouble("length"), sum.getDouble("time") / 60.0};
    }

    /** Retourne {"km","minutes","from","to","mode","approx"} ou {"error"} sous forme de texte JSON. */
    static String compute(String origin, String dest, boolean shortest) {
        try {
            String[] a = geocode(origin);
            if (a == null) return err("Adresse de départ introuvable : « " + origin + " ». Essaie avec la ville ou plus de précisions.");
            Thread.sleep(1100); // Nominatim : 1 requête par seconde maximum
            String[] b = geocode(dest);
            if (b == null) return err("Adresse d'arrivée introuvable : « " + dest + " ». Essaie avec la ville ou plus de précisions.");

            double[] res = null;
            boolean approx = false;
            if (shortest) {
                try {
                    res = valhallaShortest(a, b);
                } catch (Exception e) {
                    // Service indisponible : repli sur le plus court des itinéraires proposés par OSRM
                    res = osrm(a, b, true);
                    approx = true;
                }
            } else {
                res = osrm(a, b, false);
            }
            if (res == null) return err("Aucun itinéraire routier trouvé entre ces deux adresses.");
            return new JSONObject().put("km", res[0]).put("minutes", Math.round(res[1]))
                    .put("from", a[2]).put("to", b[2])
                    .put("mode", shortest ? "short" : "fast").put("approx", approx).toString();
        } catch (java.net.UnknownHostException | java.net.SocketTimeoutException e) {
            return err("Pas de connexion internet.");
        } catch (Exception e) {
            return err("Calcul impossible : " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }
}
