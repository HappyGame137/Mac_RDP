package com.happygame137.androidrdp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Base64;
import android.util.Size;

import com.freerdp.freerdpcore.application.GlobalApp;
import com.freerdp.freerdpcore.application.SessionState;
import com.freerdp.freerdpcore.domain.BookmarkBase;
import com.freerdp.freerdpcore.presentation.RailWindowManager;
import com.freerdp.freerdpcore.services.LibFreeRDP;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

final class DesktopSession implements GlobalApp.SessionEventListener, LibFreeRDP.UIEventListener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService NATIVE = Executors.newSingleThreadExecutor();
    private static final long RAIL_START_TIMEOUT_MS = 30_000;
    // Owned by the main thread. A second activity also waits for cleanup.
    private static DesktopSession active;
    // Owned by the native command executor.
    private static boolean trustStoreInitialized;

    final Profile profile;
    private final Size initialSize;
    private final MainActivity ui;
    private final Context app;
    private final long started = SystemClock.elapsedRealtime();
    private final AtomicBoolean framePosted = new AtomicBoolean();
    private final Runnable railTimeout = this::onRailTimeout;
    // Windows created after this session's execute request, keyed by ID with their owner IDs.
    private final HashMap<Long, Long> launchedWindows = new HashMap<>();
    private final HashSet<Long> ignoredWindows = new HashSet<>();
    private volatile SessionState state;
    private volatile Bitmap bitmap;
    private volatile boolean cancelled;
    private volatile boolean ending;
    private volatile String certificateFailure;

    // Diagnostics are updated on the main thread and contain no endpoint or credentials.
    private String stage = "正在连接";
    private String error = "—";
    private String graphics = "未知";
    private String decoder = "未知";
    private String observed = "未知";
    private Size requestedSize;
    private Size sentSize;
    private boolean displayControlReady;
    private int actualWidth;
    private int actualHeight;
    private long firstFrame = -1;
    private boolean connected;
    private boolean finished;
    private boolean launchRequested;
    private boolean launchAccepted;
    private long drawnAppWindow;
    private String railFailure;
    private String railError;

    private DesktopSession(MainActivity ui, Profile profile, Size size) {
        this.ui = ui;
        this.app = ui.getApplicationContext();
        this.profile = profile;
        this.initialSize = size;
        this.requestedSize = size;
    }

    static DesktopSession start(MainActivity ui, Profile profile, Size size, byte[] password) {
        if (active != null) {
            Arrays.fill(password, (byte) 0);
            return null;
        }
        DesktopSession session = new DesktopSession(ui, profile, size);
        active = session;
        NATIVE.execute(() -> session.connect(password));
        return session;
    }

    private void connect(byte[] password) {
        try {
            if (cancelled) {
                MAIN.post(() -> finish("CANCELLED"));
                return;
            }
            initializeTrustStore(app);
            state = GlobalApp.createSession(new BookmarkBase(), app);
            long handle = state.getInstance();
            if (handle == 0) {
                MAIN.post(() -> finish("CLIENT_INIT_FAILED"));
                return;
            }
            state.setUIEventListener(this);
            GlobalApp.registerSessionListener(handle, this);
            String drive = profile.shareFiles ? LocalDocuments.directory(app).getAbsolutePath() : null;
            if (!LibFreeRDP.configureDesktop(handle, profile.args(initialSize, drive), password)) {
                MAIN.post(() -> finish("CLIENT_CONFIGURATION_FAILED"));
                return;
            }
            if (cancelled || !LibFreeRDP.connect(handle)) {
                MAIN.post(() -> finish(cancelled ? "CANCELLED" : "CLIENT_START_FAILED"));
            }
        } catch (ErrnoException | GeneralSecurityException | IOException | RuntimeException e) {
            MAIN.post(() -> finish("CLIENT_CONFIGURATION_FAILED"));
        } finally {
            Arrays.fill(password, (byte) 0);
        }
    }

    private static void initializeTrustStore(Context app)
            throws ErrnoException, GeneralSecurityException, IOException {
        if (trustStoreInitialized) {
            return;
        }
        TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        Path directory = app.getFilesDir().toPath();
        Path bundle = directory.resolve("android-trust-anchors.pem");
        Path temporary = Files.createTempFile(directory, "android-trust-anchors-", ".tmp");
        try {
            int count = 0;
            try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.US_ASCII)) {
                for (TrustManager manager : factory.getTrustManagers()) {
                    if (manager instanceof X509TrustManager) {
                        for (X509Certificate cert : ((X509TrustManager) manager).getAcceptedIssuers()) {
                            writer.write("-----BEGIN CERTIFICATE-----\n");
                            writer.write(Base64.encodeToString(cert.getEncoded(), Base64.NO_WRAP));
                            writer.write("\n-----END CERTIFICATE-----\n");
                            count++;
                        }
                    }
                }
            }
            if (count == 0) {
                throw new GeneralSecurityException("No Android trust anchors");
            }
            Files.move(temporary, bundle, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        // Set OpenSSL's CA bundle once, before starting the first native session thread.
        Os.setenv("SSL_CERT_FILE", bundle.toString(), true);
        trustStoreInitialized = true;
    }

    void cancel() {
        if (ending || cancelled) {
            return;
        }
        cancelled = true;
        MAIN.removeCallbacks(railTimeout);
        setStage("正在断开");
        ui.disarm(this);
        NATIVE.execute(() -> {
            if (state != null && state.getInstance() != 0) {
                LibFreeRDP.cancelConnection(state.getInstance());
            }
        });
    }

    private void finish(String fallback) {
        if (ending) {
            return;
        }
        ending = true;
        MAIN.removeCallbacks(railTimeout);
        ui.disarm(this);
        NATIVE.execute(() -> {
            String result = fallback;
            if (state != null) {
                long handle = state.getInstance();
                if (handle != 0) {
                    LibFreeRDP.awaitSessionThread(handle);
                    if (result == null) {
                        result = LibFreeRDP.lastErrorName(handle);
                    }
                    GlobalApp.unregisterSessionListener(handle);
                }
                GlobalApp.freeSession(handle);
                state = null;
            }
            bitmap = null;
            String terminalError = result;
            MAIN.post(() -> {
                active = null;
                finished = true;
                error = railError != null ? railError : terminalError == null ? "未知" : terminalError;
                if (railFailure != null) {
                    setStage(railFailure);
                } else if (cancelled) {
                    setStage(connected ? "已断开" : "已取消连接");
                } else if (certificateFailure != null) {
                    setStage(certificateFailure);
                } else if (isAuthenticationError(error)) {
                    setStage("认证失败");
                } else if (connected) {
                    setStage("已断开");
                } else if ("ERRCONNECT_TLS_CONNECT_FAILED".equals(error)) {
                    setStage("TLS 或证书握手失败");
                } else {
                    setStage("连接失败");
                }
                ui.sessionFinished(this);
            });
        });
    }

    private static boolean isAuthenticationError(String code) {
        return code.contains("AUTHENTICATION") || code.contains("PASSWORD")
                || code.contains("LOGON") || code.contains("CREDENTIAL")
                || code.contains("ACCOUNT") || code.contains("ACCESS_DENIED")
                || code.contains("CLIENT_REVOKED") || code.contains("NTLM_BLOCKED");
    }

    private boolean acceptsCallbacks() {
        return !cancelled && !ending;
    }

    private void setStage(String stage) {
        this.stage = stage;
        ui.sessionStage(this, stage);
    }

    boolean isFinished() {
        return finished;
    }

    boolean authenticationFailed() {
        return !cancelled && isAuthenticationError(error);
    }

    void resizeDesktop(Size size) {
        requestedSize = size;
        sendDesktopSize();
    }

    private void sendDesktopSize() {
        Size size = requestedSize;
        if (!profile.isAdaptive() || !displayControlReady || !isShowingDesktop() || size.equals(sentSize)) {
            return;
        }
        // Keep a newer request even if it happens to match the bitmap while an earlier change is in flight.
        if (sentSize == null && size.getWidth() == actualWidth && size.getHeight() == actualHeight) {
            return;
        }
        sentSize = size;
        NATIVE.execute(() -> {
            if (acceptsCallbacks() && state != null) {
                LibFreeRDP.sendMonitorLayout(state.getInstance(), size.getWidth(), size.getHeight());
            }
        });
    }

    void sendClipboard(String text) {
        NATIVE.execute(() -> {
            if (acceptsCallbacks() && state != null) {
                LibFreeRDP.sendClipboardData(state.getInstance(), text);
            }
        });
    }

    boolean isShowingDesktop() {
        return firstFrame >= 0 && acceptsCallbacks();
    }

    String diagnostic(String appVersion) {
        String actual = actualWidth == 0 ? "未知" : actualWidth + " × " + actualHeight;
        String first = firstFrame < 0 ? "未知" : firstFrame + " ms";
        String build = LibFreeRDP.hasH264Support() ? "OpenH264 软件 H.264" : "无 H.264";
        return "Android Low Latency RDP " + appVersion
                + "\n已加载 FreeRDP  " + LibFreeRDP.getVersion()
                + "\n会话模式  " + (profile.isRemoteApp() ? "RemoteApp" : "完整桌面")
                + "\n阶段  " + stage + "\n错误码  " + error
                + "\n目标分辨率  " + Profile.sizeLabel(requestedSize) + "\n实际分辨率  " + actual
                + "\n动态调整  " + (profile.isRemoteApp() ? "本地缩放" : !profile.isAdaptive() ? "固定分辨率"
                    : displayControlReady ? "服务器已通告能力" : "未收到服务器能力")
                + "\n首次绘制  " + first + "\n构建能力  " + build
                + "\n传输  " + (connected ? "TCP / NLA" : "TCP / NLA（请求）")
                + "\n服务器确认  " + graphics + "\n已观测解码输出  " + observed
                + "\n实际解码器  " + decoder;
    }

    void onFrameDrawn() {
        if (firstFrame < 0 && acceptsCallbacks()) {
            MAIN.removeCallbacks(railTimeout);
            firstFrame = SystemClock.elapsedRealtime() - started;
            setStage(profile.isRemoteApp() ? "已显示应用窗口" : "已显示桌面");
            ui.enableInput(this, state.getInstance(), bitmap);
            if (!profile.isRemoteApp()) {
                sendDesktopSize();
            }
        }
    }

    @Override public void onConnectionSuccess() {
        connected = true;
        if (acceptsCallbacks() && firstFrame < 0) {
            setStage(profile.isRemoteApp() ? "等待远程应用" : "等待首帧");
            if (profile.isRemoteApp()) {
                MAIN.postDelayed(railTimeout, RAIL_START_TIMEOUT_MS);
            }
        }
    }

    @Override public void onConnectionFailure() {
        finish(null);
    }

    @Override public void onDisconnected() {
        finish(null);
    }

    @Override public void OnSettingsChanged(int width, int height, int bpp) {
        OnGraphicsResize(width, height, bpp);
    }

    @Override public void OnGraphicsResize(int width, int height, int bpp) {
        if (!acceptsCallbacks()) {
            return;
        }
        Bitmap next = Bitmap.createBitmap(width, height,
                bpp > 16 ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565);
        bitmap = next;
        MAIN.post(() -> {
            if (acceptsCallbacks()) {
                actualWidth = width;
                actualHeight = height;
                BitmapDrawable surface = new BitmapDrawable(ui.getResources(), next);
                surface.setFilterBitmap(true);
                state.setSurface(surface);
                ui.bindSurface(this, state, next);
            }
        });
    }

    @Override public void OnGraphicsUpdate(int x, int y, int width, int height) {
        Bitmap frame = bitmap;
        if (!acceptsCallbacks() || profile.isRemoteApp() || frame == null || width <= 0 || height <= 0) {
            return;
        }
        if (LibFreeRDP.updateGraphics(state.getInstance(), frame, x, y, width, height)
                && framePosted.compareAndSet(false, true)) {
            MAIN.post(() -> {
                framePosted.set(false);
                if (acceptsCallbacks()) {
                    ui.repaint(this);
                }
            });
        }
    }

    @Override public void OnGraphicsCapabilities(int version, int flags) {
        MAIN.post(() -> {
            if (acceptsCallbacks()) {
                graphics = String.format(Locale.ROOT, "RDPGFX 0x%08X（flags 0x%08X）", version, flags);
            }
        });
    }

    @Override public void OnAvc420Output(String backend) {
        MAIN.post(() -> {
            if (acceptsCallbacks()) {
                observed = "RDPGFX / AVC420";
                decoder = backend;
            }
        });
    }

    @Override public void OnDisplayControlReady(boolean ready) {
        MAIN.post(() -> {
            if (acceptsCallbacks()) {
                displayControlReady = ready;
                sentSize = null;
                sendDesktopSize();
            }
        });
    }

    private int verify(String host, long port, String fingerprint, String previous, long flags) {
        if (!acceptsCallbacks() || fingerprint == null || fingerprint.isEmpty()
                || (flags & (LibFreeRDP.VERIFY_CERT_FLAG_GATEWAY | LibFreeRDP.VERIFY_CERT_FLAG_REDIRECT
                             | LibFreeRDP.VERIFY_CERT_FLAG_FP_IS_PEM)) != 0) {
            certificateFailure = "证书验证失败";
            return 0;
        }
        CompletableFuture<Integer> decision = new CompletableFuture<>();
        MAIN.post(() -> {
            if (acceptsCallbacks()) {
                setStage(previous == null ? "等待证书确认" : "证书已变化");
                ui.reviewCertificate(this, host, port, fingerprint, previous, flags, decision);
            } else {
                decision.complete(0);
            }
        });
        int result = 0;
        try {
            result = decision.get(90, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            decision.complete(0);
        } catch (InterruptedException e) {
            decision.complete(0);
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            decision.complete(0);
        }
        if (result == 1 && acceptsCallbacks()) {
            MAIN.post(() -> {
                if (acceptsCallbacks()) {
                    setStage("正在连接");
                }
            });
            return 1;
        }
        certificateFailure = previous == null ? "证书已拒绝" : "证书变化，连接已拒绝";
        return 0;
    }

    @Override public int OnVerifiyCertificateEx(String host, long port, String commonName,
                                                 String subject, String issuer, String fingerprint,
                                                 long flags) {
        return verify(host, port, fingerprint, null, flags);
    }

    @Override public int OnVerifyChangedCertificateEx(String host, long port, String commonName,
                                                       String subject, String issuer, String fingerprint,
                                                       String oldSubject, String oldIssuer,
                                                       String oldFingerprint, long flags) {
        return verify(host, port, fingerprint, oldFingerprint == null ? "未知" : oldFingerprint, flags);
    }

    @Override public void OnPointerSet(int[] pixels, int width, int height, int hotX, int hotY) {
        MAIN.post(() -> {
            if (acceptsCallbacks()) {
                ui.setPointer(this, pixels, width, height, hotX, hotY);
            }
        });
    }

    @Override public void OnPointerSetNull() { OnPointerSet(null, 0, 0, 0, 0); }
    @Override public void OnPointerSetDefault() {
        MAIN.post(() -> {
            if (acceptsCallbacks()) {
                ui.setDefaultPointer(this);
            }
        });
    }

    @Override public boolean OnAuthenticate(StringBuilder user, StringBuilder domain, StringBuilder pass) { return false; }
    @Override public boolean OnGatewayAuthenticate(StringBuilder user, StringBuilder domain, StringBuilder pass) { return false; }
    @Override public boolean OnExperimentalFeature(int feature) {
        return profile.isRemoteApp() && feature == LibFreeRDP.EXPERIMENTAL_REMOTEAPP;
    }
    @Override public void OnReconnecting() {}
    @Override public void OnRemoteClipboardChanged(String data) {
        MAIN.post(() -> {
            if (data != null && profile.shareClipboard && isShowingDesktop()) {
                ui.receiveClipboard(this, data);
            }
        });
    }
    @Override public void OnRemoteClipboardImageChanged(byte[] data) {}
    private void onRailTimeout() {
        if (acceptsCallbacks() && firstFrame < 0) {
            failRail("未显示应用窗口，请核对发布别名和远程会话", "RAIL_WINDOW_TIMEOUT");
        }
    }

    private void failRail(String stage, String code) {
        railFailure = stage;
        railError = code;
        cancel();
    }

    private void withRail(Consumer<RailWindowManager> callback) {
        if (profile.isRemoteApp() && acceptsCallbacks()) {
            MAIN.post(() -> {
                RailWindowManager windows = ui.railWindows(this);
                if (acceptsCallbacks() && windows != null) {
                    callback.accept(windows);
                }
            });
        }
    }

    @Override public void OnRailLaunchRequested() {
        withRail(windows -> {
            launchRequested = true;
            setStage("正在启动远程应用");
        });
    }

    @Override public void OnRailExecuteResult(int result, int rawResult) {
        withRail(windows -> {
            if (result == 0 && launchRequested) {
                launchAccepted = true;
                if (firstFrame < 0) {
                    setStage("等待应用窗口");
                    onRailWindowDrawn(drawnAppWindow);
                }
            } else if (result == -1) {
                failRail("服务器未启用 RemoteApp", "RAIL_NOT_NEGOTIATED");
            } else if (result == -2) {
                failRail("无法发送远程应用启动请求", "RAIL_EXEC_SEND_FAILED");
            } else if (result != 0) {
                String message = result == 3 || result == 5 ? "应用别名不存在或未发布" : "服务器拒绝启动应用";
                failRail(message, String.format(Locale.ROOT, "RAIL_EXEC_%04X (%08X)", result, rawResult));
            }
        });
    }

    @Override public void OnRailWindowCreated(long id, long owner) {
        withRail(windows -> {
            if (launchRequested) {
                ignoredWindows.remove(id);
                launchedWindows.put(id, owner);
            } else {
                ignoredWindows.add(id);
            }
        });
    }

    void onRailWindowDrawn(long id) {
        RailWindowManager windows = ui.railWindows(this);
        Long owner = launchedWindows.get(id);
        if (firstFrame < 0 && acceptsCallbacks() && owner != null && owner == 0
                && windows != null && windows.isWindowVisible(id)) {
            drawnAppWindow = id;
            if (launchAccepted && bitmap != null) {
                onFrameDrawn();
            }
        }
    }

    @Override public void OnRailWindowUpdate(long id, int width, int height, int[] pixels) {
        withRail(windows -> {
            // The graphics channel can deliver pixels before the window order.
            // The window manager keeps such a bitmap hidden until it has a rectangle.
            if (launchRequested && !ignoredWindows.contains(id)) {
                windows.onWindowUpdate(id, width, height, pixels);
            }
        });
    }

    @Override public void OnRailWindowMove(long id, int x, int y, int w, int h) {
        withRail(windows -> {
            if (launchedWindows.containsKey(id)) {
                windows.onWindowMove(id, x, y, w, h);
            }
        });
    }

    @Override public void OnRailWindowHide(long id) {
        withRail(windows -> {
            if (launchedWindows.containsKey(id)) {
                windows.onWindowHide(id);
            }
        });
    }

    @Override public void OnRailWindowDestroy(long id) {
        withRail(windows -> {
            launchedWindows.remove(id);
            ignoredWindows.add(id);
            windows.onWindowDestroy(id);
            if (launchedWindows.isEmpty() && firstFrame >= 0) {
                setStage("应用窗口已关闭");
            }
        });
    }

    @Override public void OnRailSessionEnd() {
        withRail(windows -> {
            launchedWindows.clear();
            windows.clear();
            if (firstFrame >= 0) {
                cancel();
            }
        });
    }

    @Override public void OnRailMonitoredDesktop(long[] ids, long id) {
        withRail(windows -> windows.onMonitoredDesktop(ids, id));
    }
}
