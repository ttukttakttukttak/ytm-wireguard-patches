package app.ytmwg.extension;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Monitors Android default-network transitions and link IP changes, triggering debounced
 * WireGuard UDP socket rebinds and providing active system DNS servers.
 */
final class NetworkRoamingMonitor {
    private static final long REBIND_DEBOUNCE_MS = 500L;

    interface RebindListener {
        void onRebindNeeded(String reason);
    }

    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ytmwg-rebind");
                t.setDaemon(true);
                return t;
            });

    private final Object lock = new Object();
    private ConnectivityManager.NetworkCallback networkCallback;
    private ScheduledFuture<?> pendingRebindTask;
    private volatile long lastNetworkHandle = -1L;
    private volatile String lastLinkSignature;

    void register(Context ctx, RebindListener listener) {
        unregister(ctx);
        if (ctx == null || listener == null) {
            return;
        }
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
                        scheduleRebind("default network switched", listener);
                    }
                }

                @Override
                public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                    String sig = buildLinkSignature(lp);
                    String prev = lastLinkSignature;
                    lastLinkSignature = sig;
                    if (prev != null && !prev.equals(sig)) {
                        String iface = (lp != null && lp.getInterfaceName() != null) ? lp.getInterfaceName() : "link";
                        scheduleRebind("link/IP changed: " + iface, listener);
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
            synchronized (lock) {
                networkCallback = cb;
            }
            WireGuardLogger.append("[engine] Auto-rebind network monitor active");
        } catch (Throwable ex) {
            WireGuardLogger.append("[engine] NetworkCallback unavailable: " + ex.getMessage());
        }
    }

    void unregister(Context ctx) {
        ConnectivityManager.NetworkCallback cb;
        synchronized (lock) {
            cb = networkCallback;
            networkCallback = null;
            if (pendingRebindTask != null) {
                pendingRebindTask.cancel(false);
                pendingRebindTask = null;
            }
        }
        lastNetworkHandle = -1L;
        lastLinkSignature = null;
        if (cb != null && ctx != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    cm.unregisterNetworkCallback(cb);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void scheduleRebind(String reason, RebindListener listener) {
        synchronized (lock) {
            if (networkCallback == null) {
                return;
            }
            if (pendingRebindTask != null) {
                pendingRebindTask.cancel(false);
            }
            pendingRebindTask = scheduler.schedule(
                    () -> listener.onRebindNeeded(reason),
                    REBIND_DEBOUNCE_MS,
                    TimeUnit.MILLISECONDS
            );
        }
    }

    static String collectAndroidDnsServers(Context ctx) {
        if (ctx == null) {
            return "";
        }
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
}
