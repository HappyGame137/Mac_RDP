package com.happygame137.androidrdp;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.freerdp.afreerdp.R;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class UpdateChannelTest {
    @Test public void ipv6AndLanFallbackServeSameRelease() throws Exception {
        assumeTrue("Requires access to both configured endpoints",
                "true".equals(InstrumentationRegistry.getArguments().getString("checkUpdateService")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String lan = context.getString(R.string.update_server_fallback);
        assumeTrue("Requires a configured fallback", AppUpdates.enabled(context) && !lan.isEmpty());
        AppUpdates.Release primary = new AppUpdates(context).check();
        assertNotNull(primary);
        assertEquals(context.getString(R.string.update_server_primary), primary.origin);

        // Reserve a local port without listening so the primary connection is refused.
        AppUpdates.Release fallback;
        try (Socket reserved = new Socket()) {
            reserved.bind(new InetSocketAddress(InetAddress.getByName("::1"), 0));
            fallback = new AppUpdates(context, "https://[::1]:" + reserved.getLocalPort(), lan).check();
        }
        assertNotNull(fallback);
        assertEquals(lan, fallback.origin);
        assertEquals(primary.code, fallback.code);
        assertEquals(primary.size, fallback.size);
        assertEquals(primary.sha256, fallback.sha256);

        // Exercise the APK path over IPv6 too, including its size and digest checks.
        long installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).getLongVersionCode();
        AtomicInteger progress = new AtomicInteger();
        AppUpdates ipv6Only = new AppUpdates(context, primary.origin, primary.origin);
        if (installed >= primary.code) {
            IOException rejected = org.junit.Assert.assertThrows(IOException.class,
                    () -> ipv6Only.download(primary, progress::set));
            assertEquals("安装包的应用或版本与更新信息不一致。", rejected.getMessage());
        } else {
            File verified = ipv6Only.download(primary, progress::set);
            try {
                assertEquals(primary.size, verified.length());
            } finally {
                verified.delete();
            }
        }
        assertEquals(100, progress.get());
    }
}
