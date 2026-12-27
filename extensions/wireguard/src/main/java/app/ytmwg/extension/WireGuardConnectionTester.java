package app.ytmwg.extension;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Tests the live WireGuard proxy tunnel against Google/YouTube IP ranges and a general external IP endpoint.
 */
final class WireGuardConnectionTester {
    private WireGuardConnectionTester() {
    }

    /**
     * Tests the live WireGuard tunnel against BOTH Google/YouTube IP ranges
     * (redirector.googlevideo.com & music.youtube.com — useful for OPNsense Google-only PBR)
     * and a general non-Google IP endpoint (ipwho.is / ipify).
     */
    static WireGuardEngine.TestResult testConnection(Context context) {
        long startNs = System.nanoTime();
        int port = WireGuardEngine.ensureStarted(context);
        if (port <= 0) {
            return new WireGuardEngine.TestResult(false, "프록시 시작 실패: " + WireGuardEngine.getLastError());
        }

        String authHeader = WireGuardEngine.getProxyAuthorizationHeader();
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
            WireGuardLogger.append("[test] redirector.googlevideo.com failed: " + ytCdnErr);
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
            WireGuardLogger.append("[test] music.youtube.com failed: " + ytmErr);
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
            WireGuardLogger.append("[test] ipwho.is failed (" + primaryEx.getMessage() + "), trying api.ipify.org");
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
            return new WireGuardEngine.TestResult(false, "터널 통신 실패 (" + elapsedMs + "ms): " + detail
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
        return new WireGuardEngine.TestResult(true, sb.toString());
    }

    static String firstNonEmptyLine(String s) {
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

    static String extractJsonStringField(String text, String key) {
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

    static String decodeChunked(String raw) {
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
