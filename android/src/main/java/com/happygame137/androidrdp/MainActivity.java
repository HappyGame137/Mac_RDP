package com.happygame137.androidrdp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.freerdp.freerdpcore.application.SessionState;
import com.freerdp.freerdpcore.presentation.ExtendedKeyboardView;
import com.freerdp.freerdpcore.presentation.RailWindowManager;
import com.freerdp.freerdpcore.presentation.ScrollView2D;
import com.freerdp.freerdpcore.presentation.SessionInputManager;
import com.freerdp.freerdpcore.presentation.TouchPointerView;
import com.freerdp.freerdpcore.services.LibFreeRDP;

import org.json.JSONException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xfff0f5f4;
    private static final int INK = 0xff172a2d;
    private static final int MUTED = 0xff4c6266;
    private static final int ACCENT = 0xff00695f;
    private static final String LOCAL_ONLY_CLIP = "com.happygame137.androidrdp.LOCAL_ONLY_CLIP";
    private static final ExecutorService CREDENTIALS = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable adjustResolution = this::applyViewportSize;
    private final ClipboardManager.OnPrimaryClipChangedListener clipboardChanged = () -> sendPhoneClipboard(false);
    private ClipboardManager sharedClipboard;
    private SharedPreferences profiles;
    private String appVersion;
    private DesktopSession session;
    private DesktopSession lastSession;
    private DesktopView desktop;
    private RailWindowManager railWindows;
    private SessionInputManager input;
    private ScrollView2D viewport;
    private Bitmap desktopBitmap;
    private TextView stage;
    private Button disconnect;
    private Button reconnect;
    private Button keyboard;
    private Button sessionMenu;
    private ExtendedKeyboardView extraKeys;
    private Profile pendingProfile;
    private byte[] pendingSecret;
    private boolean foreground;
    private int credentialRequest;
    private boolean readingPassword;
    private AlertDialog editorDialog;
    private AlertDialog passwordDialog;
    private AlertDialog certificateDialog;
    private CompletableFuture<Integer> certificateDecision;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        profiles = getSharedPreferences("profiles_v1", MODE_PRIVATE);
        try {
            appVersion = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            appVersion = "未知";
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String text, int size) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(INK);
        return view;
    }

    private Button button(String text, Runnable action) {
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setText(text);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private Button primary(String text, Runnable action) {
        Button view = button(text, action);
        view.setTextColor(Color.WHITE);
        view.setBackgroundTintList(ColorStateList.valueOf(ACCENT));
        return view;
    }

    private TextView heading(String text, int size) {
        TextView view = label(text, size);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private LinearLayout card() {
        LinearLayout view = column();
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setCornerRadius(dp(18));
        view.setBackground(background);
        view.setPadding(dp(16), dp(14), dp(16), dp(10));
        return view;
    }

    private void addSection(LinearLayout parent, View view, int spacing) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(spacing);
        parent.addView(view, params);
    }

    private void addAction(LinearLayout row, Button action) {
        action.setMinWidth(0);
        row.addView(action, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void showProfiles() {
        clearPendingConnection();
        session = null;
        desktopBitmap = null;
        desktop = null;
        railWindows = null;
        input = null;
        viewport = null;
        extraKeys = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);

        LinearLayout content = column();
        content.setPadding(dp(18), dp(22), dp(18), dp(22));
        content.addView(heading("远程应用", 30));
        TextView subtitle = label("Android Low Latency RDP", 14);
        subtitle.setTextColor(MUTED);
        content.addView(subtitle);
        addSection(content, primary("添加 RemoteApp", () -> editProfile(null, true)), 14);
        content.addView(button("添加桌面连接", () -> editProfile(null, false)));

        ArrayList<Profile> saved = new ArrayList<>();
        profiles.getAll().forEach((id, data) -> {
            if (data instanceof String) {
                try {
                    saved.add(Profile.deserialize(id, (String) data));
                } catch (JSONException ignored) {
                    // An invalid profile does not prevent access to other connections.
                }
            }
        });
        saved.sort(Comparator.comparing((Profile p) -> !p.isRemoteApp())
                .thenComparing(p -> p.remoteApp).thenComparing(Profile::endpoint).thenComparing(p -> p.user));
        addSection(content, heading("我的连接", 18), 20);
        if (saved.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(label("添加已发布的应用，连接后直接使用应用窗口。", 15));
            addSection(content, empty, 10);
        }
        for (Profile profile : saved) {
            LinearLayout entry = card();
            entry.addView(heading(profile.isRemoteApp() ? profile.remoteApp.substring(2) : profile.endpoint(), 18));
            String account = profile.domain.isEmpty() ? profile.user : profile.domain + "\\" + profile.user;
            TextView detail = label((profile.isRemoteApp() ? profile.endpoint() + "  ·  RemoteApp" : "完整桌面")
                    + "  ·  " + account + "  ·  " + profile.resolutionLabel()
                    + (profile.savedPassword == null ? "" : "  ·  已保存密码")
                    + (profile.shareClipboard ? "  ·  剪贴板" : "") + (profile.shareFiles ? "  ·  本地文件" : ""), 14);
            detail.setTextColor(MUTED);
            addSection(entry, detail, 5);
            LinearLayout actions = new LinearLayout(this);
            addAction(actions, primary(profile.isRemoteApp() ? "打开应用" : "连接", () -> connectProfile(profile, false)));
            addAction(actions, button("编辑", () -> editProfile(profile, profile.isRemoteApp())));
            addAction(actions, button("删除", () -> deleteProfile(profile)));
            addSection(entry, actions, 8);
            addSection(content, entry, 10);
        }
        LinearLayout tools = new LinearLayout(this);
        addAction(tools, button("诊断与版本", this::showDiagnostics));
        if (AppUpdates.enabled(this)) {
            addAction(tools, button("检查更新", () -> startActivity(new Intent(this, UpdateActivity.class))));
        }
        addSection(content, tools, 14);
        content.addView(button("手机本地文件", this::openLocalFiles));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.setFillViewport(true);
        FrameLayout center = new FrameLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = Math.min(MeasureSpec.getSize(widthSpec), dp(640));
                content.getLayoutParams().width = width;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        center.addView(content, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        scroll.addView(center);
        setContentView(scroll);
    }

    private EditText field(LinearLayout form, String title, String initial, int type) {
        form.addView(label(title, 14));
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setText(initial);
        field.setSelectAllOnFocus(true);
        field.setContentDescription(title);
        form.addView(field);
        return field;
    }

    private EditText passwordField(LinearLayout form, String title) {
        EditText password = field(form, title, "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        password.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        return password;
    }

    private static byte[] readSecret(EditText password) {
        Editable typed = password.getText();
        for (int i = 0; i < typed.length(); i++) {
            if (typed.charAt(i) == 0) {
                password.setError("密码包含无效字符");
                return null;
            }
        }
        char[] chars = new char[typed.length()];
        TextUtils.getChars(typed, 0, typed.length(), chars, 0);
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars));
        byte[] secret = new byte[encoded.remaining()];
        encoded.get(secret);
        Arrays.fill(chars, '\0');
        if (encoded.hasArray()) {
            Arrays.fill(encoded.array(), (byte) 0);
        }
        return secret;
    }

    private void saveProfile(Profile profile, byte[] secret, AlertDialog dialog, Consumer<Profile> done) {
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setEnabled(false);
        CREDENTIALS.execute(() -> {
            Profile saved = null;
            try {
                Profile next = secret == null ? profile : profile.withPassword(SavedPasswords.encrypt(profile, secret));
                if (profiles.edit().putString(next.id, next.serialize()).commit()) {
                    saved = next;
                }
            } catch (GeneralSecurityException | IOException | RuntimeException ignored) {
                // Surface a generic error without logging credentials or ciphertext.
            } finally {
                if (secret != null) {
                    Arrays.fill(secret, (byte) 0);
                }
            }
            Profile result = saved;
            main.post(() -> {
                if (!isDestroyed() && foreground && dialog.isShowing()) {
                    if (result == null) {
                        save.setEnabled(true);
                        Toast.makeText(this, "无法保存连接，请重试", Toast.LENGTH_SHORT).show();
                    } else {
                        dialog.dismiss();
                        done.accept(result);
                    }
                }
            });
        });
    }

    private void editProfile(Profile old, boolean remoteApp) {
        if (readingPassword || editorDialog != null) {
            return;
        }
        LinearLayout form = column();
        form.setPadding(dp(22), dp(10), dp(22), dp(10));
        EditText alias = remoteApp ? field(form, "RemoteApp 发布别名", old == null ? "" : old.remoteApp,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) : null;
        if (alias != null) {
            alias.setHint("例如 ||notepad");
        }
        EditText host = field(form, "主机或 IP 地址", old == null ? "" : old.host,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText port = field(form, "端口", old == null ? "3389" : Integer.toString(old.port),
                InputType.TYPE_CLASS_NUMBER);
        EditText user = field(form, "用户名", old == null ? "" : old.user,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText domain = field(form, "域（可选）", old == null ? "" : old.domain,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        form.addView(label(remoteApp ? "应用画布分辨率" : "桌面分辨率", 14));
        Spinner resolution = new Spinner(this);
        ArrayAdapter<String> options = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new String[]{"自动适配", "1280 × 720", "1920 × 1080"});
        options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        resolution.setAdapter(options);
        resolution.setSelection(old == null || old.isAdaptive() ? 0 : old.width == 1920 ? 2 : 1);
        resolution.setContentDescription("桌面分辨率");
        form.addView(resolution);
        addSection(form, label(remoteApp ? "使用服务端已发布的别名。窗口随手机屏幕缩放。"
                : "自动适配会随可用桌面区域调整。", 13), 4);
        boolean remembered = old != null && old.savedPassword != null;
        EditText password = passwordField(form, "保存的密码（选填）");
        if (remembered) {
            password.setHint("留空保留当前密码");
        }
        CheckBox forget = new CheckBox(this);
        if (remembered) {
            forget.setText("清除已保存密码");
            forget.setOnCheckedChangeListener((view, checked) -> password.setEnabled(!checked));
            form.addView(forget);
        }
        form.addView(label("保存的密码只用于该主机和账号。", 13));
        addSection(form, heading("本地资源", 16), 14);
        CheckBox clipboard = new CheckBox(this);
        clipboard.setText("共享文本剪贴板");
        clipboard.setChecked(old != null && old.shareClipboard);
        form.addView(clipboard);
        CheckBox files = new CheckBox(this);
        files.setText("共享手机本地文件夹");
        files.setChecked(old != null && old.shareFiles);
        form.addView(files);
        form.addView(label("在 Windows 中通过 \\\\tsclient\\Phone 读写手机的 RDP 本地文件。", 13));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        String kind = remoteApp ? "RemoteApp" : "桌面连接";
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle((old == null ? "添加 " : "编辑 ") + kind)
                .setView(scroll).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        editorDialog = dialog;
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.setOnDismissListener(ignored -> {
            password.getText().clear();
            editorDialog = null;
        });
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String address;
                    int number;
                    try {
                        address = Profile.normalizeHost(host.getText().toString());
                    } catch (IllegalArgumentException e) {
                        host.setError("请输入有效的 IP 地址或主机名");
                        return;
                    }
                    try {
                        number = Integer.parseInt(port.getText().toString());
                        if (number < 1 || number > 65535) {
                            throw new NumberFormatException();
                        }
                    } catch (NumberFormatException e) {
                        port.setError("端口范围为 1–65535");
                        return;
                    }
                    String username = user.getText().toString().trim();
                    String realm = domain.getText().toString().trim();
                    if (username.isEmpty() || username.chars().anyMatch(Character::isISOControl)) {
                        user.setError("请输入有效的用户名");
                        return;
                    }
                    if (realm.chars().anyMatch(Character::isISOControl)) {
                        domain.setError("请输入有效的域");
                        return;
                    }
                    String program = "";
                    if (alias != null) {
                        try {
                            program = Profile.normalizeRemoteApp(alias.getText().toString());
                        } catch (IllegalArgumentException e) {
                            alias.setError("请输入服务器发布的应用别名，例如 ||notepad");
                            return;
                        }
                    }
                    int width = new int[]{Profile.AUTO, 1280, 1920}[resolution.getSelectedItemPosition()];
                    Profile profile = new Profile(old == null ? UUID.randomUUID().toString() : old.id,
                            address, number, username, realm, width, null, clipboard.isChecked(), files.isChecked(), program);
                    byte[] secret = null;
                    if (!forget.isChecked()) {
                        if (password.length() > 0) {
                            secret = readSecret(password);
                            if (secret == null) {
                                return;
                            }
                        } else if (remembered && profile.credentialScope().equals(old.credentialScope())) {
                            profile = profile.withPassword(old.savedPassword);
                        }
                    }
                    saveProfile(profile, secret, dialog, saved -> showProfiles());
                }));
        dialog.show();
    }

    private void deleteProfile(Profile profile) {
        if (readingPassword) {
            return;
        }
        new AlertDialog.Builder(this).setTitle("删除连接").setMessage(profile.endpoint())
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    profiles.edit().remove(profile.id).apply();
                    showProfiles();
                }).show();
    }

    private void connectProfile(Profile profile, boolean prompt) {
        if (!foreground || readingPassword || pendingProfile != null || editorDialog != null
                || passwordDialog != null || (session != null && !session.isFinished())) {
            return;
        }
        if (prompt || profile.savedPassword == null) {
            promptPassword(profile);
            return;
        }
        readingPassword = true;
        int request = ++credentialRequest;
        CREDENTIALS.execute(() -> {
            byte[] secret = null;
            try {
                secret = SavedPasswords.decrypt(profile);
            } catch (GeneralSecurityException | IOException | RuntimeException ignored) {
                // Let the user replace an unreadable credential.
            }
            byte[] result = secret;
            main.post(() -> {
                if (request != credentialRequest || !foreground || isDestroyed()) {
                    if (result != null) {
                        Arrays.fill(result, (byte) 0);
                    }
                    return;
                }
                readingPassword = false;
                if (result == null) {
                    Toast.makeText(this, "已保存的密码无法读取，请重新输入", Toast.LENGTH_SHORT).show();
                    promptPassword(profile);
                } else {
                    beginSession(profile, result);
                }
            });
        });
    }

    private void promptPassword(Profile profile) {
        LinearLayout form = column();
        form.setPadding(dp(22), dp(12), dp(22), dp(8));
        EditText password = passwordField(form, "密码");
        CheckBox remember = new CheckBox(this);
        remember.setText("保存密码");
        remember.setChecked(profile.savedPassword != null);
        form.addView(remember);
        form.addView(label("勾选后，后续连接可直接登录。", 13));

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(profile.endpoint())
                .setView(form).setNegativeButton("取消", null).setPositiveButton("开始连接", null).create();
        passwordDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            password.getText().clear();
            if (passwordDialog == dialog) {
                passwordDialog = null;
            }
        });
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    byte[] secret = readSecret(password);
                    if (secret == null) {
                        return;
                    }
                    getSystemService(InputMethodManager.class).hideSoftInputFromWindow(password.getWindowToken(), 0);
                    if (remember.isChecked()) {
                        saveProfile(profile, secret, dialog, saved -> {
                            passwordDialog = null;
                            connectProfile(saved, false);
                        });
                    } else {
                        Profile current = profile.withPassword(null);
                        if (profile.savedPassword != null) {
                            profiles.edit().putString(current.id, current.serialize()).apply();
                        }
                        dialog.dismiss();
                        beginSession(current, secret);
                    }
                }));
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        password.setOnEditorActionListener((view, action, event) -> {
            if (action == EditorInfo.IME_ACTION_GO) {
                Button start = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                if (start.isEnabled()) {
                    start.performClick();
                }
                return true;
            }
            return false;
        });
        password.requestFocus();
        dialog.show();
    }

    private void beginSession(Profile profile, byte[] secret) {
        pendingProfile = profile;
        pendingSecret = secret;
        session = null;
        showSession(profile);
    }

    private void clearPendingConnection() {
        main.removeCallbacks(adjustResolution);
        pendingProfile = null;
        if (pendingSecret != null) {
            Arrays.fill(pendingSecret, (byte) 0);
            pendingSecret = null;
        }
    }

    private void scheduleViewportSize() {
        main.removeCallbacks(adjustResolution);
        main.postDelayed(adjustResolution, 250);
    }

    private void applyViewportSize() {
        if (!foreground || viewport == null || viewport.getWidth() <= 0 || viewport.getHeight() <= 0) {
            return;
        }
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(viewport);
        boolean imeVisible = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
        if (pendingProfile != null) {
            Profile profile = pendingProfile;
            byte[] secret = pendingSecret;
            pendingProfile = null;
            pendingSecret = null;
            int height = viewport.getHeight();
            if (imeVisible) {
                // The password dialog's keyboard can still be animating out of the resized window.
                int keyboardInset = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                int barInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
                height += Math.max(0, keyboardInset - barInset);
            }
            Size requested = profile.desktopSize(viewport.getWidth(), height);
            session = DesktopSession.start(this, profile, requested, secret);
            if (session == null) {
                Toast.makeText(this, "上一会话正在清理，请稍后重试", Toast.LENGTH_SHORT).show();
                showProfiles();
            } else {
                lastSession = session;
            }
        } else if (session != null && !session.profile.isRemoteApp() && session.profile.isAdaptive() && !session.isFinished()
                && !imeVisible && extraKeys.getVisibility() != View.VISIBLE) {
            session.resizeDesktop(session.profile.desktopSize(viewport.getWidth(), viewport.getHeight()));
        }
    }

    private void showSession(Profile profile) {
        setRequestedOrientation(profile.isRemoteApp() || profile.isAdaptive() ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout content = column();
        content.setBackgroundColor(Color.BLACK);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), 0, dp(6), 0);
        bar.setBackgroundColor(Color.rgb(227, 240, 238));
        stage = label("正在连接", 15);
        stage.setMaxLines(2);
        bar.addView(stage, new LinearLayout.LayoutParams(0, -2, 1));
        keyboard = button("键盘", () -> input.toggleKeyboard());
        sessionMenu = button("更多", this::showSessionMenu);
        bar.addView(keyboard);
        bar.addView(sessionMenu);
        reconnect = button("重连", () -> connectProfile(profile, session.authenticationFailed()));
        bar.addView(reconnect);
        reconnect.setVisibility(View.GONE);
        disconnect = button("取消连接", () -> {
            if (session == null || session.isFinished()) {
                showProfiles();
            } else {
                session.cancel();
            }
        });
        bar.addView(disconnect);
        content.addView(bar);
        setInputButtons(false);

        desktopBitmap = null;
        desktop = new DesktopView(this);
        viewport = new ScrollView2D(this);
        viewport.setVerticalScrollBarEnabled(false);
        viewport.setHorizontalScrollBarEnabled(false);
        viewport.setScrollEnabled(false);
        railWindows = null;
        if (profile.isRemoteApp()) {
            desktop.setContentDescription("远程应用画布");
            desktop.setRailMode(true);
            DesktopView surfaceView = desktop;
            FrameLayout canvas = new FrameLayout(this) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    surfaceView.measure(widthSpec, heightSpec);
                    super.onMeasure(MeasureSpec.makeMeasureSpec(surfaceView.getMeasuredWidth(), MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(surfaceView.getMeasuredHeight(), MeasureSpec.EXACTLY));
                }
            };
            canvas.addView(desktop, new FrameLayout.LayoutParams(-2, -2));
            railWindows = new RailWindowManager(this, canvas, desktop, id -> {
                DesktopSession current = session;
                if (current != null && current.profile.isRemoteApp()) {
                    current.onRailWindowDrawn(id);
                }
            });
            desktop.setRailWindows(railWindows);
            viewport.addView(canvas, new FrameLayout.LayoutParams(-2, -2));
        } else {
            viewport.addView(desktop, new FrameLayout.LayoutParams(-2, -2));
        }
        viewport.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            fitDesktop();
            scheduleViewportSize();
        });
        ViewCompat.setOnApplyWindowInsetsListener(viewport, (view, insets) -> {
            scheduleViewportSize();
            return insets;
        });
        content.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));

        extraKeys = new ExtendedKeyboardView(this);
        extraKeys.setVisibility(View.GONE);
        content.addView(extraKeys, new LinearLayout.LayoutParams(-1, -2));
        TouchPointerView pointer = new TouchPointerView(this);
        input = new SessionInputManager(this, viewport, desktop, pointer, extraKeys);
        desktop.setInputManager(input);
        desktop.setSessionViewListener(input);
        desktop.setScaleGestureDetector(new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener()));
        setContentView(content);
        desktop.requestFocus();
    }

    private void showSessionMenu() {
        PopupMenu menu = new PopupMenu(this, sessionMenu);
        if (session != null && session.isShowingDesktop()) {
            menu.getMenu().add("Home").setOnMenuItemClickListener(item -> sendKey(KeyEvent.KEYCODE_MOVE_HOME));
            menu.getMenu().add("End").setOnMenuItemClickListener(item -> sendKey(KeyEvent.KEYCODE_MOVE_END));
            menu.getMenu().add("Esc").setOnMenuItemClickListener(item -> sendKey(KeyEvent.KEYCODE_ESCAPE));
            if (session.profile.shareClipboard) {
                menu.getMenu().add("发送手机剪贴板").setOnMenuItemClickListener(item -> {
                    sendPhoneClipboard(true);
                    return true;
                });
            }
        }
        menu.getMenu().add("诊断").setOnMenuItemClickListener(item -> {
            showDiagnostics();
            return true;
        });
        menu.show();
    }

    private boolean sendKey(int keyCode) {
        if (session != null && session.isShowingDesktop()) {
            desktop.pressKey(keyCode);
        }
        return true;
    }

    private void openLocalFiles() {
        Intent files = new Intent(Intent.ACTION_VIEW,
                DocumentsContract.buildRootUri(getPackageName() + ".documents", LocalDocuments.ROOT));
        try {
            startActivity(files);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "请在系统文件应用中打开「RDP 本地文件」", Toast.LENGTH_LONG).show();
        }
    }

    private void sendPhoneClipboard(boolean manual) {
        if (!foreground || session == null || !session.isShowingDesktop() || sharedClipboard == null) {
            return;
        }
        ClipData clip = sharedClipboard.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
            PersistableBundle flags = clip.getDescription().getExtras();
            CharSequence text = clip.getItemAt(0).getText();
            if (text != null && text.length() > 0 && text.length() <= 128 * 1024
                    && (flags == null || (!flags.getBoolean(LOCAL_ONLY_CLIP)
                    && !flags.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)))) {
                session.sendClipboard(text.toString());
                return;
            }
        }
        if (manual) {
            Toast.makeText(this, "剪贴板中没有可共享的文本", Toast.LENGTH_SHORT).show();
        }
    }

    private void copyToPhone(String label, String value) {
        ClipData clip = ClipData.newPlainText(label, value);
        PersistableBundle flags = new PersistableBundle();
        flags.putBoolean(LOCAL_ONLY_CLIP, true);
        flags.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(flags);
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);
    }

    void receiveClipboard(DesktopSession candidate, String text) {
        if (foreground && owns(candidate) && sharedClipboard != null && text.length() <= 128 * 1024) {
            copyToPhone("远程桌面文本", text);
        }
    }

    private void fitDesktop() {
        if (desktopBitmap == null || viewport.getWidth() <= 0 || viewport.getHeight() <= 0) {
            return;
        }
        float zoom = Math.min((float) viewport.getWidth() / desktopBitmap.getWidth(),
                (float) viewport.getHeight() / desktopBitmap.getHeight());
        if (desktop.getZoom() != zoom) {
            desktop.setZoom(zoom);
            viewport.scrollTo(0, 0);
        }
    }

    private boolean owns(DesktopSession candidate) {
        return session == candidate && !isDestroyed();
    }

    RailWindowManager railWindows(DesktopSession candidate) {
        return owns(candidate) ? railWindows : null;
    }

    void bindSurface(DesktopSession candidate, SessionState state, Bitmap bitmap) {
        if (owns(candidate)) {
            desktopBitmap = bitmap;
            desktop.onSurfaceChange(state);
            input.setBitmap(bitmap);
            fitDesktop();
        }
    }

    void repaint(DesktopSession candidate) {
        if (owns(candidate)) {
            desktop.repaint(candidate.isShowingDesktop() ? null : candidate::onFrameDrawn);
        }
    }

    void enableInput(DesktopSession candidate, long instance, Bitmap bitmap) {
        if (owns(candidate)) {
            input.attachSession(instance, bitmap);
            setInputButtons(true);
            disconnect.setText("断开");
            if (candidate.profile.shareClipboard) {
                sharedClipboard = getSystemService(ClipboardManager.class);
                sharedClipboard.addPrimaryClipChangedListener(clipboardChanged);
            }
        }
    }

    private void setInputButtons(boolean enabled) {
        keyboard.setVisibility(enabled ? View.VISIBLE : View.GONE);
    }

    void setPointer(DesktopSession candidate, int[] pixels, int width, int height, int hotX, int hotY) {
        if (owns(candidate)) {
            desktop.setRemoteCursor(pixels, width, height, hotX, hotY);
        }
    }

    void setDefaultPointer(DesktopSession candidate) {
        if (owns(candidate)) {
            desktop.setDefaultCursor();
        }
    }

    void sessionStage(DesktopSession candidate, String value) {
        if (owns(candidate)) {
            stage.setText(value);
        }
    }

    void disarm(DesktopSession candidate) {
        if (!owns(candidate)) {
            return;
        }
        if (sharedClipboard != null) {
            sharedClipboard.removePrimaryClipChangedListener(clipboardChanged);
            sharedClipboard = null;
        }
        if (certificateDecision != null) {
            certificateDecision.complete(0);
            certificateDecision = null;
        }
        if (certificateDialog != null) {
            certificateDialog.dismiss();
        }
        input.cancelPendingEvents();
        input.hideKeyboards();
        input.attachSession(0, null);
        if (railWindows != null) {
            railWindows.clear();
        }
        desktop.setVisibility(View.INVISIBLE);
        desktopBitmap = null;
        setInputButtons(false);
        disconnect.setEnabled(false);
    }

    void sessionFinished(DesktopSession candidate) {
        if (owns(candidate)) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            reconnect.setVisibility(View.VISIBLE);
            disconnect.setText("返回连接");
            disconnect.setEnabled(true);
        }
    }

    void reviewCertificate(DesktopSession candidate, String host, long port, String fingerprint,
                           String previous, long flags, CompletableFuture<Integer> decision) {
        if (!owns(candidate) || decision.isDone()) {
            decision.complete(0);
            return;
        }
        String target = (host.indexOf(':') < 0 ? host : "[" + host + "]") + ":" + port;
        String details = "目标  " + target + "\n\nSHA-256 指纹\n" + fingerprint;
        if ((flags & LibFreeRDP.VERIFY_CERT_FLAG_MISMATCH) != 0) {
            details += "\n\n证书名称与连接目标不一致。";
        }
        certificateDecision = decision;
        if (previous == null) {
            showCertificateDialog("首次信任此证书",
                    details + "\n\n请与主机管理员核对指纹。", "信任并保存", decision, null);
        } else {
            String comparison = details + "\n\n原指纹\n" + previous;
            showCertificateDialog("证书已变化", comparison + "\n\n默认拒绝此连接。",
                    "重新验证", decision, () -> showCertificateDialog("确认替换已信任证书",
                            comparison + "\n\n请通过可信渠道核对新指纹后再替换。",
                            "替换并连接", decision, null));
        }
    }

    private void showCertificateDialog(String title, String message, String positive,
                                       CompletableFuture<Integer> decision, Runnable review) {
        if (decision.isDone()) {
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton("拒绝", (d, which) -> decision.complete(0))
                .setPositiveButton(positive, (d, which) -> {
                    if (review == null) {
                        decision.complete(1);
                    } else {
                        certificateDialog = null;
                        review.run();
                    }
                }).create();
        certificateDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (certificateDialog == dialog) {
                certificateDialog = null;
                certificateDecision = null;
                decision.complete(0);
            }
        });
        dialog.show();
    }

    private void showDiagnostics() {
        DesktopSession diagnostic = session == null ? lastSession : session;
        String report = diagnostic == null
                ? "Android Low Latency RDP " + appVersion + "\n已加载 FreeRDP  " + LibFreeRDP.getVersion()
                    + "\n构建能力  OpenH264 软件 H.264\n阶段  尚未连接"
                : diagnostic.diagnostic(appVersion);
        new AlertDialog.Builder(this).setTitle("诊断").setMessage(report)
                .setNeutralButton("复制脱敏诊断", (dialog, which) -> copyToPhone("RDP diagnostics", report))
                .setPositiveButton("关闭", null).show();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (session != null && session.isShowingDesktop() && event.getKeyCode() != KeyEvent.KEYCODE_BACK
                && input.onAndroidKeyEvent(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if (pendingProfile != null) {
            showProfiles();
        } else if (session == null) {
            super.onBackPressed();
        } else if (session.isFinished()) {
            showProfiles();
        } else if (!input.handleKeyboardBack()) {
            session.cancel();
        }
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        if (session == null && pendingProfile == null) {
            showProfiles();
        }
    }

    @Override protected void onStop() {
        foreground = false;
        readingPassword = false;
        credentialRequest++;
        if (editorDialog != null) {
            editorDialog.dismiss();
        }
        if (passwordDialog != null) {
            passwordDialog.dismiss();
        }
        if (pendingProfile != null) {
            showProfiles();
        } else if (session != null && !session.isFinished()) {
            session.cancel();
        }
        super.onStop();
    }
}
