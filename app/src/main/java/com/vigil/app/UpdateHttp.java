package com.vigil.app;

import java.io.IOException;
import java.net.HttpURLConnection;

/** Shared HTTP connection setup and redirect classification for release update flows. */
final class UpdateHttp {
    private UpdateHttp() {}

    static void configureGetConnection(
            HttpURLConnection connection,
            String userAgent,
            int connectTimeoutMs,
            int readTimeoutMs) throws IOException {
        connection.setRequestMethod("GET");
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(connectTimeoutMs);
        connection.setReadTimeout(readTimeoutMs);
        if (userAgent != null && !userAgent.isEmpty()) {
            connection.setRequestProperty("User-Agent", userAgent);
        }
    }

    static boolean isRedirectStatus(int code) {
        return code == HttpURLConnection.HTTP_MOVED_PERM
                || code == HttpURLConnection.HTTP_MOVED_TEMP
                || code == HttpURLConnection.HTTP_SEE_OTHER
                || code == 307
                || code == 308;
    }
}
