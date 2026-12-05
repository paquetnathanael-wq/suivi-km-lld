package fr.kmlld.suivi;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

/** Base SQLite privée de l'application (kmlld.db) : contrats, relevés, méta. */
public class DbHelper extends SQLiteOpenHelper {

    public DbHelper(Context c) {
        super(c, "kmlld.db", null, 4);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE contracts(" +
                "id TEXT PRIMARY KEY, name TEXT NOT NULL, plate TEXT, " +
                "start_date TEXT NOT NULL, end_date TEXT NOT NULL, " +
                "start_km INTEGER NOT NULL, total_km INTEGER NOT NULL, " +
                "position INTEGER NOT NULL DEFAULT 0, " +
                "proj_date TEXT, proj_rate INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE readings(" +
                "id TEXT PRIMARY KEY, " +
                "contract_id TEXT NOT NULL REFERENCES contracts(id) ON DELETE CASCADE, " +
                "read_date TEXT NOT NULL, km INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)");
        createTrips(db);
    }

    private void createTrips(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS trips(" +
                "id TEXT PRIMARY KEY, " +
                "contract_id TEXT NOT NULL REFERENCES contracts(id) ON DELETE CASCADE, " +
                "trip_date TEXT NOT NULL, label TEXT, km INTEGER NOT NULL, origin TEXT, dest TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) createTrips(db);
        if (oldV >= 2 && oldV < 4) {
            db.execSQL("ALTER TABLE trips ADD COLUMN origin TEXT");
            db.execSQL("ALTER TABLE trips ADD COLUMN dest TEXT");
        }
        if (oldV < 3) {
            db.execSQL("ALTER TABLE contracts ADD COLUMN proj_date TEXT");
            db.execSQL("ALTER TABLE contracts ADD COLUMN proj_rate INTEGER NOT NULL DEFAULT 0");
        }
    }

    /** Retourne toutes les données au format JSON attendu par l'interface. */
    public String loadJson() throws Exception {
        SQLiteDatabase db = getReadableDatabase();
        JSONObject root = new JSONObject();
        JSONArray contracts = new JSONArray();
        try (Cursor c = db.rawQuery("SELECT id,name,plate,start_date,end_date,start_km,total_km,proj_date,proj_rate FROM contracts ORDER BY position", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                String id = c.getString(0);
                o.put("id", id);
                o.put("name", c.getString(1));
                o.put("plate", c.isNull(2) ? "" : c.getString(2));
                o.put("start", c.getString(3));
                o.put("end", c.getString(4));
                o.put("startKm", c.getLong(5));
                o.put("totalKm", c.getLong(6));
                if (!c.isNull(7) && !c.getString(7).isEmpty()) o.put("projDate", c.getString(7));
                o.put("projRate", c.getInt(8) != 0);
                JSONArray rs = new JSONArray();
                try (Cursor r = db.rawQuery("SELECT id,read_date,km FROM readings WHERE contract_id=? ORDER BY read_date,km", new String[]{id})) {
                    while (r.moveToNext()) {
                        JSONObject ro = new JSONObject();
                        ro.put("id", r.getString(0));
                        ro.put("date", r.getString(1));
                        ro.put("km", r.getLong(2));
                        rs.put(ro);
                    }
                }
                o.put("readings", rs);
                JSONArray ts = new JSONArray();
                try (Cursor t = db.rawQuery("SELECT id,trip_date,label,km,origin,dest FROM trips WHERE contract_id=? ORDER BY trip_date,km", new String[]{id})) {
                    while (t.moveToNext()) {
                        JSONObject to = new JSONObject();
                        to.put("id", t.getString(0));
                        to.put("date", t.getString(1));
                        to.put("label", t.isNull(2) ? "" : t.getString(2));
                        to.put("km", t.getLong(3));
                        to.put("origin", t.isNull(4) ? "" : t.getString(4));
                        to.put("dest", t.isNull(5) ? "" : t.getString(5));
                        ts.put(to);
                    }
                }
                o.put("trips", ts);
                contracts.put(o);
            }
        }
        root.put("contracts", contracts);
        try (Cursor m = db.rawQuery("SELECT value FROM meta WHERE key='lastBackup'", null)) {
            if (m.moveToFirst() && !m.isNull(0)) root.put("lastBackup", m.getString(0));
        }
        return root.toString();
    }

    /** Enregistre l'état complet dans une transaction (tout ou rien). */
    public void saveJson(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray contracts = root.getJSONArray("contracts");
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("trips", null, null);
            db.delete("readings", null, null);
            db.delete("contracts", null, null);
            for (int i = 0; i < contracts.length(); i++) {
                JSONObject o = contracts.getJSONObject(i);
                ContentValues cv = new ContentValues();
                cv.put("id", o.getString("id"));
                cv.put("name", o.getString("name"));
                cv.put("plate", o.optString("plate", ""));
                cv.put("start_date", o.getString("start"));
                cv.put("end_date", o.getString("end"));
                cv.put("start_km", o.getLong("startKm"));
                cv.put("total_km", o.getLong("totalKm"));
                cv.put("position", i);
                cv.put("proj_date", o.optString("projDate", ""));
                cv.put("proj_rate", o.optBoolean("projRate", false) ? 1 : 0);
                db.insertOrThrow("contracts", null, cv);
                JSONArray ts = o.optJSONArray("trips");
                if (ts != null) {
                    for (int j = 0; j < ts.length(); j++) {
                        JSONObject t = ts.getJSONObject(j);
                        ContentValues tv = new ContentValues();
                        tv.put("id", t.getString("id"));
                        tv.put("contract_id", o.getString("id"));
                        tv.put("trip_date", t.getString("date"));
                        tv.put("label", t.optString("label", ""));
                        tv.put("km", t.getLong("km"));
                        tv.put("origin", t.optString("origin", ""));
                        tv.put("dest", t.optString("dest", ""));
                        db.insertOrThrow("trips", null, tv);
                    }
                }
                JSONArray rs = o.optJSONArray("readings");
                if (rs == null) continue;
                for (int j = 0; j < rs.length(); j++) {
                    JSONObject r = rs.getJSONObject(j);
                    ContentValues rv = new ContentValues();
                    rv.put("id", r.getString("id"));
                    rv.put("contract_id", o.getString("id"));
                    rv.put("read_date", r.getString("date"));
                    rv.put("km", r.getLong("km"));
                    db.insertOrThrow("readings", null, rv);
                }
            }
            ContentValues mv = new ContentValues();
            mv.put("key", "lastBackup");
            mv.put("value", root.optString("lastBackup", ""));
            db.insertWithOnConflict("meta", null, mv, SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
