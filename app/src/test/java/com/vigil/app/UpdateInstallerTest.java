package com.vigil.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class UpdateInstallerTest {
    private static final String VALID_RELEASE_APK_URL =
            "https://github.com/maixuanfeng1/vigil/releases/download/v1.0.5/Vigil.apk";
    private static final String HASH_A =
            "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
    private static final String HASH_B =
            "1111111111111111111111111111111111111111111111111111111111111111";

    @Test public void trustedDownloadUrlsAndRedirectHostsAreStrictlyValidated() throws Exception {
        assertTrue(UpdateInstaller.isTrustedReleaseDownloadUrl(VALID_RELEASE_APK_URL));
        assertFalse(UpdateInstaller.isTrustedReleaseDownloadUrl(null));
        assertFalse(UpdateInstaller.isTrustedReleaseDownloadUrl("http://github.com/maixuanfeng1/vigil/releases/download/v1.0.5/Vigil.apk"));
        assertFalse(UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/other/repo/releases/download/v1.0.5/Vigil.apk"));
        assertFalse(UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/maixuanfeng1/vigil/releases/tag/v1.0.5"));
        assertFalse(UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/maixuanfeng1/vigil/releases/download/v1.0.5/notes.txt"));
        assertFalse(UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/maixuanfeng1/vigil/releases/download/v1.0.5/Vigil.apk?token=1"));
        assertFalse(UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/maixuanfeng1/vigil/releases/download/v1.0.5/../Vigil.apk"));
        assertFalse("Extra nested segment must be rejected",
                UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/maixuanfeng1/vigil/releases/download/v1.0.5/sub/Vigil.apk"));
        assertFalse("Encoded slash must be rejected",
                UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/maixuanfeng1/vigil/releases/download/v1.0.5%2fextra/Vigil.apk"));
        assertFalse("Encoded backslash must be rejected",
                UpdateInstaller.isTrustedReleaseDownloadUrl("https://github.com/maixuanfeng1/vigil/releases/download/v1.0.5%5cextra/Vigil.apk"));

        assertTrue(UpdateInstaller.isAllowedDownloadHop(new URL(VALID_RELEASE_APK_URL), 0));
        assertFalse(UpdateInstaller.isAllowedDownloadHop(new URL("https://release-assets.githubusercontent.com/a/Vigil.apk"), 0));
        assertTrue(UpdateInstaller.isAllowedDownloadHop(new URL("https://release-assets.githubusercontent.com/a/Vigil.apk?sig=ok"), 1));
        assertTrue(UpdateInstaller.isAllowedDownloadHop(new URL("https://objects.githubusercontent.com/a/Vigil.apk"), 1));
        assertTrue(UpdateInstaller.isAllowedDownloadHop(new URL("https://github-releases.githubusercontent.com/a/Vigil.apk"), 1));
        assertFalse(UpdateInstaller.isAllowedDownloadHop(new URL("https://evil.example/Vigil.apk"), 1));
        assertFalse(UpdateInstaller.isAllowedDownloadHop(new URL("http://release-assets.githubusercontent.com/a/Vigil.apk"), 1));
        assertFalse(UpdateInstaller.isAllowedDownloadHop(new URL("https://release-assets.githubusercontent.com:8443/a/Vigil.apk"), 1));
        assertFalse(UpdateInstaller.isAllowedDownloadHop(new URL("https://user@release-assets.githubusercontent.com/a/Vigil.apk"), 1));
    }

    @Test public void digestParsingAndConflictDetectionEnforceExactMatches() {
        assertEquals(HASH_A, UpdateInstaller.parseAssetSha256Digest("sha256:" + HASH_A.toUpperCase()));
        assertNull(UpdateInstaller.parseAssetSha256Digest("sha512:" + HASH_A));
        assertNull(UpdateInstaller.parseAssetSha256Digest("sha256:short"));
        assertNull(UpdateInstaller.parseAssetSha256Digest(null));

        String notes = "## 更新内容\n- 改进体验\n\n## APK 校验\n\n```text\n"
                + HASH_A.toUpperCase() + "  Vigil.apk\n```\n";
        assertEquals(HASH_A, UpdateInstaller.extractExpectedSha256(notes, "Vigil.apk"));
        assertEquals(HASH_A, UpdateInstaller.extractExpectedSha256(HASH_A + " *./Vigil.apk", "Vigil.apk"));
        assertEquals(HASH_A, UpdateInstaller.extractExpectedSha256("Vigil.apk: " + HASH_A, "Vigil.apk"));
        assertNull("Subdirectory path must not match by basename",
                UpdateInstaller.extractExpectedSha256(HASH_A + " *dist/Vigil.apk", "Vigil.apk"));
        assertNull("Conflicting hashes in body must return null",
                UpdateInstaller.extractExpectedSha256(HASH_A + "  Vigil.apk\n" + HASH_B + "  Vigil.apk", "Vigil.apk"));
        assertEquals("Duplicate identical hashes are accepted", HASH_A,
                UpdateInstaller.extractExpectedSha256(HASH_A + "  Vigil.apk\n" + HASH_A + "  Vigil.apk", "Vigil.apk"));
        assertNull("Different case filename must not match",
                UpdateInstaller.extractExpectedSha256(HASH_A + "  vigil.apk", "Vigil.apk"));
        assertNull(UpdateInstaller.extractExpectedSha256(HASH_A + "  other.apk", "Vigil.apk"));

        assertEquals(HASH_A, UpdateInstaller.resolveReleaseApkSha256(HASH_A, "", "Vigil.apk"));
        assertEquals(HASH_A, UpdateInstaller.resolveReleaseApkSha256(HASH_A, notes, "Vigil.apk"));
        assertNull("Asset digest vs body mismatch must reject",
                UpdateInstaller.resolveReleaseApkSha256(HASH_A, HASH_B + "  Vigil.apk", "Vigil.apk"));
        assertNull("Missing both asset digest and body checksum must reject",
                UpdateInstaller.resolveReleaseApkSha256(null, "No checksum here", "Vigil.apk"));
    }

    @Test public void uniqueAttemptFileNamesAreIsolatedAndSanitized() {
        String first = UpdateInstaller.uniqueAttemptBaseName("../../v1.0.5");
        String second = UpdateInstaller.uniqueAttemptBaseName("../../v1.0.5");
        assertTrue(first.startsWith("Vigil-v1.0.5-"));
        assertNotEquals("Each download attempt must receive a unique file path", first, second);
        assertEquals("update", UpdateInstaller.safeApkTagSuffix("///..."));
        assertEquals("update", UpdateInstaller.safeApkTagSuffix(null));
    }

    @Test public void downloadClientFollowsTrustedRedirectVerifiesSha256UsesIdentityEncodingAndProtectsActiveFiles() throws Exception {
        File dir = Files.createTempDirectory("vigil-update-ok").toFile();
        File staleApk = new File(dir, "Vigil-v1.0.3-old.apk");
        File recentApk = new File(dir, "Vigil-v1.0.4-recent.apk");
        File stalePart = new File(dir, "Vigil-v1.0.4-abandoned.part");
        writeBytes(staleApk, "old".getBytes(StandardCharsets.UTF_8));
        assertTrue(staleApk.setLastModified(System.currentTimeMillis() - 60L * 60L * 1000L));
        writeBytes(recentApk, "recent".getBytes(StandardCharsets.UTF_8));
        writeBytes(stalePart, "partial".getBytes(StandardCharsets.UTF_8));

        byte[] payload = "signed-apk-payload-bytes".getBytes(StandardCharsets.UTF_8);
        String expectedSha = sha256Hex(payload);
        FakeConnection redirect = new FakeConnection(VALID_RELEASE_APK_URL, 302,
                Collections.singletonMap("Location", "https://release-assets.githubusercontent.com/assets/Vigil.apk?sig=ok"),
                null, -1L);
        FakeConnection asset = new FakeConnection("https://release-assets.githubusercontent.com/assets/Vigil.apk?sig=ok",
                200, Collections.emptyMap(), payload, payload.length);

        List<Long> reported = new ArrayList<>();
        UpdateInstaller.DownloadClient client = downloadClient(redirect, asset);
        UpdateInstaller.DownloadResult result = client.download(
                VALID_RELEASE_APK_URL, dir, "v1.0.5", expectedSha, payload.length,
                "Vigil/1.0.4", (done, total) -> reported.add(done), new UpdateInstaller.CancelHandle());

        assertEquals(UpdateInstaller.DownloadStatus.SUCCESS, result.status);
        assertNotNull(result.apkFile);
        assertTrue(result.apkFile.isFile());
        assertTrue(result.apkFile.getName().startsWith("Vigil-v1.0.5-"));
        assertTrue(result.apkFile.getName().endsWith(".apk"));
        assertEquals(expectedSha, result.sha256);
        assertEquals(payload.length, result.bytesDownloaded);
        assertArrayEquals(payload, Files.readAllBytes(result.apkFile.toPath()));
        assertTrue(UpdateInstaller.verifyFileSha256(result.apkFile, expectedSha));
        assertFalse(UpdateInstaller.verifyFileSha256(result.apkFile, HASH_B));
        assertEquals("identity", asset.getRequestProperty("Accept-Encoding"));
        assertFalse("Old expired APK should be cleaned", staleApk.exists());
        assertTrue("Recent APK still in use should not be deleted prematurely", recentApk.exists());
        assertFalse("Unprotected stale .part should be cleaned", stalePart.exists());
        assertFalse(reported.isEmpty());
        assertEquals(Long.valueOf(payload.length), reported.get(reported.size() - 1));
        assertTrue(redirect.disconnected);
        assertTrue(asset.disconnected);
        UpdateInstaller.markHandedOffToInstaller(result.apkFile);
        assertTrue("Freshly handed-off APK should survive immediate cleanup", result.apkFile.exists());
        assertTrue(result.apkFile.setLastModified(System.currentTimeMillis() - 60L * 60L * 1000L));
        UpdateInstaller.cleanupStaleUpdates(dir, System.currentTimeMillis());
        assertFalse("Handed-off APK should be cleaned after grace window", result.apkFile.exists());
        deleteRecursively(dir);
    }

    @Test public void downloadClientRejectsMissingDigestMismatchShortStreamStreamingOverLimitAndCancel() throws Exception {
        File dir = Files.createTempDirectory("vigil-update-err").toFile();
        byte[] payload = "apk-body".getBytes(StandardCharsets.UTF_8);
        String payloadSha = sha256Hex(payload);

        // Missing expected SHA-256 is refused outright before touching the network.
        UpdateInstaller.DownloadResult missingDigest = downloadClient().download(
                VALID_RELEASE_APK_URL, dir, "v1.0.5", null, payload.length,
                "Vigil/1.0.4", null, new UpdateInstaller.CancelHandle());
        assertEquals(UpdateInstaller.DownloadStatus.VERIFY_FAILED, missingDigest.status);

        // SHA-256 mismatch
        FakeConnection badSha = new FakeConnection(VALID_RELEASE_APK_URL, 200, Collections.emptyMap(), payload, payload.length);
        UpdateInstaller.DownloadResult mismatch = downloadClient(badSha).download(
                VALID_RELEASE_APK_URL, dir, "v1.0.5", HASH_B,
                payload.length, "Vigil/1.0.4", null, new UpdateInstaller.CancelHandle());
        assertEquals(UpdateInstaller.DownloadStatus.VERIFY_FAILED, mismatch.status);
        assertEquals(0, dir.listFiles().length);

        // Missing Content-Length with shorter stream than trusted expectedSizeHint
        FakeConnection shortChunked = new FakeConnection(VALID_RELEASE_APK_URL, 200, Collections.emptyMap(), payload, -1L);
        UpdateInstaller.DownloadResult shortResult = downloadClient(shortChunked).download(
                VALID_RELEASE_APK_URL, dir, "v1.0.5", payloadSha, payload.length + 10L,
                "Vigil/1.0.4", null, new UpdateInstaller.CancelHandle());
        assertEquals(UpdateInstaller.DownloadStatus.DOWNLOAD_FAILED, shortResult.status);
        assertEquals(0, dir.listFiles().length);

        // Streaming overflow with no Content-Length header
        FakeConnection streamingOverflow = FakeConnection.fromStream(VALID_RELEASE_APK_URL, 200, Collections.emptyMap(),
                new RepeatingInputStream((byte) 'x', UpdateInstaller.MAX_APK_BYTES + 16384L), -1L);
        UpdateInstaller.DownloadResult overflowResult = downloadClient(streamingOverflow).download(
                VALID_RELEASE_APK_URL, dir, "v1.0.5", payloadSha, -1L,
                "Vigil/1.0.4", null, new UpdateInstaller.CancelHandle());
        assertEquals(UpdateInstaller.DownloadStatus.DOWNLOAD_FAILED, overflowResult.status);
        assertEquals(0, dir.listFiles().length);

        // Untrusted redirect host
        FakeConnection evilRedirect = new FakeConnection(VALID_RELEASE_APK_URL, 302,
                Collections.singletonMap("Location", "https://evil.example/Vigil.apk"), null, -1L);
        UpdateInstaller.DownloadResult evilResult = downloadClient(evilRedirect).download(
                VALID_RELEASE_APK_URL, dir, "v1.0.5", payloadSha, -1L,
                "Vigil/1.0.4", null, new UpdateInstaller.CancelHandle());
        assertEquals(UpdateInstaller.DownloadStatus.DOWNLOAD_FAILED, evilResult.status);

        // Pre-cancelled handle
        UpdateInstaller.CancelHandle cancelled = new UpdateInstaller.CancelHandle();
        cancelled.cancel();
        UpdateInstaller.DownloadResult cancelResult = downloadClient().download(
                VALID_RELEASE_APK_URL, dir, "v1.0.5", payloadSha, -1L,
                "Vigil/1.0.4", null, cancelled);
        assertEquals(UpdateInstaller.DownloadStatus.CANCELLED, cancelResult.status);
        assertEquals(0, dir.listFiles().length);

        deleteRecursively(dir);
    }

    @Test public void selectSystemInstallerRejectsThirdPartyUnexportedAndNonInstallerHandlers() {
        UpdateInstaller.InstallerCandidate thirdParty = new UpdateInstaller.InstallerCandidate(
                "com.thirdparty.installer", "com.thirdparty.InstallActivity", false, true, false);
        UpdateInstaller.InstallerCandidate unexportedSystem = new UpdateInstaller.InstallerCandidate(
                "com.android.packageinstaller", "com.android.packageinstaller.Internal", true, false, true);
        UpdateInstaller.InstallerCandidate systemViewer = new UpdateInstaller.InstallerCandidate(
                "com.oem.fileviewer", "com.oem.fileviewer.ApkPreviewActivity", true, true, false);
        UpdateInstaller.InstallerCandidate oemSystemInstaller = new UpdateInstaller.InstallerCandidate(
                "com.oem.systeminstaller", "com.oem.InstallActivity", true, true, true);
        UpdateInstaller.InstallerCandidate googleInstaller = new UpdateInstaller.InstallerCandidate(
                "com.google.android.packageinstaller", "com.android.packageinstaller.InstallStart", true, true, true);

        assertNull(UpdateInstaller.selectSystemInstaller(Collections.singletonList(thirdParty)));
        assertNull(UpdateInstaller.selectSystemInstaller(Arrays.asList(thirdParty, unexportedSystem, systemViewer)));
        assertSame(oemSystemInstaller, UpdateInstaller.selectSystemInstaller(
                Arrays.asList(thirdParty, systemViewer, oemSystemInstaller)));
        assertSame(googleInstaller, UpdateInstaller.selectSystemInstaller(
                Arrays.asList(thirdParty, systemViewer, oemSystemInstaller, googleInstaller)));
    }

    @Test public void updateMetadataRequiresMatchingPackageHigherVersionAndIdenticalSigners() {
        Set<String> certA = UpdateInstaller.sha256DigestsOfCertificates(new byte[][]{
                "release-cert-a".getBytes(StandardCharsets.UTF_8)
        });
        Set<String> certB = UpdateInstaller.sha256DigestsOfCertificates(new byte[][]{
                "other-cert-b".getBytes(StandardCharsets.UTF_8)
        });
        Set<String> both = new HashSet<>(certA);
        both.addAll(certB);

        assertEquals(1, certA.size());
        assertTrue(UpdateInstaller.isValidUpdateMetadata("com.vigil.app", 6L, certA, "com.vigil.app", 7L, certA));
        assertFalse("Same version must be rejected",
                UpdateInstaller.isValidUpdateMetadata("com.vigil.app", 6L, certA, "com.vigil.app", 6L, certA));
        assertFalse("Downgrade must be rejected",
                UpdateInstaller.isValidUpdateMetadata("com.vigil.app", 6L, certA, "com.vigil.app", 5L, certA));
        assertFalse("Different package must be rejected",
                UpdateInstaller.isValidUpdateMetadata("com.vigil.app", 6L, certA, "com.example.other", 7L, certA));
        assertFalse("Different signer must be rejected",
                UpdateInstaller.isValidUpdateMetadata("com.vigil.app", 6L, certA, "com.vigil.app", 7L, certB));
        assertFalse("Extra signer must be rejected",
                UpdateInstaller.isValidUpdateMetadata("com.vigil.app", 6L, certA, "com.vigil.app", 7L, both));
        assertFalse("Empty signers must be rejected",
                UpdateInstaller.isValidUpdateMetadata("com.vigil.app", 6L, Collections.emptySet(), "com.vigil.app", 7L, certA));
    }

    private static UpdateInstaller.DownloadClient downloadClient(FakeConnection... responses) {
        ArrayDeque<FakeConnection> queue = new ArrayDeque<>(Arrays.asList(responses));
        return new UpdateInstaller.DownloadClient(url -> {
            FakeConnection next = queue.poll();
            assertNotNull("Unexpected HTTP request: " + url, next);
            assertEquals(next.expectedUrl, url.toExternalForm());
            return next;
        });
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static void writeBytes(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static final class RepeatingInputStream extends InputStream {
        private final byte value;
        private long remaining;

        RepeatingInputStream(byte value, long totalBytes) {
            this.value = value;
            this.remaining = totalBytes;
        }

        @Override public int read() {
            if (remaining <= 0L) return -1;
            remaining--;
            return value & 0xFF;
        }

        @Override public int read(byte[] b, int off, int len) {
            if (remaining <= 0L) return -1;
            int count = (int) Math.min(len, remaining);
            Arrays.fill(b, off, off + count, value);
            remaining -= count;
            return count;
        }
    }

    private static final class FakeConnection extends HttpURLConnection {
        final String expectedUrl;
        private final int status;
        private final Map<String, String> headers;
        private final InputStream stream;
        private final long contentLength;
        boolean disconnected;

        FakeConnection(String expectedUrl, int status, Map<String, String> headers, byte[] body, long contentLength)
                throws Exception {
            super(new URL(expectedUrl));
            this.expectedUrl = expectedUrl;
            this.status = status;
            this.headers = headers;
            this.stream = body == null ? null : new ByteArrayInputStream(body);
            this.contentLength = contentLength;
        }

        private FakeConnection(String expectedUrl, int status, Map<String, String> headers,
                InputStream stream, long contentLength, boolean fromStream) throws Exception {
            super(new URL(expectedUrl));
            this.expectedUrl = expectedUrl;
            this.status = status;
            this.headers = headers;
            this.stream = stream;
            this.contentLength = contentLength;
        }

        static FakeConnection fromStream(String expectedUrl, int status, Map<String, String> headers,
                InputStream stream, long contentLength) throws Exception {
            return new FakeConnection(expectedUrl, status, headers, stream, contentLength, true);
        }

        @Override public int getResponseCode() {
            return status;
        }

        @Override public String getHeaderField(String name) {
            if (name == null) return null;
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (name.equalsIgnoreCase(entry.getKey())) return entry.getValue();
            }
            return null;
        }

        @Override public long getContentLengthLong() {
            return contentLength;
        }

        @Override public InputStream getInputStream() throws IOException {
            if (stream == null) throw new IOException("No response body");
            return stream;
        }

        @Override public void disconnect() {
            disconnected = true;
        }

        @Override public boolean usingProxy() {
            return false;
        }

        @Override public void connect() { }
    }
}
