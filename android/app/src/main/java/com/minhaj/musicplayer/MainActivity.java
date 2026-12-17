package com.minhaj.musicplayer;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.os.Handler;
import android.os.Looper;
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
    static MainActivity self;
    String curTitle, curArtist;
    android.graphics.Bitmap curArt;
    private boolean svcStarted;

    /** Commands from the notification, lock screen or headphone buttons go to the page's playlist logic. */
    static void remote(String cmd) {
        MainActivity m = self;
        if (m != null) m.js("window.remote&&remote('" + cmd + "')");
    }
    static void remoteSeek(long ms) {
        MainActivity m = self;
        if (m == null) return;
        synchronized (m.lock) { if (m.mp != null && m.prepared) m.mp.seekTo((int) ms); }
        m.notifyState();
    }
    boolean isPlayingNow() { synchronized (lock) { try { return mp != null && prepared && mp.isPlaying(); } catch (Exception e) { return false; } } }
    long posMs() { synchronized (lock) { try { return mp != null && prepared ? mp.getCurrentPosition() : 0; } catch (Exception e) { return 0; } } }
    long durMs() { synchronized (lock) { try { return mp != null && prepared ? Math.max(0, mp.getDuration()) : 0; } catch (Exception e) { return 0; } } }

    /** Shows or updates the media notification. */
    void notifyState() {
        main.post(() -> {
            if (PlaybackService.inst != null) { PlaybackService.inst.refresh(); return; }
            if (!isPlayingNow() || svcStarted) return;
            svcStarted = true;
            Intent i = new Intent(this, PlaybackService.class);
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            } catch (Exception e) { svcStarted = false; }
        });
    }
    private void stopService() { svcStarted = false; stopService(new Intent(this, PlaybackService.class)); }

    private void loadArt(String uriStr) {
        new Thread(() -> {
            android.graphics.Bitmap bm = null;
            try {
                Uri u = Uri.parse(uriStr);
                MediaMetadataRetriever m = new MediaMetadataRetriever();
                m.setDataSource(this, u);
                byte[] pic = m.getEmbeddedPicture();
                m.release();
                if (pic != null) {
                    android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    android.graphics.BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                    int sample = 1;
                    while (Math.max(o.outWidth, o.outHeight) / sample > 512) sample *= 2;
                    o = new android.graphics.BitmapFactory.Options();
                    o.inSampleSize = sample;
                    bm = android.graphics.BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                } else if (Build.VERSION.SDK_INT >= 29) {
                    bm = getContentResolver().loadThumbnail(u, new android.util.Size(512, 512), null);
                }
            } catch (Exception ignored) { }
            if (uriStr.equals(curUri)) { curArt = customArt != null ? customArt : bm; notifyState(); }
        }).start();
    }
    private String curUri;
    private static final int PICK = 1, PERM = 2, DEL = 3, DEL29 = 4, IMG = 5, PIC = 6;
    android.graphics.Bitmap customArt;
    private android.media.AudioManager am;
    private ValueCallback<Uri[]> imgCb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable sleeper = this::sleepNow;
    private String pendingDelete;
    private static final String HOST = "appassets.androidplatform.net";
    private WebView web;

    // native player for formats the WebView cannot decode (AMR, 3GP, MIDI, ...)
    private final Object lock = new Object();
    private MediaPlayer mp;
    private boolean prepared, wantPlay;
    private float volume = 0.8f;

    private String permName() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private void js(String code) { runOnUiThread(() -> web.evaluateJavascript(code, null)); }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        self = this;
        am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(permName()) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{ Manifest.permission.POST_NOTIFICATIONS }, 9);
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
                    if (path.startsWith("/media/"))
                        return stream(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                Long.parseLong(path.substring(7))), r.getRequestHeaders());
                    if (path.startsWith("/c/"))
                        return stream(Uri.parse(new String(Base64.decode(path.substring(3), Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8")), r.getRequestHeaders());
                    if (path.startsWith("/art/"))
                        return art(Uri.parse(new String(Base64.decode(path.substring(5), Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8")));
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
                if (imgCb != null) imgCb.onReceiveValue(null);
                imgCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                try { startActivityForResult(Intent.createChooser(i, "Chobi bachho"), IMG); }
                catch (Exception e) { imgCb = null; return false; }
                return true;
            }
        });
        setContentView(web);
        web.loadUrl("https://" + HOST + "/index.html");
    }

    /** Streams a content:// audio file to the WebView, with byte ranges so seeking works. */
    private WebResourceResponse stream(Uri uri, Map<String, String> req) throws Exception {
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = "audio/mpeg";
        AssetFileDescriptor fd = getContentResolver().openAssetFileDescriptor(uri, "r");
        long size = fd.getLength();
        InputStream in = fd.createInputStream();
        String range = null;
        for (Map.Entry<String, String> e : req.entrySet())
            if (e.getKey().equalsIgnoreCase("Range")) range = e.getValue();
        Map<String, String> h = new HashMap<>();
        h.put("Accept-Ranges", "bytes");
        if (range != null && range.startsWith("bytes=") && size > 0) {
            long start = 0;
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

    /** Cover picture embedded in a song (or Android's thumbnail); 404 when there is none. */
    private WebResourceResponse art(Uri uri) {
        byte[] pic = null;
        try {
            MediaMetadataRetriever m = new MediaMetadataRetriever();
            m.setDataSource(this, uri);
            pic = m.getEmbeddedPicture();
            m.release();
        } catch (Exception ignored) { }
        if (pic == null && Build.VERSION.SDK_INT >= 29) {
            try {
                android.graphics.Bitmap b = getContentResolver().loadThumbnail(uri, new android.util.Size(512, 512), null);
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, o);
                pic = o.toByteArray();
            } catch (Exception ignored) { }
        }
        if (pic == null || pic.length == 0) return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, null);
        String mime = (pic.length > 3 && (pic[0] & 0xff) == 0x89) ? "image/png" : "image/jpeg";
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "max-age=86400");
        return new WebResourceResponse(mime, null, 200, "OK", h, new java.io.ByteArrayInputStream(pic));
    }

    /** Every audio file MediaStore knows about: songs, recordings, voice notes, ringtones — no filter. */
    private String scan() {
        JSONArray arr = new JSONArray();
        String[] cols = { MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.DATA };
        try (Cursor c = getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, null, null,
                MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC")) {
            if (c != null) while (c.moveToNext()) {
                long id = c.getLong(0);
                JSONObject o = new JSONObject();
                o.put("uri", ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString());
                o.put("url", "/media/" + id);
                o.put("title", c.getString(1));
                o.put("artist", c.getString(2));
                o.put("dur", c.getLong(3));
                o.put("name", c.getString(4));
                o.put("mime", c.getString(5));
                String data = c.getString(6);
                if (data != null) {
                    String[] parts = data.split("/");
                    if (parts.length > 1) o.put("folder", parts[parts.length - 2]);
                }
                arr.put(o);
            }
        } catch (Exception ignored) { }
        return arr.toString();
    }

    private JSONObject describe(Uri uri) {
        JSONObject o = new JSONObject();
        try {
            String name = null;
            try (Cursor c = getContentResolver().query(uri, new String[]{ OpenableColumns.DISPLAY_NAME }, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(0);
            }
            long dur = 0;
            try {
                MediaMetadataRetriever m = new MediaMetadataRetriever();
                m.setDataSource(this, uri);
                String d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) dur = Long.parseLong(d);
                o.put("title", m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
                o.put("artist", m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
                m.release();
            } catch (Exception ignored) { }
            o.put("uri", uri.toString());
            o.put("url", "/c/" + Base64.encodeToString(uri.toString().getBytes("UTF-8"), Base64.URL_SAFE | Base64.NO_WRAP));
            o.put("name", name == null ? "" : name);
            o.put("mime", getContentResolver().getType(uri));
            o.put("dur", dur);
        } catch (Exception ignored) { }
        return o;
    }

    class Bridge {
        @JavascriptInterface public boolean hasPerm() {
            return checkSelfPermission(permName()) == PackageManager.PERMISSION_GRANTED;
        }
        @JavascriptInterface public void requestPerm() {
            runOnUiThread(() -> requestPermissions(Build.VERSION.SDK_INT <= 28
                    ? new String[]{ permName(), Manifest.permission.WRITE_EXTERNAL_STORAGE }
                    : Build.VERSION.SDK_INT >= 33
                    ? new String[]{ permName(), Manifest.permission.POST_NOTIFICATIONS }
                    : new String[]{ permName() }, PERM));
        }
        @JavascriptInterface public String getTracks() { return scan(); }
        // phone's media volume (0..1)
        @JavascriptInterface public double getSysVol() {
            int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            return max == 0 ? 0 : (double) am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / max;
        }
        @JavascriptInterface public void setSysVol(double v) {
            int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            try { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (int) Math.round(Math.max(0, Math.min(1, v)) * max), 0); }
            catch (Exception ignored) { }
        }
        @JavascriptInterface public void pickImage() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                try { startActivityForResult(Intent.createChooser(i, "Chobi bachho"), PIC); } catch (Exception ignored) { }
            });
        }
        @JavascriptInterface public void setCustomArt(String dataUrl) {
            android.graphics.Bitmap bm = null;
            try {
                if (dataUrl != null && dataUrl.contains(",")) {
                    byte[] b = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT);
                    bm = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length);
                }
            } catch (Exception ignored) { }
            customArt = bm;
            if (bm != null) curArt = bm; else if (curUri != null) loadArt(curUri);
            notifyState();
        }
        @JavascriptInterface public void deleteFile(String uri) { runOnUiThread(() -> startDelete(uri)); }
        @JavascriptInterface public void pick() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{ "audio/*", "application/ogg", "application/x-flac", "video/3gpp", "audio/midi" });
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                try { startActivityForResult(i, PICK); } catch (Exception ignored) { }
            });
        }

        // --- native player ---
        @JavascriptInterface public void nLoad(String uri, boolean autoplay) {
            synchronized (lock) {
                release();
                prepared = false;
                wantPlay = autoplay;
                try {
                    mp = new MediaPlayer();
                    mp.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
                    mp.setDataSource(MainActivity.this, Uri.parse(uri));
                    mp.setWakeMode(MainActivity.this, android.os.PowerManager.PARTIAL_WAKE_LOCK);
                    final MediaPlayer me = mp;
                    mp.setOnPreparedListener(p -> { synchronized (lock) {
                        if (p != mp) return;
                        prepared = true; p.setVolume(volume, volume);
                        if (wantPlay) p.start();
                    } notifyState(); });
                    mp.setOnCompletionListener(p -> { if (p == mp) { notifyState(); js("window.nativeEnded&&nativeEnded()"); } });
                    mp.setOnErrorListener((p, w, x) -> { if (p == mp) js("window.nativeError&&nativeError()"); return true; });
                    mp.prepareAsync();
                } catch (Exception e) {
                    release();
                    js("window.nativeError&&nativeError()");
                }
            }
        }
        @JavascriptInterface public void nResume() {
            synchronized (lock) { wantPlay = true; if (mp != null && prepared) mp.start(); }
            notifyState();
        }
        @JavascriptInterface public void nPause() {
            synchronized (lock) { wantPlay = false; if (mp != null && prepared && mp.isPlaying()) mp.pause(); }
            notifyState();
        }
        @JavascriptInterface public void nSeek(double sec) {
            synchronized (lock) { if (mp != null && prepared) mp.seekTo((int) (sec * 1000)); }
            notifyState();
        }
        @JavascriptInterface public void nVolume(double v) {
            synchronized (lock) { volume = (float) v; if (mp != null) mp.setVolume(volume, volume); }
        }
        @JavascriptInterface public void nStop() { synchronized (lock) { release(); } notifyState(); }
        @JavascriptInterface public void nMeta(String title, String artist, String uri) {
            curTitle = title; curArtist = artist; curUri = uri; curArt = customArt;
            notifyState();
            if (uri != null && !uri.isEmpty()) loadArt(uri);
        }
        /** Sleep timer kept on the Android side too, so it fires even if the page is paused. 0 cancels. */
        @JavascriptInterface public void nSleep(double ms) {
            main.removeCallbacks(sleeper);
            if (ms > 0) main.postDelayed(sleeper, (long) ms);
        }
        @JavascriptInterface public String nState() {
            synchronized (lock) {
                if (mp == null || !prepared) return "{\"pos\":0,\"dur\":0,\"playing\":" + (mp != null && wantPlay) + "}";
                return "{\"pos\":" + mp.getCurrentPosition() / 1000.0 + ",\"dur\":" + Math.max(0, mp.getDuration()) / 1000.0
                        + ",\"playing\":" + mp.isPlaying() + "}";
            }
        }
    }

    /** Deletes a file from the phone. Android 10+ shows its own confirmation dialog. */
    private void startDelete(String uriStr) {
        synchronized (lock) { release(); }
        pendingDelete = uriStr;
        Uri u = Uri.parse(uriStr);
        try {
            if (!"media".equals(u.getAuthority())) { // a file picked with "+ Gaan add"
                deleted(DocumentsContract.deleteDocument(getContentResolver(), u));
                return;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), java.util.Collections.singletonList(u));
                startIntentSenderForResult(pi.getIntentSender(), DEL, null, 0, 0, 0);
                return;
            }
            tryDelete(u);
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT == 29 && e instanceof RecoverableSecurityException) {
                try {
                    startIntentSenderForResult(((RecoverableSecurityException) e).getUserAction().getActionIntent().getIntentSender(), DEL29, null, 0, 0, 0);
                    return;
                } catch (Exception ignored) { }
            }
            deleted(false);
        }
    }

    private void tryDelete(Uri u) { deleted(getContentResolver().delete(u, null, null) > 0); }

    private void deleted(boolean ok) {
        if (pendingDelete == null) return;
        js("window.nativeDeleted&&nativeDeleted(" + JSONObject.quote(pendingDelete) + "," + ok + ")");
        pendingDelete = null;
    }

    private void sleepNow() {
        synchronized (lock) { if (mp != null && prepared && mp.isPlaying()) mp.pause(); wantPlay = false; }
        notifyState();
        js("window.nativeSleep&&nativeSleep()");
    }

    private void release() {
        if (mp != null) { try { mp.reset(); mp.release(); } catch (Exception ignored) { } mp = null; }
        prepared = false;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] g) {
        if (req != PERM) return;
        boolean ok = g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED;
        js(ok ? "window.nativeScan&&nativeScan()" : "window.nativeDenied&&nativeDenied()");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == PIC) {
            final Uri u = res == RESULT_OK && data != null ? (data.getData() != null ? data.getData()
                    : data.getClipData() != null && data.getClipData().getItemCount() > 0 ? data.getClipData().getItemAt(0).getUri() : null) : null;
            if (u == null) return;
            new Thread(() -> {
                String out = "";
                try {
                    android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    try (InputStream in = getContentResolver().openInputStream(u)) { android.graphics.BitmapFactory.decodeStream(in, null, o); }
                    int sample = 1;
                    while (Math.max(o.outWidth, o.outHeight) / sample > 1000) sample *= 2;
                    o = new android.graphics.BitmapFactory.Options();
                    o.inSampleSize = sample;
                    android.graphics.Bitmap bm;
                    try (InputStream in = getContentResolver().openInputStream(u)) { bm = android.graphics.BitmapFactory.decodeStream(in, null, o); }
                    if (bm != null) {
                        float z = Math.min(1f, 800f / Math.max(bm.getWidth(), bm.getHeight()));
                        if (z < 1f) bm = android.graphics.Bitmap.createScaledBitmap(bm, Math.round(bm.getWidth() * z), Math.round(bm.getHeight() * z), true);
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, bo);
                        out = "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
                    }
                } catch (Exception ignored) { }
                js("window.nativePic&&nativePic(" + JSONObject.quote(out) + ")");
            }).start();
            return;
        }
        if (req == IMG) {
            Uri[] got = null;
            if (res == RESULT_OK && data != null) {
                if (data.getData() != null) got = new Uri[]{ data.getData() };
                else if (data.getClipData() != null && data.getClipData().getItemCount() > 0) got = new Uri[]{ data.getClipData().getItemAt(0).getUri() };
            }
            if (imgCb != null) imgCb.onReceiveValue(got);
            imgCb = null;
            return;
        }
        if (req == DEL) { deleted(res == RESULT_OK); return; }
        if (req == DEL29) {
            if (res == RESULT_OK && pendingDelete != null) { try { tryDelete(Uri.parse(pendingDelete)); } catch (Exception e) { deleted(false); } }
            else deleted(false);
            return;
        }
        if (req != PICK) { super.onActivityResult(req, res, data); return; }
        if (res != RESULT_OK || data == null) return;
        final java.util.List<Uri> uris = new java.util.ArrayList<>();
        if (data.getClipData() != null)
            for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        new Thread(() -> {
            JSONArray arr = new JSONArray();
            for (Uri u : uris) {
                try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); } catch (Exception ignored) { }
                arr.put(describe(u));
            }
            js("window.nativePicked&&nativePicked(" + JSONObject.quote(arr.toString()) + ")");
        }).start();
    }

    @Override public void onBackPressed() { moveTaskToBack(true); }

    @Override protected void onDestroy() { synchronized (lock) { release(); } stopService(); if (self == this) self = null; super.onDestroy(); }
}
