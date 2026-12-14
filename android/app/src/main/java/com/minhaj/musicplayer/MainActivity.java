package com.minhaj.musicplayer;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int PICK = 1, PERM = 2;
    private static final String HOST = "appassets.androidplatform.net";
    private WebView web;
    private ValueCallback<Uri[]> pending;

    private String permName() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                String path = u.getPath() == null ? "/" : u.getPath();
                try {
                    if (path.startsWith("/media/")) return media(Long.parseLong(path.substring(7)), r.getRequestHeaders());
                    if (path.equals("/") || path.equals("/index.html"))
                        return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
                } catch (Exception e) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, null);
                }
                return null;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (pending != null) pending.onReceiveValue(null);
                pending = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("audio/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(Intent.createChooser(i, "Gaan select koro"), PICK); }
                catch (Exception e) { pending = null; return false; }
                return true;
            }
        });
        setContentView(web);
        web.loadUrl("https://" + HOST + "/index.html");
    }

    /** Streams one song from MediaStore, with byte-range support so seeking works. */
    private WebResourceResponse media(long id, Map<String, String> req) throws Exception {
        Uri uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = "audio/mpeg";
        AssetFileDescriptor fd = getContentResolver().openAssetFileDescriptor(uri, "r");
        long size = fd.getLength();
        InputStream in = fd.createInputStream();
        long start = 0;
        String range = null;
        for (Map.Entry<String, String> e : req.entrySet())
            if (e.getKey().equalsIgnoreCase("Range")) range = e.getValue();
        Map<String, String> h = new HashMap<>();
        h.put("Accept-Ranges", "bytes");
        h.put("Access-Control-Allow-Origin", "*");
        if (range != null && range.startsWith("bytes=") && size > 0) {
            String a = range.substring(6).split("-")[0].trim();
            if (!a.isEmpty()) start = Math.min(Long.parseLong(a), size - 1);
            long skipped = 0;
            while (skipped < start) { long k = in.skip(start - skipped); if (k <= 0) break; skipped += k; }
            h.put("Content-Range", "bytes " + start + "-" + (size - 1) + "/" + size);
            h.put("Content-Length", String.valueOf(size - start));
            return new WebResourceResponse(mime, null, 206, "Partial Content", h, in);
        }
        if (size > 0) h.put("Content-Length", String.valueOf(size));
        return new WebResourceResponse(mime, null, 200, "OK", h, in);
    }

    private String scan() {
        JSONArray arr = new JSONArray();
        String[] cols = { MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION };
        String sel = MediaStore.Audio.Media.DURATION + " >= 10000 AND "
                + MediaStore.Audio.Media.IS_RINGTONE + " = 0 AND "
                + MediaStore.Audio.Media.IS_NOTIFICATION + " = 0 AND "
                + MediaStore.Audio.Media.IS_ALARM + " = 0";
        try (Cursor c = getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, sel, null,
                MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC")) {
            if (c != null) while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("title", c.getString(1));
                o.put("artist", c.getString(2));
                o.put("dur", c.getLong(3));
                arr.put(o);
            }
        } catch (Exception ignored) { }
        return arr.toString();
    }

    class Bridge {
        @JavascriptInterface public boolean hasPerm() {
            return checkSelfPermission(permName()) == PackageManager.PERMISSION_GRANTED;
        }
        @JavascriptInterface public void requestPerm() {
            runOnUiThread(() -> requestPermissions(new String[]{ permName() }, PERM));
        }
        @JavascriptInterface public String getTracks() { return scan(); }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] g) {
        if (req != PERM) return;
        boolean ok = g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED;
        web.evaluateJavascript(ok ? "window.nativeScan&&nativeScan()" : "window.nativeDenied&&nativeDenied()", null);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != PICK || pending == null) { super.onActivityResult(req, res, data); return; }
        Uri[] out = null;
        if (res == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                out = new Uri[n];
                for (int k = 0; k < n; k++) out[k] = data.getClipData().getItemAt(k).getUri();
            } else if (data.getData() != null) out = new Uri[]{ data.getData() };
        }
        pending.onReceiveValue(out);
        pending = null;
    }

    @Override public void onBackPressed() { moveTaskToBack(true); }
}
