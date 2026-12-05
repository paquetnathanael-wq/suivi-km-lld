package fr.kmlld.suivi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    private static final int REQ_EXPORT = 1;
    private static final int REQ_CHOOSE = 2;
    private static final int REQ_FOLDER = 3;

    private WebView web;
    private DbHelper dbh;
    private ValueCallback<Uri[]> chooserCb;
    private String pendingExport;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF0F766E);
        dbh = new DbHelper(this);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);

        web.addJavascriptInterface(new Bridge(), "AndroidDB");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !"file".equals(r.getUrl().getScheme()); // aucune navigation externe
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView v, String url, String msg, final JsResult r) {
                new AlertDialog.Builder(MainActivity.this).setMessage(msg)
                        .setPositiveButton("OK", (d, w) -> r.confirm())
                        .setOnCancelListener(d -> r.cancel()).show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView v, String url, String msg, final JsResult r) {
                new AlertDialog.Builder(MainActivity.this).setMessage(msg)
                        .setPositiveButton("OK", (d, w) -> r.confirm())
                        .setNegativeButton("Annuler", (d, w) -> r.cancel())
                        .setOnCancelListener(d -> r.cancel()).show();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooserCb != null) chooserCb.onReceiveValue(null);
                chooserCb = cb;
                try {
                    startActivityForResult(p.createIntent(), REQ_CHOOSE);
                } catch (Exception e) {
                    chooserCb = null;
                    return false;
                }
                return true;
            }
        });

        // Rattrapage : si la dernière sauvegarde automatique date de plus d'une semaine
        if (Backup.due(this)) new Thread(() -> Backup.run(getApplicationContext())).start();

        if (b != null) web.restoreState(b);
        else web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_CHOOSE) {
            if (chooserCb != null) {
                chooserCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
                chooserCb = null;
            }
        } else if (req == REQ_FOLDER) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                final Uri tree = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    Backup.prefs(this).edit().putString("tree", tree.toString()).remove("error").remove("last").apply();
                    Backup.schedule(this);
                } catch (Exception e) {
                    Toast.makeText(this, "Dossier non autorisé", Toast.LENGTH_LONG).show();
                    return;
                }
                new Thread(() -> {
                    final String err = Backup.run(getApplicationContext());
                    runOnUiThread(() -> {
                        Toast.makeText(this, err == null ? "Sauvegarde automatique activée" : "Échec : " + err, Toast.LENGTH_LONG).show();
                        web.evaluateJavascript("window.onAutoBackup&&window.onAutoBackup()", null);
                    });
                }).start();
            }
        } else if (req == REQ_EXPORT) {
            if (res == RESULT_OK && data != null && data.getData() != null && pendingExport != null) {
                try (OutputStream os = getContentResolver().openOutputStream(data.getData(), "wt")) {
                    os.write(pendingExport.getBytes(StandardCharsets.UTF_8));
                    Toast.makeText(this, "Sauvegarde enregistrée", Toast.LENGTH_SHORT).show();
                    web.evaluateJavascript("window.onExportDone&&window.onExportDone()", null);
                } catch (Exception e) {
                    Toast.makeText(this, "Échec de la sauvegarde", Toast.LENGTH_LONG).show();
                }
            }
            pendingExport = null;
        }
    }

    /** Pont JavaScript <-> SQLite. */
    private class Bridge {
        @JavascriptInterface
        public String load() {
            try {
                return dbh.loadJson();
            } catch (Exception e) {
                return "{\"contracts\":[]}";
            }
        }

        @JavascriptInterface
        public boolean save(String json) {
            try {
                dbh.saveJson(json);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void openWaze(final String address) {
            runOnUiThread(() -> {
                Uri u = Uri.parse("https://waze.com/ul?q=" + Uri.encode(address) + "&navigate=yes");
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, u);
                    i.setPackage("com.waze");           // ouvre directement l'appli Waze
                    startActivity(i);
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, u)); // Waze absent : navigateur / Play Store
                    } catch (Exception e2) {
                        Toast.makeText(MainActivity.this, "Impossible d'ouvrir Waze", Toast.LENGTH_LONG).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void computeRoute(final String origin, final String dest, final boolean shortest) {
            new Thread(() -> {
                final String res = Routes.compute(origin, dest, shortest);
                runOnUiThread(() -> web.evaluateJavascript(
                        "window.onRoute&&window.onRoute(" + JSONObject.quote(res) + ")", null));
            }).start();
        }

        @JavascriptInterface
        public String autoStatus() {
            return Backup.statusJson(MainActivity.this);
        }

        @JavascriptInterface
        public void chooseBackupFolder() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                startActivityForResult(i, REQ_FOLDER);
            });
        }

        @JavascriptInterface
        public void disableAutoBackup() {
            Backup.disable(MainActivity.this);
        }

        @JavascriptInterface
        public void exportJson(final String name, final String json) {
            runOnUiThread(() -> {
                pendingExport = json;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/json");
                i.putExtra(Intent.EXTRA_TITLE, name);
                startActivityForResult(i, REQ_EXPORT);
            });
        }
    }
}
