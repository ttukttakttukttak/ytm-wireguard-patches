package app.ytmwg.extension;

import android.content.Context;
import android.util.Log;
import android.util.Pair;

import org.chromium.net.CronetEngine;
import org.chromium.net.Proxy;
import org.chromium.net.ProxyOptions;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bytecode hook entry points injected into YouTube Music.
 * Avoids touching any org.chromium.net.* classes during <clinit> so app startup
 * cannot fail if Cronet has not been initialized yet or when WireGuard is disabled.
 */
@SuppressWarnings("unused")
public final class WireGuardHook {
    private static final String TAG = "YtmWireGuard";
    private static final Executor WARMUP_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ytmwg-warmup");
        t.setDaemon(true);
        return t;
    });
    private static final ThreadLocal<Boolean> PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD = new ThreadLocal<>();
    private static final WeakHashMap<Object, Boolean> CONFIGURED_BUILDERS = new WeakHashMap<>();

    private WireGuardHook() {
    }

    /**
     * Injection point: Application.onCreate / MusicActivity.onCreate.
     * Accepts Object so ART bytecode verification succeeds regardless of the receiver class.
     */
    public static void initialize(Object candidate) {
        try {
            if (!(candidate instanceof Context)) {
                return;
            }
            Context raw = (Context) candidate;
            Context ctx = raw.getApplicationContext();
            if (ctx == null) {
                ctx = raw;
            }
            WireGuardEngine.setContext(ctx);
            MorpheRequesterBridge.install();
            if (WireGuardConfig.isEnabled(ctx)) {
                final Context appCtx = ctx;
                WARMUP_EXECUTOR.execute(() -> {
                    try {
                        WireGuardEngine.ensureStarted(appCtx);
                    } catch (Throwable t) {
                        Log.e(TAG, "Warmup start failed", t);
                    }
                });
            }
        } catch (Throwable ex) {
            Log.e(TAG, "initialize failure", ex);
        }
    }

    /**
     * Injection point: patched at build time to return true on YouTube Music 9.20+
     * where ProxyOptions.fromProxyList(List, int) is present.
     */
    @SuppressWarnings("SameReturnValue")
    static boolean useProxyListInt() {
        return false;
    }

    /**
     * Injection point: CronetEngine.Builder.buildExperimental() / CronetEngine.Builder.build().
     */
    public static void applyProxyOptions(CronetEngine.Builder builder) {
        try {
            MorpheRequesterBridge.install();
            PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD.remove();

            Context ctx = WireGuardEngine.getContext();
            if (ctx == null || !WireGuardConfig.isEnabled(ctx)) {
                return;
            }
            synchronized (CONFIGURED_BUILDERS) {
                if (Boolean.TRUE.equals(CONFIGURED_BUILDERS.get(builder))) {
                    PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD.set(true);
                    return;
                }
            }
            CronetProxyApplier.apply(builder, ctx);
            synchronized (CONFIGURED_BUILDERS) {
                CONFIGURED_BUILDERS.put(builder, Boolean.TRUE);
            }
            PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD.set(true);
        } catch (Throwable ex) {
            PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD.remove();
            Log.e(TAG, "Failed to apply WireGuard proxy options to CronetEngine.Builder", ex);
        }
    }

    /**
     * Injection point: return of CronetEngine.Builder.buildExperimental() / build().
     * Registers the built CronetEngine with Morphe's CronetTransport so SpoofVideoStreams
     * and other Morphe extension HTTP requests exit through the exact same WireGuard IP.
     */
    public static void recordCronetEngine(Object engine) {
        try {
            boolean proxyApplied = Boolean.TRUE.equals(PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD.get());
            PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD.remove();
            MorpheRequesterBridge.install();
            MorpheRequesterBridge.registerCronetEngine(engine, proxyApplied);
        } catch (Throwable ex) {
            Log.e(TAG, "recordCronetEngine failure", ex);
        }
    }

    /**
     * Injection point: return of MainCronetEngineFingerprint.
     */
    public static void setMainCronetEngine(Object engine) {
        try {
            PROXY_OPTIONS_APPLIED_ON_CURRENT_THREAD.remove();
            MorpheRequesterBridge.install();
            MorpheRequesterBridge.setMainCronetEngine(engine);
        } catch (Throwable ex) {
            Log.e(TAG, "setMainCronetEngine failure", ex);
        }
    }

    /**
     * Injection point: CronetEngine.Builder.enableQuic(Z) / ExperimentalCronetEngine.Builder.enableQuic(Z).
     * Forces QUIC off when WireGuard proxy is enabled so UDP QUIC never bypasses or breaks HTTP CONNECT.
     */
    public static boolean overrideEnableQuic(boolean enableQuic) {
        try {
            Context ctx = WireGuardEngine.getContext();
            if (ctx != null && WireGuardConfig.isEnabled(ctx) && WireGuardConfig.isDisableQuic(ctx)) {
                return false;
            }
        } catch (Throwable ex) {
            Log.e(TAG, "overrideEnableQuic failure", ex);
        }
        return enableQuic;
    }

    /**
     * Loaded lazily only when WireGuard is enabled and Cronet builds an engine.
     */
    private static final class CronetProxyApplier {
        private static final String PROXY_AUTHORIZATION_HEADER = "Proxy-Authorization";
        private static final int ALL_PROXIES_FAILED_BEHAVIOR_DISALLOW_DIRECT = 0;
        private static final int ALL_PROXIES_FAILED_BEHAVIOR_ALLOW_DIRECT = 1;
        private static final Executor DIRECT_EXECUTOR = Runnable::run;

        private static final Proxy.HttpConnectCallback CONNECT_CALLBACK = new Proxy.HttpConnectCallback() {
            @Override
            public void onBeforeRequest(Proxy.HttpConnectCallback.Request request) {
                String auth = WireGuardEngine.getProxyAuthorizationHeader();
                if (auth != null) {
                    request.proceed(Collections.singletonList(Pair.create(PROXY_AUTHORIZATION_HEADER, auth)));
                } else {
                    request.proceed(Collections.emptyList());
                }
            }

            @Override
            public int onResponseReceived(List<?> responseHeaders, int statusCode) {
                return Proxy.HttpConnectCallback.RESPONSE_ACTION_PROCEED;
            }
        };

        static void apply(CronetEngine.Builder builder, Context ctx) {
            boolean allowDirectFallback = WireGuardConfig.isAllowDirectFallback(ctx);
            int port = WireGuardEngine.ensureStarted(ctx);
            if (port <= 0) {
                Log.w(TAG, "WireGuard engine failed to start: " + WireGuardEngine.getLastError());
                if (allowDirectFallback) {
                    return;
                }
                // Fail closed (kill-switch): route to closed loopback port so real IP never leaks.
                port = 1;
            }

            if (WireGuardConfig.isDisableQuic(ctx)) {
                try {
                    builder.getClass().getMethod("enableQuic", boolean.class).invoke(builder, Boolean.FALSE);
                } catch (Throwable ignored) {
                }
            }

            ArrayList<Proxy> proxies = new ArrayList<>(allowDirectFallback ? 2 : 1);
            proxies.add(Proxy.createHttpProxy(
                    Proxy.SCHEME_HTTP,
                    "127.0.0.1",
                    port,
                    DIRECT_EXECUTOR,
                    CONNECT_CALLBACK
            ));

            builder.setProxyOptions(createProxyOptions(proxies, allowDirectFallback));
            String msg = "Applied WireGuard Cronet proxy 127.0.0.1:" + port
                    + " (fallback=" + allowDirectFallback + ", quicDisabled=" + WireGuardConfig.isDisableQuic(ctx) + ")";
            Log.i(TAG, msg);
            WireGuardEngine.logExternal("[hook] " + msg);
        }

        private static ProxyOptions createProxyOptions(ArrayList<Proxy> proxies, boolean allowDirectFallback) {
            if (WireGuardHook.useProxyListInt()) {
                return ProxyOptions.fromProxyList(
                        proxies,
                        allowDirectFallback
                                ? ALL_PROXIES_FAILED_BEHAVIOR_ALLOW_DIRECT
                                : ALL_PROXIES_FAILED_BEHAVIOR_DISALLOW_DIRECT
                );
            }

            if (allowDirectFallback) {
                proxies.add(null);
            }
            return ProxyOptions.fromProxyList(proxies);
        }
    }

    /**
     * Bridges Morphe's shared Requester (used by SpoofVideoStreams, SponsorBlock, Lyrics, etc.)
     * to Morphe's CronetTransport via reflection so all extension HTTP/HTTPS requests exit through
     * the WireGuard-proxied CronetEngine and match ExoPlayer's exit IP (preventing 403 / 1s cutoffs).
     */
    private static final class MorpheRequesterBridge {
        private static final String REQUESTER_CLASS = "app.morphe.extension.shared.requests.Requester";
        private static final String CONNECTION_PROVIDER_CLASS = REQUESTER_CLASS + "$ConnectionProvider";
        private static final String CRONET_TRANSPORT_CLASS = "app.morphe.extension.shared.requests.CronetTransport";

        private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
        private static volatile Method registerCronetMethod;
        private static volatile Method setMainCronetMethod;
        private static volatile Method openCronetConnectionMethod;

        static void install() {
            if (!INSTALLED.compareAndSet(false, true)) {
                return;
            }
            try {
                Class<?> requesterCls = Class.forName(REQUESTER_CLASS);
                Class<?> providerIf = Class.forName(CONNECTION_PROVIDER_CLASS);
                Class<?> transportCls = Class.forName(CRONET_TRANSPORT_CLASS);

                registerCronetMethod = transportCls.getMethod("registerCronetEngine", CronetEngine.class, boolean.class);
                setMainCronetMethod = transportCls.getMethod("setMainCronetEngine", CronetEngine.class);
                openCronetConnectionMethod = transportCls.getMethod("openConnection", URL.class, boolean.class, boolean.class);

                Object providerProxy = java.lang.reflect.Proxy.newProxyInstance(
                        providerIf.getClassLoader(),
                        new Class<?>[]{providerIf},
                        (proxy, method, args) -> {
                            if ("openConnection".equals(method.getName())
                                    && args != null && args.length == 1 && args[0] instanceof URL) {
                                return openRequesterConnection((URL) args[0]);
                            }
                            return null;
                        }
                );

                Method setProvider = requesterCls.getMethod("setConnectionProvider", providerIf);
                setProvider.invoke(null, providerProxy);
                Log.i(TAG, "Bridged Morphe Requester (SpoofVideoStreams) to WireGuard CronetTransport");
                WireGuardEngine.logExternal("[hook] Morphe Requester(SpoofVideoStreams) -> WireGuard 프록시 연결 완료");
            } catch (Throwable ex) {
                Log.w(TAG, "Morphe Requester bridge unavailable (standalone build or missing shared extension): " + ex);
            }
        }

        static void registerCronetEngine(Object engine, boolean proxyApplied) {
            Method m = registerCronetMethod;
            if (m != null && engine instanceof CronetEngine) {
                try {
                    m.invoke(null, engine, proxyApplied);
                } catch (Throwable ex) {
                    Log.w(TAG, "registerCronetEngine invoke failed", ex);
                }
            }
        }

        static void setMainCronetEngine(Object engine) {
            Method m = setMainCronetMethod;
            if (m != null && engine instanceof CronetEngine) {
                try {
                    m.invoke(null, engine);
                } catch (Throwable ex) {
                    Log.w(TAG, "setMainCronetEngine invoke failed", ex);
                }
            }
        }

        private static HttpURLConnection openRequesterConnection(URL url) throws IOException {
            String protocol = url.getProtocol();
            boolean httpTarget = "http".equalsIgnoreCase(protocol);
            boolean httpsTarget = "https".equalsIgnoreCase(protocol);
            if (!httpTarget && !httpsTarget) {
                throw new IOException("Unsupported URL protocol: " + protocol);
            }

            Context ctx = WireGuardEngine.getContext();
            if (ctx == null || !WireGuardConfig.isEnabled(ctx)) {
                return invokeCronetOpenConnection(url, false, true);
            }

            boolean allowDirectFallback = WireGuardConfig.isAllowDirectFallback(ctx);
            int port = WireGuardEngine.ensureStarted(ctx);
            if (port <= 0) {
                if (allowDirectFallback) {
                    return invokeCronetOpenConnection(url, false, true);
                }
                throw new IOException("WireGuard proxy is not running: " + WireGuardEngine.getLastError());
            }

            if (httpTarget) {
                HttpURLConnection conn = (HttpURLConnection) url.openConnection(new java.net.Proxy(
                        java.net.Proxy.Type.HTTP,
                        InetSocketAddress.createUnresolved("127.0.0.1", port)
                ));
                String auth = WireGuardEngine.getProxyAuthorizationHeader();
                if (auth != null) {
                    conn.setRequestProperty("Proxy-Authorization", auth);
                }
                return conn;
            }

            return invokeCronetOpenConnection(url, true, allowDirectFallback);
        }

        private static HttpURLConnection invokeCronetOpenConnection(
                URL url,
                boolean requireProxy,
                boolean allowDirectFallback
        ) throws IOException {
            Method m = openCronetConnectionMethod;
            if (m == null) {
                return (HttpURLConnection) url.openConnection();
            }
            try {
                return (HttpURLConnection) m.invoke(null, url, requireProxy, allowDirectFallback);
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause instanceof IOException) {
                    throw (IOException) cause;
                }
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                throw new IOException("CronetTransport.openConnection failed", cause);
            } catch (Throwable ex) {
                throw new IOException("CronetTransport reflection error", ex);
            }
        }
    }
}
