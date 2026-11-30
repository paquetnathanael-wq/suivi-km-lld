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
        super(c, "kmlld.db", null, 1);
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
                "position INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE readings(" +
                "id TEXT PRIMARY KEY, " +
                "contract_id TEXT NOT NULL REFERENCES contracts(id) ON DELETE CASCADE, " +
                "read_date TEXT NOT NULL, km INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) { }

    /** Retourne toutes les données au format JSON attendu par l'interface. */
    public String loadJson() throws Exception {
        SQLiteDatabase db = getReadableDatabase();
        JSONObject root = new JSONObject();
        JSONArray contracts = new JSONArray();
        try (Cursor c = db.rawQuery("SELECT id,name,plate,start_date,end_date,start_km,total_km FROM contracts ORDER BY position", null)) {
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
                db.insertOrThrow("contracts", null, cv);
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
