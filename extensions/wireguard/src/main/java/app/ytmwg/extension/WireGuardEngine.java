package app.ytmwg.extension;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages the embedded userspace WireGuard proxy process (libwgproxy.so).
 * Runs entirely in user space without Android VpnService.
 */
public final class WireGuardEngine {
    private static final String BINARY_NAME = "libwgproxy.so";
    private static final String CONF_END_SENTINEL = "---END-CONF---";
    private static final long START_TIMEOUT_MS = 8000L;

    private static final Object LOCK = new Object();
    private static final NetworkRoamingMonitor ROAMING_MONITOR = new NetworkRoamingMonitor();

    private static volatile Context appContext;
    private static Process process;
    private static OutputStream processStdin;
    private static volatile int activePort = -1;
    private static volatile String activeAuthBasicB64;
    private static volatile String activeConfigKey;
    private static volatile String lastError = "";
    private static volatile boolean epermHintLogged = false;

    private WireGuardEngine() {
    }

    public static void setContext(Context context) {
        if (context != null) {
            appContext = context.getApplicationContext();
        }
    }

    public static Context getContext() {
        return appContext;
    }

    public static boolean isRunning() {
        synchronized (LOCK) {
            return process != null && isAliveCompat(process) && activePort > 0;
        }
    }

    public static int getPort() {
        return isRunning() ? activePort : -1;
    }

    public static String getProxyAuthorizationHeader() {
        String b64 = activeAuthBasicB64;
        return (b64 == null || b64.isEmpty()) ? null : ("Basic " + b64);
    }

    public static String getLastError() {
        return lastError;
    }

    public static String getLogs() {
        return WireGuardLogger.getLogs();
    }

    public static void clearLogs() {
        WireGuardLogger.clear();
        epermHintLogged = false;
    }

    public static void logExternal(String msg) {
        WireGuardLogger.append(msg);
    }

    /**
     * Starts the local WireGuard proxy if not already running for the current config.
     *
     * @return Bound localhost port (1..65535), or -1 on failure.
     */
    public static int ensureStarted(Context context) {
        if (context != null) {
            setContext(context);
        }
        Context ctx = appContext;
        if (ctx == null) {
            lastError = "Application context not initialized";
            return -1;
        }
        if (!WireGuardConfig.isEnabled(ctx)) {
            stop();
            return -1;
        }

        String conf = WireGuardConfig.getConfigText(ctx);
        boolean verbose = WireGuardConfig.isVerboseLogging(ctx);
        String key = conf + "|v=" + verbose;

        synchronized (LOCK) {
            if (process != null && isAliveCompat(process) && activePort > 0 && key.equals(activeConfigKey)) {
                return activePort;
            }
            return startLocked(ctx, conf, verbose, key);
        }
    }

    /**
     * Force-restarts the WireGuard proxy with the currently saved configuration.
     */
    public static int restart(Context context) {
        if (context != null) {
            setContext(context);
        }
        Context ctx = appContext;
        if (ctx == null) {
            lastError = "Application context not initialized";
            return -1;
        }
        synchronized (LOCK) {
            stopLocked();
            if (!WireGuardConfig.isEnabled(ctx)) {
                return -1;
            }
            String conf = WireGuardConfig.getConfigText(ctx);
            boolean verbose = WireGuardConfig.isVerboseLogging(ctx);
            return startLocked(ctx, conf, verbose, conf + "|v=" + verbose);
        }
    }

    public static void stop() {
        synchronized (LOCK) {
            stopLocked();
        }
    }

    private static void stopLocked() {
        ROAMING_MONITOR.unregister(appContext);
        activePort = -1;
        activeAuthBasicB64 = null;
        activeConfigKey = null;
        if (processStdin != null) {
            try {
                processStdin.write("STOP\n".getBytes(StandardCharsets.UTF_8));
                processStdin.flush();
            } catch (Throwable ignored) {
            }
            try {
                processStdin.close();
            } catch (Throwable ignored) {
            }
            processStdin = null;
        }
        if (process != null) {
            try {
                if (!process.waitFor(1000, TimeUnit.MILLISECONDS)) {
                    process.destroy();
                    if (!process.waitFor(1000, TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly();
                    }
                }
            } catch (Throwable t) {
                try {
                    process.destroyForcibly();
                } catch (Throwable ignored) {
                }
            } finally {
                process = null;
            }
            WireGuardLogger.append("[engine] WireGuard proxy stopped");
        }
    }

    /**
     * Triggers an immediate in-place UDP socket rebind and endpoint hostname re-resolution
     * inside the running libwgproxy.so process without restarting the app or local proxy port.
     */
    public static void rebind(String reason) {
        synchronized (LOCK) {
            if (process == null || !isAliveCompat(process) || processStdin == null || activePort <= 0) {
                return;
            }
            Context ctx = appContext;
            String dns = NetworkRoamingMonitor.collectAndroidDnsServers(ctx);
            String cmd = dns.isEmpty() ? "REBIND\n" : ("REBIND " + dns + "\n");
            try {
                WireGuardLogger.append("[engine] Network changed (" + reason + ") -> rebinding WireGuard UDP socket");
                processStdin.write(cmd.getBytes(StandardCharsets.UTF_8));
                processStdin.flush();
            } catch (Throwable ex) {
                WireGuardLogger.append("[engine] Failed to send REBIND command: " + ex.getMessage());
            }
        }
    }

    private static int startLocked(Context ctx, String conf, boolean verbose, String configKey) {
        stopLocked();
        lastError = "";
        epermHintLogged = false;

        WireGuardConfig.ValidationResult validation = WireGuardConfig.validate(conf);
        if (!validation.valid) {
            lastError = validation.error;
            WireGuardLogger.append("[engine] Config validation failed: " + validation.error);
            return -1;
        }

        File binary = resolveBinary(ctx);
        if (binary == null || !binary.exists()) {
            lastError = "libwgproxy.so를 찾을 수 없습니다 (nativeLibraryDir="
                    + ctx.getApplicationInfo().nativeLibraryDir + ")";
            WireGuardLogger.append("[engine] " + lastError);
            return -1;
        }

        String authB64 = generateBasicAuthBase64();
        List<String> cmd = new ArrayList<>();
        cmd.add(binary.getAbsolutePath());
        cmd.add("-listen");
        cmd.add("127.0.0.1:0");

        String bootstrapDns = NetworkRoamingMonitor.collectAndroidDnsServers(ctx);
        if (!bootstrapDns.isEmpty()) {
            cmd.add("-bootstrap-dns");
            cmd.add(bootstrapDns);
        }
        if (verbose) {
            cmd.add("-verbose");
        }

        WireGuardLogger.append("[engine] Starting " + binary.getName() + " (endpoint=" + validation.endpoint + ")");

        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().put("WG_PROXY_AUTH", authB64);
            TimeZone tz = TimeZone.getDefault();
            int tzOffsetSec = tz.getOffset(System.currentTimeMillis()) / 1000;
            pb.environment().put("WG_TZ_OFFSET_SEC", String.valueOf(tzOffsetSec));
            pb.environment().put("WG_TZ_NAME", tz.getID());
            pb.redirectErrorStream(false);
            Process proc = pb.start();
            process = proc;

            // Write WireGuard .conf followed by sentinel and keep stdin open as live control pipe
            // (REBIND / STOP commands, plus automatic child exit if parent process dies).
            OutputStream stdin = proc.getOutputStream();
            processStdin = stdin;
            String payload = conf + "\n" + CONF_END_SENTINEL + "\n";
            stdin.write(payload.getBytes(StandardCharsets.UTF_8));
            stdin.flush();

            CountDownLatch readyLatch = new CountDownLatch(1);
            AtomicInteger boundPort = new AtomicInteger(-1);
            AtomicReference<String> stderrFirstError = new AtomicReference<>("");

            // Stderr reader thread
            Thread errThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        WireGuardLogger.append("[wg] " + line);
                        if (stderrFirstError.get().isEmpty() && !line.trim().isEmpty()) {
                            stderrFirstError.set(line.trim());
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    readyLatch.countDown();
                }
            }, "ytmwg-stderr");
            errThread.setDaemon(true);
            errThread.start();

            // Stdout reader thread waiting for "READY 127.0.0.1:<port>"
            Thread outThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("READY ")) {
                            String addr = line.substring("READY ".length()).trim();
                            int colon = addr.lastIndexOf(':');
                            if (colon > 0) {
                                int p = Integer.parseInt(addr.substring(colon + 1));
                                boundPort.set(p);
                                WireGuardLogger.append("[engine] Ready on " + addr);
                                readyLatch.countDown();
                            }
                        } else {
                            WireGuardLogger.append("[out] " + line);
                            if (!epermHintLogged && line.contains("operation not permitted")) {
                                epermHintLogged = true;
                                WireGuardLogger.append("[engine] ⚠ Android 백그라운드 네트워크 차단(EPERM) 감지 — 앱 정보 > 배터리 > '제한 없음' 및 백그라운드 데이터 허용을 확인하세요");
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    readyLatch.countDown();
                }
            }, "ytmwg-stdout");
            outThread.setDaemon(true);
            outThread.start();

            boolean signaled = readyLatch.await(START_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            int port = boundPort.get();
            if (!signaled || port <= 0 || !isAliveCompat(proc)) {
                String err = stderrFirstError.get();
                if (err == null || err.isEmpty()) {
                    err = "WireGuard 프록시 시작 시간 초과 (" + START_TIMEOUT_MS + "ms)";
                }
                lastError = err;
                WireGuardLogger.append("[engine] Startup failed: " + err);
                stopLocked();
                return -1;
            }

            activePort = port;
            activeAuthBasicB64 = authB64;
            activeConfigKey = configKey;
            ROAMING_MONITOR.register(ctx, WireGuardEngine::rebind);
            return port;
        } catch (Throwable ex) {
            lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            WireGuardLogger.append("[engine] Exception starting proxy: " + lastError);
            stopLocked();
            return -1;
        }
    }

    private static File resolveBinary(Context ctx) {
        String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
        if (nativeDir != null) {
            File f = new File(nativeDir, BINARY_NAME);
            if (f.exists()) {
                return f;
            }
        }
        return null;
    }

    private static String generateBasicAuthBase64() {
        byte[] rnd = new byte[18];
        new SecureRandom().nextBytes(rnd);
        String token = Base64.getEncoder().encodeToString(rnd);
        String userPass = "ytmwg:" + token;
        return Base64.getEncoder().encodeToString(userPass.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isAliveCompat(Process p) {
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException running) {
            return true;
        }
    }

    public static final class TestResult {
        public final boolean success;
        public final String summary;

        public TestResult(boolean success, String summary) {
            this.success = success;
            this.summary = summary;
        }
    }

    public static TestResult testConnection(Context context) {
        return WireGuardConnectionTester.testConnection(context);
    }
}
