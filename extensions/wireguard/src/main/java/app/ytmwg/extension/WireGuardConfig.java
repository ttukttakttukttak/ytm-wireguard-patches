package app.ytmwg.extension;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Base64;

/**
 * Stores and validates WireGuard .conf settings in app-private SharedPreferences.
 */
public final class WireGuardConfig {
    private static final String PREFS_NAME = "ytmwg_wireguard_prefs";
    private static final String KEY_ENABLED = "wg_enabled";
    private static final String KEY_CONFIG_TEXT = "wg_config_text";
    private static final String KEY_DISABLE_QUIC = "wg_disable_quic";
    private static final String KEY_ALLOW_DIRECT_FALLBACK = "wg_allow_direct_fallback";
    private static final String KEY_VERBOSE_LOGGING = "wg_verbose_logging";
    private static final String KEY_KEEP_PLAYING_ON_TASK_REMOVED = "keep_playing_on_task_removed";

    private WireGuardConfig() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context context) {
        return context != null && prefs(context).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static String getConfigText(Context context) {
        if (context == null) {
            return "";
        }
        java.io.File confFile = new java.io.File(context.getApplicationContext().getNoBackupFilesDir(), "wg_profile.conf");
        if (confFile.exists()) {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(confFile)) {
                byte[] data = new byte[(int) Math.min(confFile.length(), 128 * 1024)];
                int read = 0;
                while (read < data.length) {
                    int n = fis.read(data, read, data.length - read);
                    if (n < 0) break;
                    read += n;
                }
                return new String(data, 0, read, java.nio.charset.StandardCharsets.UTF_8);
            } catch (Throwable ignored) {
            }
        }
        return prefs(context).getString(KEY_CONFIG_TEXT, "");
    }

    public static void setConfigText(Context context, String configText) {
        String clean = stripBom(configText == null ? "" : configText.trim());
        writeNoBackupProfile(context, clean);
        prefs(context).edit().remove(KEY_CONFIG_TEXT).apply();
    }

    public static boolean isDisableQuic(Context context) {
        return context == null || prefs(context).getBoolean(KEY_DISABLE_QUIC, true);
    }

    public static void setDisableQuic(Context context, boolean disable) {
        prefs(context).edit().putBoolean(KEY_DISABLE_QUIC, disable).apply();
    }

    public static boolean isAllowDirectFallback(Context context) {
        return context != null && prefs(context).getBoolean(KEY_ALLOW_DIRECT_FALLBACK, false);
    }

    public static void setAllowDirectFallback(Context context, boolean allow) {
        prefs(context).edit().putBoolean(KEY_ALLOW_DIRECT_FALLBACK, allow).apply();
    }

    public static boolean isVerboseLogging(Context context) {
        return context != null && prefs(context).getBoolean(KEY_VERBOSE_LOGGING, false);
    }

    public static void setVerboseLogging(Context context, boolean verbose) {
        prefs(context).edit().putBoolean(KEY_VERBOSE_LOGGING, verbose).apply();
    }

    public static boolean isKeepPlayingOnTaskRemoved(Context context) {
        return context == null || prefs(context).getBoolean(KEY_KEEP_PLAYING_ON_TASK_REMOVED, true);
    }

    public static void setKeepPlayingOnTaskRemoved(Context context, boolean keep) {
        prefs(context).edit().putBoolean(KEY_KEEP_PLAYING_ON_TASK_REMOVED, keep).apply();
    }

    public static void saveAll(
            Context context,
            boolean enabled,
            String configText,
            boolean disableQuic,
            boolean allowDirectFallback,
            boolean verboseLogging
    ) {
        String clean = stripBom(configText == null ? "" : configText.trim());
        writeNoBackupProfile(context, clean);
        prefs(context).edit()
                .putBoolean(KEY_ENABLED, enabled)
                .remove(KEY_CONFIG_TEXT)
                .putBoolean(KEY_DISABLE_QUIC, disableQuic)
                .putBoolean(KEY_ALLOW_DIRECT_FALLBACK, allowDirectFallback)
                .putBoolean(KEY_VERBOSE_LOGGING, verboseLogging)
                .commit();
    }

    private static void writeNoBackupProfile(Context context, String clean) {
        java.io.File dir = context.getApplicationContext().getNoBackupFilesDir();
        java.io.File target = new java.io.File(dir, "wg_profile.conf");
        if (clean.isEmpty()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return;
        }
        java.io.File tmp = new java.io.File(dir, "wg_profile.conf.tmp");
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
            fos.write(clean.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            fos.getFD().sync();
        } catch (Throwable ignored) {
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(target);
    }

    private static String stripBom(String s) {
        return (s != null && !s.isEmpty() && s.charAt(0) == '\uFEFF') ? s.substring(1) : s;
    }

    public static final class ValidationResult {
        public final boolean valid;
        public final String error;
        public final String endpoint;
        public final String address;
        public final String dns;
        public final String mtu;

        private ValidationResult(boolean valid, String error, String endpoint, String address, String dns, String mtu) {
            this.valid = valid;
            this.error = error;
            this.endpoint = endpoint;
            this.address = address;
            this.dns = dns;
            this.mtu = mtu;
        }

        public static ValidationResult ok(String endpoint, String address, String dns, String mtu) {
            return new ValidationResult(true, null, endpoint, address, dns, mtu);
        }

        public static ValidationResult fail(String error) {
            return new ValidationResult(false, error, "", "", "", "");
        }
    }

    /**
     * Lightweight validation of standard WireGuard INI .conf format (Surfshark, Mullvad, etc.).
     */
    public static ValidationResult validate(String raw) {
        raw = stripBom(raw);
        if (raw == null || raw.trim().isEmpty()) {
            return ValidationResult.fail("WireGuard 설정(.conf)이 비어 있습니다.");
        }

        String section = "";
        boolean hasPrivateKey = false;
        boolean hasPublicKey = false;
        String address = "";
        String dns = "";
        String mtu = "1280 (기본값)";
        String endpoint = "";

        String[] lines = raw.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            int commentIdx = findCommentIndex(line);
            if (commentIdx >= 0) {
                line = line.substring(0, commentIdx).trim();
            }
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim().toLowerCase();
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 0) {
                return ValidationResult.fail((i + 1) + "번째 줄 형식 오류: 'Key = Value' 형태여야 합니다.");
            }
            String key = line.substring(0, eq).trim().toLowerCase();
            String val = line.substring(eq + 1).trim();

            if ("interface".equals(section)) {
                switch (key) {
                    case "privatekey":
                        if (!isValidWgKey(val)) {
                            return ValidationResult.fail("[Interface] PrivateKey가 올바른 32바이트 Base64 키가 아닙니다.");
                        }
                        hasPrivateKey = true;
                        break;
                    case "address":
                        address = address.isEmpty() ? val : (address + ", " + val);
                        break;
                    case "dns":
                        dns = dns.isEmpty() ? val : (dns + ", " + val);
                        break;
                    case "mtu":
                        mtu = val;
                        break;
                    default:
                        break;
                }
            } else if ("peer".equals(section)) {
                switch (key) {
                    case "publickey":
                        if (!isValidWgKey(val)) {
                            return ValidationResult.fail("[Peer] PublicKey가 올바른 32바이트 Base64 키가 아닙니다.");
                        }
                        hasPublicKey = true;
                        break;
                    case "presharedkey":
                        if (!isValidWgKey(val)) {
                            return ValidationResult.fail("[Peer] PresharedKey가 올바른 32바이트 Base64 키가 아닙니다.");
                        }
                        break;
                    case "endpoint":
                        if (!val.contains(":")) {
                            return ValidationResult.fail("[Peer] Endpoint에 포트(:51820 등)가 포함되어 있어야 합니다.");
                        }
                        endpoint = val;
                        break;
                    default:
                        break;
                }
            }
        }

        if (!hasPrivateKey) {
            return ValidationResult.fail("[Interface] PrivateKey 항목이 없습니다.");
        }
        if (address.isEmpty()) {
            return ValidationResult.fail("[Interface] Address 항목이 없습니다.");
        }
        if (!hasPublicKey) {
            return ValidationResult.fail("[Peer] PublicKey 항목이 없습니다.");
        }
        if (endpoint.isEmpty()) {
            return ValidationResult.fail("[Peer] Endpoint 항목이 없습니다.");
        }
        if (dns.isEmpty()) {
            dns = "1.1.1.1, 8.8.8.8 (기본값)";
        }

        return ValidationResult.ok(endpoint, address, dns, mtu);
    }

    private static int findCommentIndex(String line) {
        int hash = line.indexOf('#');
        int semi = line.indexOf(';');
        if (hash < 0) {
            return semi;
        }
        if (semi < 0) {
            return hash;
        }
        return Math.min(hash, semi);
    }

    private static boolean isValidWgKey(String base64) {
        if (base64 == null) {
            return false;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(base64.trim());
            return decoded.length == 32;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
