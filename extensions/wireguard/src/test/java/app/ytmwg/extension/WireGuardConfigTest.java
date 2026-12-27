package app.ytmwg.extension;

import java.util.Base64;

/**
 * Pure-JVM unit tests for {@link WireGuardConfig} and {@link WireGuardConnectionTester} helpers.
 * Runs directly via {@code java} in CI without external test-framework dependencies.
 */
public final class WireGuardConfigTest {
    private static final String VALID_KEY_A = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String VALID_KEY_B = Base64.getEncoder().encodeToString(filledBytes(32, (byte) 7));
    private static final String VALID_PSK = Base64.getEncoder().encodeToString(filledBytes(32, (byte) 42));
    private static final String SHORT_KEY = Base64.getEncoder().encodeToString(new byte[16]);

    private static int passed = 0;

    public static void main(String[] args) {
        testValidSurfsharkConfigWithBomAndComments();
        testValidConfigWithDefaultsAndPsk();
        testEmptyAndNullConfigsFail();
        testMissingRequiredFieldsFail();
        testInvalidKeysAndEndpointFail();
        testMalformedLineFails();
        testConnectionTesterHelpers();

        System.out.println("ALL " + passed + " JAVA EXTENSION UNIT TESTS PASSED");
    }

    private static void testValidSurfsharkConfigWithBomAndComments() {
        String conf = "\uFEFF# Surfshark Tokyo\n"
                + "[Interface]\n"
                + "PrivateKey = " + VALID_KEY_A + " # inline comment\n"
                + "Address = 10.14.0.2/16\n"
                + "DNS = 162.252.172.57, 149.154.159.92\n"
                + "MTU = 1380\n"
                + "\n"
                + "[Peer] ; peer section\n"
                + "PublicKey = " + VALID_KEY_B + "\n"
                + "AllowedIPs = 0.0.0.0/0\n"
                + "Endpoint = jp-tok.prod.surfshark.com:51820\n"
                + "PersistentKeepalive = 25\n";

        WireGuardConfig.ValidationResult res = WireGuardConfig.validate(conf);
        assertTrue(res.valid, "Expected valid Surfshark config, got error: " + res.error);
        assertEquals("jp-tok.prod.surfshark.com:51820", res.endpoint, "endpoint");
        assertEquals("10.14.0.2/16", res.address, "address");
        assertEquals("162.252.172.57, 149.154.159.92", res.dns, "dns");
        assertEquals("1380", res.mtu, "mtu");
    }

    private static void testValidConfigWithDefaultsAndPsk() {
        String conf = "[Interface]\n"
                + "PrivateKey = " + VALID_KEY_A + "\n"
                + "Address = 10.66.0.2/32\n"
                + "Address = fd00::2/128\n"
                + "[Peer]\n"
                + "PublicKey = " + VALID_KEY_B + "\n"
                + "PresharedKey = " + VALID_PSK + "\n"
                + "Endpoint = 203.0.113.10:51820\n";

        WireGuardConfig.ValidationResult res = WireGuardConfig.validate(conf);
        assertTrue(res.valid, "Expected valid dual-stack config with PSK, got error: " + res.error);
        assertEquals("10.66.0.2/32, fd00::2/128", res.address, "dual-stack address");
        assertTrue(res.dns.contains("1.1.1.1"), "default DNS");
        assertTrue(res.mtu.contains("1280"), "default MTU");
    }

    private static void testEmptyAndNullConfigsFail() {
        assertFalse(WireGuardConfig.validate(null).valid, "null config must fail");
        assertFalse(WireGuardConfig.validate("").valid, "empty config must fail");
        assertFalse(WireGuardConfig.validate("   \n\t  ").valid, "whitespace config must fail");
    }

    private static void testMissingRequiredFieldsFail() {
        String noPrivateKey = "[Interface]\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = " + VALID_KEY_B + "\nEndpoint = 1.2.3.4:51820\n";
        assertFalse(WireGuardConfig.validate(noPrivateKey).valid, "missing PrivateKey must fail");

        String noAddress = "[Interface]\nPrivateKey = " + VALID_KEY_A + "\n[Peer]\nPublicKey = " + VALID_KEY_B + "\nEndpoint = 1.2.3.4:51820\n";
        assertFalse(WireGuardConfig.validate(noAddress).valid, "missing Address must fail");

        String noPublicKey = "[Interface]\nPrivateKey = " + VALID_KEY_A + "\nAddress = 10.0.0.2/32\n[Peer]\nEndpoint = 1.2.3.4:51820\n";
        assertFalse(WireGuardConfig.validate(noPublicKey).valid, "missing PublicKey must fail");

        String noEndpoint = "[Interface]\nPrivateKey = " + VALID_KEY_A + "\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = " + VALID_KEY_B + "\n";
        assertFalse(WireGuardConfig.validate(noEndpoint).valid, "missing Endpoint must fail");
    }

    private static void testInvalidKeysAndEndpointFail() {
        String badPriv = "[Interface]\nPrivateKey = " + SHORT_KEY + "\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = " + VALID_KEY_B + "\nEndpoint = 1.2.3.4:51820\n";
        assertFalse(WireGuardConfig.validate(badPriv).valid, "16-byte PrivateKey must fail");

        String badPub = "[Interface]\nPrivateKey = " + VALID_KEY_A + "\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = not-base64!!!\nEndpoint = 1.2.3.4:51820\n";
        assertFalse(WireGuardConfig.validate(badPub).valid, "invalid Base64 PublicKey must fail");

        String badPsk = "[Interface]\nPrivateKey = " + VALID_KEY_A + "\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = " + VALID_KEY_B + "\nPresharedKey = " + SHORT_KEY + "\nEndpoint = 1.2.3.4:51820\n";
        assertFalse(WireGuardConfig.validate(badPsk).valid, "16-byte PresharedKey must fail");

        String noPort = "[Interface]\nPrivateKey = " + VALID_KEY_A + "\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = " + VALID_KEY_B + "\nEndpoint = jp-tok.prod.surfshark.com\n";
        assertFalse(WireGuardConfig.validate(noPort).valid, "Endpoint without port must fail");
    }

    private static void testMalformedLineFails() {
        String badLine = "[Interface]\nPrivateKey = " + VALID_KEY_A + "\nThisIsNotAKeyValueLine\n";
        WireGuardConfig.ValidationResult res = WireGuardConfig.validate(badLine);
        assertFalse(res.valid, "malformed line must fail");
        assertTrue(res.error != null && res.error.contains("3번째 줄"), "error should mention line 3, got: " + res.error);
    }

    private static void testConnectionTesterHelpers() {
        assertEquals("203.0.113.5 => nrt12s12",
                WireGuardConnectionTester.firstNonEmptyLine("\n  \r\n 203.0.113.5 => nrt12s12 \nsecond"),
                "firstNonEmptyLine");
        assertEquals("JP",
                WireGuardConnectionTester.extractJsonStringField("{\"INNERTUBE_CONTEXT_GL\":\"JP\",\"HL\":\"en\"}", "INNERTUBE_CONTEXT_GL"),
                "extractJsonStringField");
        assertEquals(null,
                WireGuardConnectionTester.extractJsonStringField("{\"HL\":\"en\"}", "INNERTUBE_CONTEXT_GL"),
                "extractJsonStringField missing");
        assertEquals("HelloWorld",
                WireGuardConnectionTester.decodeChunked("5\r\nHello\r\n5;ext=1\r\nWorld\r\n0\r\n\r\n"),
                "decodeChunked");
    }

    private static byte[] filledBytes(int len, byte value) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) {
            b[i] = value;
        }
        return b;
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
        passed++;
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) {
            throw new AssertionError("Assertion failed (expected false): " + msg);
        }
        passed++;
    }

    private static void assertEquals(Object expected, Object actual, String label) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("Assertion failed (" + label + "): expected=<" + expected + "> actual=<" + actual + ">");
        }
        passed++;
    }
}
