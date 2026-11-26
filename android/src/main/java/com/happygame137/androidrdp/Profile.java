package com.happygame137.androidrdp;

import android.net.InetAddresses;
import android.util.Size;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.IDN;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class Profile {
    static final int AUTO = 0;
    private static final int MAX_EDGE = 2560;
    final String id;
    final String host;
    final int port;
    final String user;
    final String domain;
    final int width;
    final String savedPassword;
    final boolean shareClipboard;
    final boolean shareFiles;
    final String remoteApp;

    Profile(String id, String host, int port, String user, String domain, int width, String savedPassword,
            boolean shareClipboard, boolean shareFiles, String remoteApp) {
        this.id = id;
        this.host = host;
        this.port = port;
        this.user = user;
        this.domain = domain;
        this.width = width == AUTO || width == 1920 ? width : 1280;
        this.savedPassword = savedPassword;
        this.shareClipboard = shareClipboard;
        this.shareFiles = shareFiles;
        this.remoteApp = remoteApp;
    }

    static String normalizeRemoteApp(String value) {
        String alias = value.trim();
        if (alias.startsWith("||")) {
            alias = alias.substring(2).trim();
        }
        if (alias.isEmpty() || alias.length() > 256 || alias.chars().anyMatch(c ->
                Character.isISOControl(c) || ",|/\\:\"".indexOf(c) >= 0)) {
            throw new IllegalArgumentException("Invalid RemoteApp alias");
        }
        return "||" + alias;
    }

    boolean isRemoteApp() {
        return !remoteApp.isEmpty();
    }

    static String normalizeHost(String value) {
        String host = value.trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (InetAddresses.isNumericAddress(host)) {
            return host;
        }
        String ascii = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES);
        if (ascii.isEmpty() || ascii.length() > 253 || ascii.equals(".")) {
            throw new IllegalArgumentException("Invalid host");
        }
        return ascii.toLowerCase(Locale.ROOT);
    }

    String endpoint() {
        return (host.indexOf(':') < 0 ? host : "[" + host + "]") + ":" + port;
    }

    boolean isAdaptive() {
        return width == AUTO;
    }

    String resolutionLabel() {
        return isAdaptive() ? "自动适配" : sizeLabel(fixedSize());
    }

    Size desktopSize(int viewportWidth, int viewportHeight) {
        if (!isAdaptive()) {
            return fixedSize();
        }
        // Use physical pixels, with a limit on the largest edge for software decoding.
        double scale = Math.min(1.0, MAX_EDGE / (double) Math.max(viewportWidth, viewportHeight));
        return new Size(Math.max(200, (int) (viewportWidth * scale) & ~1),
                Math.max(200, (int) (viewportHeight * scale) & ~1));
    }

    private Size fixedSize() {
        return new Size(width, width == 1920 ? 1080 : 720);
    }

    static String sizeLabel(Size size) {
        return size.getWidth() + " × " + size.getHeight();
    }

    String credentialScope() {
        return String.join("\0", id, endpoint(), user, domain);
    }

    Profile withPassword(String encrypted) {
        return new Profile(id, host, port, user, domain, width, encrypted, shareClipboard, shareFiles, remoteApp);
    }

    String[] args(Size requested, String drive) {
        List<String> args = new ArrayList<>(Arrays.asList(
                "AndroidRDP", "/log-level:OFF", "/v:" + endpoint(), "/u:" + user,
                "/size:" + requested.getWidth() + "x" + requested.getHeight(), "/bpp:32", "/sec:nla", "/gdi:sw",
                "/network:lan", "/kbd:unicode:on", "/gfx:AVC420,RFX,progressive", "-multitransport",
                "-auto-reconnect", "-async-channels", "-async-update", shareClipboard ? "+clipboard" : "-clipboard",
                "-wallpaper", "-menu-anims", "+window-drag"));
        if (!domain.isEmpty()) {
            args.add("/d:" + domain);
        }
        if (isRemoteApp()) {
            args.add("/app:program:" + remoteApp);
        } else if (isAdaptive()) {
            args.add("/dynamic-resolution");
        }
        if (drive != null) {
            args.add("/drive:Phone," + drive);
        }
        return args.toArray(new String[0]);
    }

    String serialize() {
        try {
            return new JSONObject().put("host", host).put("port", port).put("user", user)
                    .put("domain", domain).put("width", width).put("savedPassword", savedPassword)
                    .put("shareClipboard", shareClipboard).put("shareFiles", shareFiles)
                    .put("remoteApp", remoteApp).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Profile deserialize(String id, String value) throws JSONException {
        JSONObject fields = new JSONObject(value);
        String remoteApp = fields.optString("remoteApp");
        if (!remoteApp.isEmpty()) {
            try {
                remoteApp = normalizeRemoteApp(remoteApp);
            } catch (IllegalArgumentException e) {
                throw new JSONException("Invalid saved RemoteApp alias");
            }
        }
        return new Profile(id, fields.getString("host"), fields.getInt("port"),
                fields.getString("user"), fields.optString("domain"), fields.optInt("width", 1280),
                fields.isNull("savedPassword") ? null : fields.getString("savedPassword"),
                fields.optBoolean("shareClipboard"), fields.optBoolean("shareFiles"), remoteApp);
    }
}
