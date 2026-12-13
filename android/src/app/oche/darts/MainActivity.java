package app.oche.darts;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.provider.Settings;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.view.HapticFeedbackConstants;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Oche: a full-screen app shell. The scoring screens ship inside the app (assets/www) and are served
 * from a private, fixed address so the family's data always stays in the same place. Updates published
 * with publish.ps1 are downloaded into the app's own storage and replace the shipped screens.
 */
public class MainActivity extends Activity {
    static final String HOST = "appassets.androidplatform.net";
    static final String START = "https://" + HOST + "/index.html";
    static final int PICK_FILE = 42;
    static final String INSTALL_RESULT = "app.oche.darts.INSTALL_RESULT";

    WebView web;
    FrameLayout root;
    SharedPreferences prefs;
    ValueCallback<Uri[]> fileCb;
    BroadcastReceiver installReceiver;
    final ExecutorService bg = Executors.newSingleThreadExecutor();

    // speech: one instance per installed engine (Samsung, Google, ...)
    TextToSpeech defTts;
    final Map<String, TextToSpeech> engines = new ConcurrentHashMap<>();
    final Set<String> ready = Collections.synchronizedSet(new HashSet<String>());
    final Map<String, String> engineVoice = new ConcurrentHashMap<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("oche", MODE_PRIVATE);
        useNewestFiles();

        root = new FrameLayout(this);
        root.setBackgroundColor(0xff0e1116);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);   // older Android paints a dark bar otherwise
            getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            getWindow().setNavigationBarContrastEnforced(false);
            getWindow().setStatusBarContrastEnforced(false);
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                android.graphics.Insets i = ins.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }

        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setTextZoom(100);
        s.setSupportZoom(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return serve(r.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "Choose an Oche backup"), PICK_FILE);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "OcheAndroid");
        listenForInstallResult();
        initSpeech();

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        web.loadUrl(START);
    }

    /* ---------------- back button: let the app go "home" first ---------------- */
    void handleBack() {
        web.evaluateJavascript("window.ocheBack?String(ocheBack()):'false'", r -> {
            if (r == null || !r.contains("true")) finish();
        });
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { handleBack(); }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        js("window.ocheSysTheme&&ocheSysTheme()");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) { web.onResume(); js("window.ocheResume&&ocheResume()"); }
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (installReceiver != null) try { unregisterReceiver(installReceiver); } catch (Exception ignored) { }
        if (defTts != null) defTts.shutdown();
        for (TextToSpeech t : engines.values()) t.shutdown();
        if (web != null) web.destroy();
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
        }
    }

    void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    /* ---------------- serving the app's screens ---------------- */
    File wwwDir() { return new File(getFilesDir(), "www"); }

    WebResourceResponse serve(Uri u) {
        if (!HOST.equals(u.getHost())) return null;
        String path = u.getPath();
        if (path == null || path.isEmpty() || path.equals("/")) path = "/index.html";
        path = path.substring(1);
        if (path.contains("..")) return notFound();
        InputStream in;
        try {
            File f = new File(wwwDir(), path);
            in = f.isFile() ? new FileInputStream(f) : getAssets().open("www/" + path);
        } catch (IOException e) {
            return notFound();
        }
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-cache");
        return new WebResourceResponse(mime(path), "utf-8", 200, "OK", h, in);
    }

    WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }

    static String mime(String p) {
        p = p.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".svg")) return "image/svg+xml";
        return "application/octet-stream";
    }

    /* ---------------- versions & updates ---------------- */
    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toString("UTF-8");
    }

    String bundledVersion() {
        try { return new JSONObject(readAll(getAssets().open("www/version.json"))).optString("version", "0"); }
        catch (Exception e) { return "0"; }
    }

    String localVersion() {
        File f = new File(wwwDir(), "version.json");
        try { if (f.isFile()) return new JSONObject(readAll(new FileInputStream(f))).optString("version", "0"); }
        catch (Exception ignored) { }
        return bundledVersion();
    }

    static int cmp(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D", "")); } catch (Exception e) { return 0; }
    }

    /** A freshly installed app that is newer than downloaded files uses its own files. */
    void useNewestFiles() {
        File d = wwwDir();
        if (new File(d, "version.json").isFile() && cmp(bundledVersion(), localVersion()) >= 0) deleteAll(d);
    }

    static void deleteAll(File f) {
        if (f.isDirectory()) { File[] k = f.listFiles(); if (k != null) for (File c : k) deleteAll(c); }
        f.delete();
    }

    static void write(File f, byte[] data) throws IOException {
        File p = f.getParentFile();
        if (p != null) p.mkdirs();
        try (OutputStream o = new FileOutputStream(f)) { o.write(data); }
    }

    String updateUrl() {
        String u = prefs.getString("updateUrl", null);
        if (u == null) u = BuildInfo.UPDATE_URL;
        return u == null ? "" : u.trim().replaceAll("/+$", "");
    }

    static byte[] httpGet(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setUseCaches(false);
        c.setRequestProperty("Cache-Control", "no-cache");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            in.close();
            return o.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    JSONObject remoteVersion(String base) throws Exception {
        return new JSONObject(new String(httpGet(base + "/version.json?t=" + System.currentTimeMillis()), "UTF-8"));
    }

    void doCheck(boolean manual) {
        String base = updateUrl();
        if (base.isEmpty()) { js("window.ocheUpdateNone&&ocheUpdateNone(" + manual + ",'nourl')"); return; }
        try {
            JSONObject v = remoteVersion(base);
            if (cmp(v.optString("version", "0"), localVersion()) > 0 || v.optLong("apkCode", 0) > installedCode())
                js("window.ocheUpdateFound&&ocheUpdateFound(" + JSONObject.quote(v.toString()) + ")");
            else js("window.ocheUpdateNone&&ocheUpdateNone(" + manual + ",'latest')");
        } catch (Exception e) {
            String why = String.valueOf(e.getMessage()).contains("HTTP 404") ? "nosite" : "offline";
            js("window.ocheUpdateNone&&ocheUpdateNone(" + manual + ",'" + why + "')");
        }
    }

    void doApply() {
        String base = updateUrl();
        try {
            JSONObject v = remoteVersion(base);
            if (v.optLong("apkCode", 0) > installedCode()) { installApk(base + "/" + v.optString("apk", "Oche.apk")); return; }
            List<String> files = new ArrayList<>();
            JSONArray fa = v.optJSONArray("files");
            if (fa != null) for (int i = 0; i < fa.length(); i++) files.add(fa.getString(i));
            else files.addAll(Arrays.asList("index.html", "tv.html", "icon-192.png", "icon-512.png"));
            File tmp = new File(getFilesDir(), "www-new");
            deleteAll(tmp);
            tmp.mkdirs();
            long t = System.currentTimeMillis();
            for (String f : files) {
                if (f.contains("..") || f.startsWith("/") || f.equals("version.json")) continue;
                write(new File(tmp, f), httpGet(base + "/" + f + "?t=" + t));
            }
            write(new File(tmp, "version.json"), v.toString().getBytes("UTF-8"));
            File d = wwwDir();
            deleteAll(d);
            if (!tmp.renameTo(d)) throw new IOException("could not install update");
            runOnUiThread(() -> { web.clearCache(false); web.loadUrl(START); });
        } catch (Exception e) {
            js("window.ocheToast&&ocheToast('Update failed \\u2014 check the internet and try again')");
        }
    }

    long installedCode() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }

    /** Installs a newer Oche.apk. Android only accepts it if it is signed with the same key as this app. */
    void installApk(String url) throws Exception {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            js("window.ocheToast&&ocheToast('Turn on \\u201cAllow from this source\\u201d for Oche, then come back and tap Update again')");
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                } catch (Exception ignored) { }
            });
            return;
        }
        js("window.ocheToast&&ocheToast('Downloading the new version\\u2026')");
        byte[] apk = httpGet(url + "?t=" + System.currentTimeMillis());
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(getPackageName());
        if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (OutputStream o = s.openWrite("oche.apk", 0, apk.length)) {
                o.write(apk);
                s.fsync(o);
            }
            Intent cb = new Intent(INSTALL_RESULT).setPackage(getPackageName());
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(this, id, cb, fl).getIntentSender());
        }
    }

    @SuppressWarnings("deprecation")
    void listenForInstallResult() {
        installReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        try { startActivity(confirm); } catch (Exception ignored) { }
                    }
                } else if (st != PackageInstaller.STATUS_SUCCESS) {
                    js("window.ocheToast&&ocheToast('The update was not installed')");
                }
            }
        };
        IntentFilter f = new IntentFilter(INSTALL_RESULT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(installReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(installReceiver, f);
    }

    /* ---------------- backups ---------------- */
    boolean saveBackup(String name, String data) {
        try {
            byte[] bytes = data.getBytes("UTF-8");
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return false;
                try (OutputStream o = getContentResolver().openOutputStream(uri)) {
                    if (o == null) return false;
                    o.write(bytes);
                }
                return true;
            }
            write(new File(getExternalFilesDir(null), name), bytes);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /* ---------------- speech ---------------- */
    void initSpeech() {
        defTts = new TextToSpeech(this, st -> {
            if (st != TextToSpeech.SUCCESS) return;
            ready.add("default");
            setUk(defTts);
            List<String> pkgs = new ArrayList<>();
            for (TextToSpeech.EngineInfo ei : defTts.getEngines()) pkgs.add(ei.name);
            String def = defTts.getDefaultEngine();
            if (def != null && !pkgs.contains(def)) pkgs.add(def);
            for (final String pkg : pkgs) {
                if (engines.containsKey(pkg)) continue;
                engines.put(pkg, new TextToSpeech(this, s2 -> {
                    if (s2 == TextToSpeech.SUCCESS) {
                        ready.add(pkg);
                        js("window.ocheVoicesReady&&ocheVoicesReady()");
                    }
                }, pkg));
            }
            js("window.ocheVoicesReady&&ocheVoicesReady()");
        });
    }

    static void setUk(TextToSpeech t) {
        try { if (t.setLanguage(Locale.UK) < 0) t.setLanguage(Locale.US); } catch (Exception ignored) { }
    }

    static final Map<String, String> ISO3 = new HashMap<>();
    static {
        String[][] m = {{"GBR", "GB"}, {"USA", "US"}, {"AUS", "AU"}, {"IND", "IN"}, {"ZAF", "ZA"}, {"IRL", "IE"},
                {"NZL", "NZ"}, {"CAN", "CA"}, {"NGA", "NG"}, {"SGP", "SG"}, {"KEN", "KE"}, {"PHL", "PH"}, {"GHA", "GH"}, {"TZA", "TZ"}};
        for (String[] p : m) ISO3.put(p[0], p[1]);
    }

    static String langTag(Locale l) {
        String lang = l.getLanguage();
        if ("eng".equals(lang)) lang = "en";
        String c = l.getCountry();
        if (c.length() == 3 && ISO3.containsKey(c)) c = ISO3.get(c);
        return c.isEmpty() ? lang : lang + "-" + c.toUpperCase(Locale.ROOT);
    }

    /** Samsung voice names carry the gender (…SMTm00 = male, …SMTf00 = female). Others are left blank. */
    static String gender(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("smt([fm])\\d").matcher(n);
        if (m.find()) return m.group(1).equals("m") ? "Male" : "Female";
        String g = GOOGLE_GENDER.get(n.replaceAll("-(local|network)$", ""));
        return g == null ? "" : g;
    }

    /* Google doesn't publish voice genders; these were measured by pitch on a Galaxy Tab A9+ (Dec 2026). */
    static final Map<String, String> GOOGLE_GENDER = new HashMap<>();
    static {
        for (String m : new String[]{"en-au-x-aub", "en-au-x-aud", "en-gb-x-gbb", "en-gb-x-gbd", "en-gb-x-rjs",
                "en-in-x-end", "en-us-x-iol", "en-us-x-iom", "en-us-x-tpd"}) GOOGLE_GENDER.put(m, "Male");
        for (String f : new String[]{"en-au-x-aua", "en-au-x-auc", "en-gb-x-gba", "en-gb-x-gbc", "en-gb-x-gbg",
                "en-in-x-ena", "en-in-x-enc", "en-in-x-ene", "en-us-x-iob", "en-us-x-iog", "en-us-x-sfg",
                "en-us-x-tpc", "en-us-x-tpf", "en-ng-x-tfn"}) GOOGLE_GENDER.put(f, "Female");
    }

    static String engineLabel(String pkg) {
        if (pkg.contains("samsung")) return "Samsung";
        if (pkg.contains("google")) return "Google";
        return pkg;
    }

    final class Bridge {
        @JavascriptInterface
        public boolean isNight() {
            return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        }

        @JavascriptInterface
        public void setTheme(final String t) {
            runOnUiThread(() -> {
                boolean dark = "dark".equals(t);
                int col = dark ? 0xff0e1116 : 0xfff2f4f7;
                root.setBackgroundColor(col);
                getWindow().getDecorView().setBackgroundColor(col);
                if (Build.VERSION.SDK_INT >= 30) {
                    WindowInsetsController c = getWindow().getInsetsController();
                    if (c != null) {
                        int m = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        c.setSystemBarsAppearance(dark ? 0 : m, m);
                    }
                }
            });
        }

        @JavascriptInterface
        public void keepAwake(final boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void haptic() {
            runOnUiThread(() -> web.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY));
        }

        @JavascriptInterface
        public String voices() {
            JSONArray a = new JSONArray();
            for (Map.Entry<String, TextToSpeech> e : engines.entrySet()) {
                String pkg = e.getKey();
                if (!ready.contains(pkg)) continue;
                Set<Voice> vs;
                try { vs = e.getValue().getVoices(); } catch (Exception ex) { continue; }
                if (vs == null) continue;
                for (Voice v : vs) {
                    try {
                        Locale l = v.getLocale();
                        String tag = langTag(l);
                        if (!tag.startsWith("en")) continue;
                        Set<String> f = v.getFeatures();
                        if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                        if (v.isNetworkConnectionRequired()) continue;
                        if (v.getName().endsWith("-language")) continue; // duplicate of a named voice
                        JSONObject o = new JSONObject();
                        o.put("id", pkg + "|" + v.getName());
                        o.put("lang", tag);
                        o.put("gender", gender(v.getName()));
                        o.put("engine", engineLabel(pkg));
                        o.put("name", v.getName());
                        a.put(o);
                    } catch (Exception ignored) { }
                }
            }
            return a.toString();
        }

        @JavascriptInterface
        public boolean speak(String text, float rate, String id) {
            TextToSpeech t = null;
            String pkg = null, vname = null;
            if (id != null && id.contains("|")) {
                pkg = id.substring(0, id.indexOf('|'));
                vname = id.substring(id.indexOf('|') + 1);
                if (ready.contains(pkg)) t = engines.get(pkg);
            }
            if (t == null) {
                if (!ready.contains("default")) return false;
                t = defTts;
                pkg = "default";
                vname = null;
            }
            String want = vname == null ? "" : vname;
            if (!want.equals(engineVoice.get(pkg))) {
                boolean set = false;
                if (vname != null) {
                    try {
                        for (Voice v : t.getVoices()) if (v.getName().equals(vname)) { t.setVoice(v); set = true; break; }
                    } catch (Exception ignored) { }
                }
                if (!set) setUk(t);
                engineVoice.put(pkg, want);
            }
            t.setSpeechRate(rate > 0 ? rate : 1f);
            t.speak(text, TextToSpeech.QUEUE_ADD, null, "oche" + System.nanoTime());
            return true;
        }

        @JavascriptInterface
        public void stop() {
            try { if (defTts != null) defTts.stop(); } catch (Exception ignored) { }
            for (TextToSpeech t : engines.values()) try { t.stop(); } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public String getUpdateUrl() { return updateUrl(); }

        @JavascriptInterface
        public void setUpdateUrl(String u) { prefs.edit().putString("updateUrl", u == null ? "" : u.trim()).apply(); }

        @JavascriptInterface
        public void checkUpdate(final boolean manual) { bg.execute(() -> doCheck(manual)); }

        @JavascriptInterface
        public void applyUpdate() { bg.execute(MainActivity.this::doApply); }

        @JavascriptInterface
        public boolean saveBackup(String name, String data) { return MainActivity.this.saveBackup(name, data); }

        @JavascriptInterface
        public boolean openCast() {
            String[] actions = {"android.settings.CAST_SETTINGS", "android.settings.WIFI_DISPLAY_SETTINGS"};
            for (String a : actions) {
                try {
                    Intent i = new Intent(a);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    return true;
                } catch (Exception ignored) { }
            }
            return false;
        }
    }
}
