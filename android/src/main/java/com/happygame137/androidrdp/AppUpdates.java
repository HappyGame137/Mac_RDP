package com.happygame137.androidrdp;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import com.freerdp.afreerdp.R;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.function.IntConsumer;

import javax.net.ssl.HttpsURLConnection;

final class AppUpdates {
    private static final long MAX_APK_BYTES = 200L * 1024 * 1024;
    private static final int MAX_METADATA_BYTES = 64 * 1024;

    static final class Release {
        final long code;
        final String name;
        final String notes;
        final long size;
        final String path;
        final String sha256;
        final String origin;

        Release(JSONObject json, String origin) throws JSONException {
            this.origin = origin;
            code = json.getLong("versionCode");
            name = json.getString("versionName");
            notes = json.optString("notes");
            size = json.getLong("sizeBytes");
            path = json.getString("downloadPath");
            sha256 = json.getString("sha256");
            if (code <= 0 || name.isEmpty() || size <= 0 || size > MAX_APK_BYTES
                    || !path.equals("/download/rdp-" + code + ".apk") || !sha256.matches("[0-9a-f]{64}")) {
                throw new JSONException("服务器提供的版本信息无效。");
            }
        }
    }

    private final Context context;
    private final String primary;
    private final String fallback;

    static boolean enabled(Context context) {
        return !context.getString(R.string.update_server_primary).isEmpty();
    }

    AppUpdates(Context context) {
        this(context, context.getString(R.string.update_server_primary),
                context.getString(R.string.update_server_fallback));
    }

    AppUpdates(Context context, String primary, String fallback) {
        this.context = context.getApplicationContext();
        this.primary = primary;
        this.fallback = fallback;
    }

    Release check() throws IOException, JSONException {
        if (primary.isEmpty()) {
            throw new IOException("此构建未配置更新服务。");
        }
        HttpsURLConnection connection = openWithFallback(primary, "/v1/app/version");
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int count;
            while ((count = input.read(chunk)) != -1) {
                checkCancelled();
                if (buffer.size() + count > MAX_METADATA_BYTES) {
                    throw new JSONException("服务器提供的版本信息过长。");
                }
                buffer.write(chunk, 0, count);
            }
            JSONObject json = new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
            String origin = "https://" + connection.getURL().getAuthority();
            return json.getBoolean("available") ? new Release(json, origin) : null;
        } finally {
            connection.disconnect();
        }
    }

    File download(Release release, IntConsumer progress) throws IOException, NoSuchAlgorithmException,
            PackageManager.NameNotFoundException {
        File directory = new File(context.getCacheDir(), "updates");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("无法创建更新缓存目录。");
        }
        File[] cached = directory.listFiles();
        if (cached != null) {
            long expiry = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
            for (File file : cached) {
                if (file.lastModified() < expiry) {
                    file.delete();
                }
            }
        }

        File apk = File.createTempFile("rdp-", ".apk", directory);
        boolean ready = false;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            HttpsURLConnection connection = openWithFallback(release.origin, release.path);
            long received = 0;
            try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(apk)) {
                long length = connection.getContentLengthLong();
                if (length >= 0 && length != release.size) {
                    throw new IOException("安装包大小已变化，请重新检查。");
                }
                byte[] chunk = new byte[64 * 1024];
                int lastPercent = -1;
                int count;
                while ((count = input.read(chunk)) != -1) {
                    checkCancelled();
                    received += count;
                    if (received > release.size) {
                        throw new IOException("安装包超过声明的大小。");
                    }
                    digest.update(chunk, 0, count);
                    output.write(chunk, 0, count);
                    int percent = (int) (received * 100 / release.size);
                    if (percent != lastPercent) {
                        progress.accept(percent);
                        lastPercent = percent;
                    }
                }
            } finally {
                connection.disconnect();
            }
            if (received != release.size || !MessageDigest.isEqual(digest.digest(), decodeHash(release.sha256))) {
                throw new IOException("安装包不完整或 SHA-256 校验未通过。");
            }
            checkCancelled();
            verifyArchive(apk, release);
            ready = true;
            return apk;
        } finally {
            if (!ready) {
                apk.delete();
            }
        }
    }

    private HttpsURLConnection openWithFallback(String preferred, String path) throws IOException {
        try {
            return open(preferred, path);
        } catch (SocketException | SocketTimeoutException | UnknownHostException unreachable) {
            checkCancelled();
            String alternate = primary.equals(preferred) ? fallback : primary;
            if (alternate.isEmpty() || alternate.equals(preferred)) {
                throw unreachable;
            }
            return open(alternate, path);
        }
    }

    private HttpsURLConnection open(String origin, String path) throws IOException {
        checkCancelled();
        URI uri = URI.create(origin + path);
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(15000);
        try {
            if (connection.getResponseCode() != HttpsURLConnection.HTTP_OK) {
                throw new IOException("更新服务器返回 HTTP " + connection.getResponseCode() + "。");
            }
            return connection;
        } catch (IOException | RuntimeException e) {
            connection.disconnect();
            throw e;
        }
    }

    private void verifyArchive(File apk, Release release) throws IOException, PackageManager.NameNotFoundException {
        PackageManager packages = context.getPackageManager();
        int flags = PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo incoming = packages.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        PackageInfo installed = packages.getPackageInfo(context.getPackageName(), flags);
        if (incoming == null || !installed.packageName.equals(incoming.packageName)
                || incoming.getLongVersionCode() <= installed.getLongVersionCode()
                || incoming.getLongVersionCode() != release.code || !release.name.equals(incoming.versionName)) {
            throw new IOException("安装包的应用或版本与更新信息不一致。");
        }
        Signature[] ours = installed.signingInfo == null ? null : installed.signingInfo.getApkContentsSigners();
        Signature[] theirs = incoming.signingInfo == null ? null : incoming.signingInfo.getApkContentsSigners();
        if (ours == null || ours.length == 0 || theirs == null
                || !new HashSet<>(Arrays.asList(ours)).equals(new HashSet<>(Arrays.asList(theirs)))) {
            throw new IOException("安装包签名与当前应用不一致。");
        }
    }

    private static byte[] decodeHash(String hex) {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("下载已取消。");
        }
    }
}
