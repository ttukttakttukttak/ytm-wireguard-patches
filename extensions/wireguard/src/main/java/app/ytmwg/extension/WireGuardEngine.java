package app.ytmwg.extension;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Manages the embedded userspace WireGuard proxy process (libwgproxy.so).
 * Runs entirely in user space without Android VpnService.
 */
public final class WireGuardEngine {
    private static final String TAG = "YtmWireGuard";
    private static final String BINARY_NAME = "libwgproxy.so";
    private static final String CONF_END_SENTINEL = "---END-CONF---";
    private static final int MAX_LOG_LINES = 300;
    private static final long START_TIMEOUT_MS = 8000L;
    private static final long REBIND_DEBOUNCE_MS = 500L;

    private static final Object LOCK = new Object();
    private static final Deque<String> LOG_RING = new ArrayDeque<>(MAX_LOG_LINES);
    private static final ScheduledExecutorService REBIND_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ytmwg-rebind");
                t.setDaemon(true);
                return t;
            });

    private static volatile Context appContext;
    private static Process process;
    private static OutputStream processStdin;
    private static ConnectivityManager.NetworkCallback networkCallback;
    private static ScheduledFuture<?> pendingRebindTask;
    private static volatile long lastNetworkHandle = -1L;
    private static volatile String lastLinkSignature;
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
        synchronized (LOG_RING) {
            StringBuilder sb = new StringBuilder();
            for (String line : LOG_RING) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    public static void clearLogs() {
        synchronized (LOG_RING) {
            LOG_RING.clear();
        }
        epermHintLogged = false;
    }

    public static void logExternal(String msg) {
        appendLog(msg);
    }

    private static void appendLog(String msg) {
        Log.i(TAG, msg);
        synchronized (LOG_RING) {
            if (LOG_RING.size() >= MAX_LOG_LINES) {
                LOG_RING.removeFirst();
            }
            LOG_RING.addLast(msg);
        }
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
        unregisterNetworkCallbackLocked();
        if (pendingRebindTask != null) {
            pendingRebindTask.cancel(false);
            pendingRebindTask = null;
        }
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
            appendLog("[engine] WireGuard proxy stopped");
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
            String dns = ctx != null ? collectAndroidDnsServers(ctx) : "";
            String cmd = dns.isEmpty() ? "REBIND\n" : ("REBIND " + dns + "\n");
            try {
                appendLog("[engine] Network changed (" + reason + ") -> rebinding WireGuard UDP socket");
                processStdin.write(cmd.getBytes(StandardCharsets.UTF_8));
                processStdin.flush();
            } catch (Throwable ex) {
                appendLog("[engine] Failed to send REBIND command: " + ex.getMessage());
            }
        }
    }

    private static void scheduleRebind(String reason) {
        synchronized (LOCK) {
            if (process == null || !isAliveCompat(process) || activePort <= 0) {
                return;
            }
            if (pendingRebindTask != null) {
                pendingRebindTask.cancel(false);
            }
            pendingRebindTask = REBIND_SCHEDULER.schedule(
                    () -> rebind(reason),
                    REBIND_DEBOUNCE_MS,
                    TimeUnit.MILLISECONDS
            );
        }
    }

    private static void registerNetworkCallbackLocked(Context ctx) {
        unregisterNetworkCallbackLocked();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            Network current = cm.getActiveNetwork();
            lastNetworkHandle = current != null ? current.getNetworkHandle() : -1L;
            lastLinkSignature = current != null ? buildLinkSignature(cm.getLinkProperties(current)) : null;

            ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    long handle = network.getNetworkHandle();
                    long prev = lastNetworkHandle;
                    lastNetworkHandle = handle;
                    if (prev != -1L && prev != handle) {
                        scheduleRebind("default network switched");
                    }
                }

                @Override
                public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                    String sig = buildLinkSignature(lp);
                    String prev = lastLinkSignature;
                    lastLinkSignature = sig;
                    if (prev != null && !prev.equals(sig)) {
                        String iface = (lp != null && lp.getInterfaceName() != null) ? lp.getInterfaceName() : "link";
                        scheduleRebind("link/IP changed: " + iface);
                    }
                }

                @Override
                public void onLost(Network network) {
                    if (network.getNetworkHandle() == lastNetworkHandle) {
                        lastNetworkHandle = -2L;
                    }
                }
            };
            cm.registerDefaultNetworkCallback(cb);
            networkCallback = cb;
            appendLog("[engine] Auto-rebind network monitor active");
        } catch (Throwable ex) {
            appendLog("[engine] NetworkCallback unavailable: " + ex.getMessage());
        }
    }

    private static void unregisterNetworkCallbackLocked() {
        ConnectivityManager.NetworkCallback cb = networkCallback;
        networkCallback = null;
        lastNetworkHandle = -1L;
        lastLinkSignature = null;
        if (cb != null && appContext != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    cm.unregisterNetworkCallback(cb);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String buildLinkSignature(LinkProperties lp) {
        if (lp == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (lp.getInterfaceName() != null) {
            sb.append(lp.getInterfaceName());
        }
        sb.append('|');
        List<LinkAddress> addrs = lp.getLinkAddresses();
        if (addrs != null) {
            for (LinkAddress la : addrs) {
                InetAddress addr = la.getAddress();
                if (addr != null && !addr.isLinkLocalAddress() && !addr.isLoopbackAddress()) {
                    sb.append(addr.getHostAddress()).append(',');
                }
            }
        }
        return sb.toString();
    }

    private static int startLocked(Context ctx, String conf, boolean verbose, String configKey) {
        stopLocked();
        lastError = "";
        epermHintLogged = false;

        WireGuardConfig.ValidationResult validation = WireGuardConfig.validate(conf);
        if (!validation.valid) {
            lastError = validation.error;
            appendLog("[engine] Config validation failed: " + validation.error);
            return -1;
        }

        File binary = resolveBinary(ctx);
        if (binary == null || !binary.exists()) {
            lastError = "libwgproxy.so를 찾을 수 없습니다 (nativeLibraryDir="
                    + ctx.getApplicationInfo().nativeLibraryDir + ")";
            appendLog("[engine] " + lastError);
            return -1;
        }

        String authB64 = generateBasicAuthBase64();
        List<String> cmd = new ArrayList<>();
        cmd.add(binary.getAbsolutePath());
        cmd.add("-listen");
        cmd.add("127.0.0.1:0");

        String bootstrapDns = collectAndroidDnsServers(ctx);
        if (!bootstrapDns.isEmpty()) {
            cmd.add("-bootstrap-dns");
            cmd.add(bootstrapDns);
        }
        if (verbose) {
            cmd.add("-verbose");
        }

        appendLog("[engine] Starting " + binary.getName() + " (endpoint=" + validation.endpoint + ")");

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
                        appendLog("[wg] " + line);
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
                                appendLog("[engine] Ready on " + addr);
                                readyLatch.countDown();
                            }
                        } else {
                            appendLog("[out] " + line);
                            if (!epermHintLogged && line.contains("operation not permitted")) {
                                epermHintLogged = true;
                                appendLog("[engine] ⚠ Android 백그라운드 네트워크 차단(EPERM) 감지 — 앱 정보 > 배터리 > '제한 없음' 및 백그라운드 데이터 허용을 확인하세요");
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
                appendLog("[engine] Startup failed: " + err);
                stopLocked();
                return -1;
            }

            activePort = port;
            activeAuthBasicB64 = authB64;
            activeConfigKey = configKey;
            registerNetworkCallbackLocked(ctx);
            return port;
        } catch (Throwable ex) {
            lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            appendLog("[engine] Exception starting proxy: " + lastError);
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

    private static String collectAndroidDnsServers(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return "";
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return "";
            }
            LinkProperties lp = cm.getLinkProperties(active);
            if (lp == null) {
                return "";
            }
            List<InetAddress> servers = lp.getDnsServers();
            if (servers == null || servers.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (InetAddress addr : servers) {
                String host = addr.getHostAddress();
                if (host != null && !host.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(host);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String generateBasicAuthBase64() {
        byte[] rnd = new byte[18];
        new SecureRandom().nextBytes(rnd);
        String token = Base64.encodeToString(rnd, Base64.NO_WRAP);
        String userPass = "ytmwg:" + token;
        return Base64.encodeToString(userPass.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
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

    /**
     * Tests the live WireGuard tunnel against BOTH Google/YouTube IP ranges
     * (redirector.googlevideo.com & music.youtube.com — useful for OPNsense Google-only PBR)
     * and a general non-Google IP endpoint (ipwho.is / ipify).
     */
    public static TestResult testConnection(Context context) {
        long startNs = System.nanoTime();
        int port = ensureStarted(context);
        if (port <= 0) {
            return new TestResult(false, "프록시 시작 실패: " + lastError);
        }

        String authHeader = getProxyAuthorizationHeader();
        boolean anyOk = false;

        // 1. YouTube CDN endpoint (Google AS15169 IP range): returns "<client_ip> => <cdn_node> (...)"
        String ytIp = null;
        String ytCdn = null;
        String ytCdnErr = null;
        try {
            String mapping = httpsGetViaConnectProxy(
                    "redirector.googlevideo.com", "/report_mapping", port, authHeader, 32 * 1024);
            String firstLine = firstNonEmptyLine(mapping);
            if (!firstLine.isEmpty()) {
                int arrow = firstLine.indexOf("=>");
                if (arrow > 0) {
                    ytIp = firstLine.substring(0, arrow).trim();
                    ytCdn = firstLine.substring(arrow + 2).trim();
                } else {
                    ytIp = firstLine;
                }
                anyOk = true;
            }
        } catch (Throwable ex) {
            ytCdnErr = ex.getMessage();
            appendLog("[test] redirector.googlevideo.com failed: " + ytCdnErr);
        }

        // 2. YouTube Music homepage (Google AS15169): extracts detected Geo-Location country code (GL)
        String ytmGl = null;
        String ytmErr = null;
        try {
            String html = httpsGetViaConnectProxy(
                    "music.youtube.com", "/", port, authHeader, 192 * 1024);
            ytmGl = extractJsonStringField(html, "INNERTUBE_CONTEXT_GL");
            if (ytmGl == null) {
                ytmGl = extractJsonStringField(html, "GL");
            }
            if (ytmGl != null) {
                anyOk = true;
            }
        } catch (Throwable ex) {
            ytmErr = ex.getMessage();
            appendLog("[test] music.youtube.com failed: " + ytmErr);
        }

        // 3. General non-Google IP endpoint (helps verify OPNsense split routing)
        String generalInfo = null;
        try {
            String body = httpsGetViaConnectProxy("ipwho.is", "/", port, authHeader, 64 * 1024);
            JSONObject json = new JSONObject(body);
            String ip = json.optString("ip", "?");
            String country = json.optString("country", "");
            String countryCode = json.optString("country_code", "");
            String city = json.optString("city", "");
            StringBuilder g = new StringBuilder(ip);
            if (!countryCode.isEmpty() || !country.isEmpty()) {
                g.append(" (");
                if (!country.isEmpty()) {
                    g.append(country);
                    if (!countryCode.isEmpty()) {
                        g.append(" · ").append(countryCode);
                    }
                } else {
                    g.append(countryCode);
                }
                if (!city.isEmpty()) {
                    g.append(" · ").append(city);
                }
                g.append(')');
            }
            generalInfo = g.toString();
            anyOk = true;
        } catch (Throwable primaryEx) {
            appendLog("[test] ipwho.is failed (" + primaryEx.getMessage() + "), trying api.ipify.org");
            try {
                String body = httpsGetViaConnectProxy(
                        "api.ipify.org", "/?format=json", port, authHeader, 16 * 1024);
                JSONObject json = new JSONObject(body);
                generalInfo = json.optString("ip", body.trim());
                anyOk = true;
            } catch (Throwable ignored) {
            }
        }

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        if (!anyOk) {
            String detail = ytCdnErr != null ? ytCdnErr : (ytmErr != null ? ytmErr : "응답 없음");
            return new TestResult(false, "터널 통신 실패 (" + elapsedMs + "ms): " + detail
                    + "\n(Endpoint, PrivateKey/PublicKey, 네트워크 상태를 확인하세요)");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("연결 테스트 완료 (").append(elapsedMs).append("ms)\n\n");
        sb.append("[YouTube / Google 대역]\n");
        if (ytIp != null) {
            sb.append("• YouTube 접속 IP: ").append(ytIp).append('\n');
            if (ytCdn != null && !ytCdn.isEmpty()) {
                sb.append("• YouTube CDN: ").append(ytCdn).append('\n');
            }
        } else {
            sb.append("• YouTube 접속 IP: 조회 실패").append(ytCdnErr != null ? " (" + ytCdnErr + ")" : "").append('\n');
        }
        sb.append("• YouTube Music 국가(GL): ").append(ytmGl != null ? ytmGl : "감지 안 됨");

        if (generalInfo != null) {
            sb.append("\n\n[일반 인터넷 대역 (비-구글)]\n");
            sb.append("• 일반 외부 IP: ").append(generalInfo);
        }
        return new TestResult(true, sb.toString());
    }

    private static String firstNonEmptyLine(String s) {
        if (s == null) {
            return "";
        }
        for (String line : s.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return "";
    }

    private static String extractJsonStringField(String text, String key) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String needle = "\"" + key + "\":\"";
        int idx = text.indexOf(needle);
        if (idx < 0) {
            return null;
        }
        int start = idx + needle.length();
        int end = text.indexOf('"', start);
        if (end <= start || end - start > 16) {
            return null;
        }
        return text.substring(start, end);
    }

    /**
     * Performs a direct HTTP CONNECT + TLS GET over our localhost proxy, bypassing Android
     * HttpURLConnection's default stripping of Basic Proxy-Authorization headers on CONNECT.
     */
    private static String httpsGetViaConnectProxy(
            String host,
            String path,
            int proxyPort,
            String proxyAuthHeader,
            int maxBodyBytes
    ) throws IOException {
        try (Socket raw = new Socket()) {
            raw.connect(new InetSocketAddress("127.0.0.1", proxyPort), 5000);
            raw.setSoTimeout(12000);

            StringBuilder connectReq = new StringBuilder();
            connectReq.append("CONNECT ").append(host).append(":443 HTTP/1.1\r\n");
            connectReq.append("Host: ").append(host).append(":443\r\n");
            if (proxyAuthHeader != null) {
                connectReq.append("Proxy-Authorization: ").append(proxyAuthHeader).append("\r\n");
            }
            connectReq.append("\r\n");

            OutputStream rawOut = raw.getOutputStream();
            rawOut.write(connectReq.toString().getBytes(StandardCharsets.US_ASCII));
            rawOut.flush();

            String statusLine = readHeaderBlockStatus(raw.getInputStream());
            if (statusLine == null || !statusLine.contains(" 200")) {
                throw new IOException("CONNECT rejected: " + statusLine);
            }

            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket ssl = (SSLSocket) factory.createSocket(raw, host, 443, true)) {
                ssl.setSoTimeout(12000);
                ssl.startHandshake();

                String httpReq = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + host + "\r\n"
                        + "User-Agent: Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36\r\n"
                        + "Accept-Encoding: identity\r\n"
                        + "Accept-Language: en-US,en;q=0.9\r\n"
                        + "Connection: close\r\n\r\n";
                OutputStream sslOut = ssl.getOutputStream();
                sslOut.write(httpReq.getBytes(StandardCharsets.US_ASCII));
                sslOut.flush();

                byte[] allBytes = readUpTo(ssl.getInputStream(), maxBodyBytes);
                String resp = new String(allBytes, StandardCharsets.UTF_8);
                int sep = resp.indexOf("\r\n\r\n");
                if (sep < 0) {
                    throw new IOException("Malformed HTTP response");
                }
                String headers = resp.substring(0, sep);
                String body = resp.substring(sep + 4).trim();
                if (headers.toLowerCase().contains("transfer-encoding: chunked")) {
                    body = decodeChunked(body);
                }
                return body;
            }
        }
    }

    private static String readHeaderBlockStatus(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            sb.append((char) b);
            int len = sb.length();
            if (len >= 4
                    && sb.charAt(len - 4) == '\r'
                    && sb.charAt(len - 3) == '\n'
                    && sb.charAt(len - 2) == '\r'
                    && sb.charAt(len - 1) == '\n') {
                break;
            }
            if (len > 16384) {
                throw new IOException("Proxy response headers too large");
            }
        }
        String all = sb.toString();
        int crlf = all.indexOf("\r\n");
        return crlf > 0 ? all.substring(0, crlf) : all;
    }

    private static byte[] readUpTo(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            int toWrite = Math.min(n, maxBytes - out.size());
            if (toWrite > 0) {
                out.write(buf, 0, toWrite);
            }
            if (out.size() >= maxBytes) {
                break;
            }
        }
        return out.toByteArray();
    }

    private static String decodeChunked(String raw) {
        StringBuilder out = new StringBuilder();
        int idx = 0;
        while (idx < raw.length()) {
            int crlf = raw.indexOf("\r\n", idx);
            if (crlf < 0) {
                break;
            }
            String lenHex = raw.substring(idx, crlf).trim();
            int semi = lenHex.indexOf(';');
            if (semi >= 0) {
                lenHex = lenHex.substring(0, semi).trim();
            }
            int chunkLen;
            try {
                chunkLen = Integer.parseInt(lenHex, 16);
            } catch (NumberFormatException e) {
                break;
            }
            if (chunkLen <= 0) {
                break;
            }
            int dataStart = crlf + 2;
            int dataEnd = Math.min(dataStart + chunkLen, raw.length());
            out.append(raw, dataStart, dataEnd);
            idx = dataEnd + 2;
        }
        return out.length() > 0 ? out.toString() : raw;
    }
}
