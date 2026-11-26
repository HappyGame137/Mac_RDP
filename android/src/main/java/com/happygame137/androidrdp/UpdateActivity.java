package com.happygame137.androidrdp;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.json.JSONException;

import java.io.File;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLException;

public final class UpdateActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AppUpdates updates;
    private long installedCode;
    private TextView status;
    private TextView notes;
    private ProgressBar progress;
    private LinearLayout actions;
    private File readyApk;
    private boolean waitingForPermission;
    private boolean handedToInstaller;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        updates = new AppUpdates(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        content.addView(label("软件更新", 24));

        String version = "未知";
        try {
            PackageInfo installed = getPackageManager().getPackageInfo(getPackageName(), 0);
            version = installed.versionName;
            installedCode = installed.getLongVersionCode();
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        content.addView(label("当前版本  " + version, 16));
        status = label("", 16);
        status.setPadding(0, padding, 0, padding);
        content.addView(status);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        content.addView(progress);
        notes = label("", 16);
        content.addView(notes);
        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        content.addView(actions);
        Button back = new Button(this);
        back.setText("返回");
        back.setOnClickListener(view -> finish());
        content.addView(back);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);
        check();
    }

    private TextView label(String text, int size) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        return label;
    }

    private void action(String text, Runnable callback) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setOnClickListener(view -> callback.run());
        actions.addView(button);
    }

    private void showStatus(String message) {
        status.setText(message);
        progress.setVisibility(View.GONE);
        actions.removeAllViews();
    }

    private boolean screenOpen() {
        return !isFinishing() && !isDestroyed();
    }

    private void check() {
        showStatus("正在连接更新服务器…");
        notes.setVisibility(View.GONE);
        worker.execute(() -> {
            try {
                AppUpdates.Release release = updates.check();
                runOnUiThread(() -> {
                    if (screenOpen()) {
                        showVersion(release);
                    }
                });
            } catch (SSLException e) {
                runOnUiThread(() -> retry("更新服务器的 HTTPS 验证失败，请检查系统时间与服务器证书。"));
            } catch (JSONException e) {
                runOnUiThread(() -> retry("更新服务器返回的版本信息无效，请稍后重试。"));
            } catch (SocketException | SocketTimeoutException | UnknownHostException e) {
                runOnUiThread(() -> retry("暂时无法检查更新。请确认当前网络可以访问更新服务。"));
            } catch (IOException e) {
                runOnUiThread(() -> retry("读取更新信息失败。\n" + e.getMessage()));
            }
        });
    }

    private void showVersion(AppUpdates.Release release) {
        if (release == null) {
            retry("服务器尚未发布可安装的版本。");
        } else if (release.code <= installedCode) {
            retry("当前版本无需更新。服务器版本  " + release.name);
        } else {
            String size = String.format(Locale.ROOT, "%.1f MB", release.size / (1024.0 * 1024.0));
            showStatus("发现新版本  " + release.name + "\n安装包  " + size);
            if (!release.notes.trim().isEmpty()) {
                notes.setText("本次更新\n" + release.notes);
                notes.setVisibility(View.VISIBLE);
            }
            action("下载并更新", () -> download(release));
        }
    }

    private void retry(String message) {
        if (screenOpen()) {
            showStatus(message);
            action("重新检查", this::check);
        }
    }

    private void download(AppUpdates.Release release) {
        showStatus("正在下载更新…");
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        worker.execute(() -> {
            try {
                File apk = updates.download(release, percent -> runOnUiThread(() -> {
                    if (screenOpen()) {
                        progress.setProgress(percent);
                        status.setText(percent < 100 ? "已下载 " + percent + "%" : "正在校验安装包…");
                    }
                }));
                runOnUiThread(() -> {
                    if (!screenOpen()) {
                        apk.delete();
                        return;
                    }
                    readyApk = apk;
                    install();
                });
            } catch (IOException e) {
                runOnUiThread(() -> retry("更新未完成。\n" + e.getMessage()));
            } catch (NoSuchAlgorithmException | PackageManager.NameNotFoundException e) {
                runOnUiThread(() -> retry("无法校验安装包，请重新检查。"));
            }
        });
    }

    private void install() {
        if (!getPackageManager().canRequestPackageInstalls()) {
            showStatus("请在系统设置中允许本应用安装更新，返回后继续。");
            action("去允许安装", () -> {
                try {
                    waitingForPermission = true;
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.fromParts("package", getPackageName(), null)));
                } catch (ActivityNotFoundException e) {
                    waitingForPermission = false;
                    showStatus("无法打开系统的安装权限设置。");
                    action("重试安装", this::install);
                }
            });
            return;
        }

        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".updates", readyApk);
            startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            handedToInstaller = true;
            showStatus("请在系统安装界面确认更新。");
            action("再次打开安装界面", this::install);
        } catch (ActivityNotFoundException | IllegalArgumentException | SecurityException e) {
            showStatus("暂时无法打开系统安装界面。");
            action("重试安装", this::install);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (waitingForPermission) {
            waitingForPermission = false;
            install();
        }
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        if (readyApk != null && !handedToInstaller) {
            readyApk.delete();
        }
        super.onDestroy();
    }
}
