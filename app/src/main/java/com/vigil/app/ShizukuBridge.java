package com.vigil.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import java.util.concurrent.CopyOnWriteArraySet;
import rikka.shizuku.Shizuku;

/** Coordinates temporary, in-memory Shizuku helper sessions strictly for one-time diagnostic grants. */
public final class ShizukuBridge {
    static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    private static final long SESSION_TIMEOUT_MS = 120_000L;
    private static final long BIND_TIMEOUT_MS = 10_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();
    private static long nextSessionId;
    private static volatile long activeSessionId;
    private static volatile ISettingsService service;
    private static volatile long serviceSessionId;
    private static volatile long grantInFlightSessionId;
    private static SessionConnection activeConnection;
    private static Shizuku.UserServiceArgs args;
    private static Context app;
    private static boolean binding;
    private static boolean requestingPermission;
    private static int activePermissionRequestCode;
    private static long permissionSessionId;
    private static boolean initialized;
    private static boolean automaticRebindUsed;
    private static long binderEventGeneration;
    private static volatile boolean binderAlive;
    private static Runnable bindTimeoutRunnable;
    private static Runnable sessionTimeoutRunnable;

    private static final class SessionConnection implements ServiceConnection {
        final long sessionId;

        SessionConnection(long sessionId) {
            this.sessionId = sessionId;
        }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            MAIN.post(() -> handleServiceConnected(this, binder));
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            MAIN.post(() -> {
                if (sessionId != activeSessionId) return;
                ISettingsService current = service;
                if (current != null && !current.asBinder().pingBinder()) {
                    helperDisconnected(sessionId, current.asBinder());
                }
            });
        }
    }

    private static void handleServiceConnected(SessionConnection conn, IBinder binder) {
        if (conn == null || conn.sessionId == 0L || conn.sessionId != activeSessionId || conn != activeConnection) {
            if (activeSessionId == 0L && args != null && conn != null) {
                try { Shizuku.unbindUserService(args, conn, true); } catch (RuntimeException ignored) { }
            }
            return;
        }
        if (!isAuthorized() || (app != null && DirectGmsAccess.isReady(app))) {
            endGrantSession(conn.sessionId);
            return;
        }
        cancelBindTimeout();
        binding = false;
        if (binder != null && binder.pingBinder()) {
            service = ISettingsService.Stub.asInterface(binder);
            serviceSessionId = conn.sessionId;
            final long expectedSessionId = conn.sessionId;
            try {
                binder.linkToDeath(() -> MAIN.post(() -> helperDisconnected(expectedSessionId, binder)), 0);
            } catch (RemoteException e) {
                service = null;
                serviceSessionId = 0L;
            }
        }
        changed();
    }

    static void deliverServiceConnectedForTest(long sessionId, IBinder binder) {
        handleServiceConnected(new SessionConnection(sessionId), binder);
    }

    public static void initialize(Context context) {
        if (initialized) return;
        initialized = true;
        app = context.getApplicationContext();
        args = new Shizuku.UserServiceArgs(new ComponentName(context, SettingsUserService.class))
                .daemon(false).processNameSuffix("settings").debuggable(false)
                .version(BuildConfig.VERSION_CODE);
        Shizuku.addBinderReceivedListenerSticky(() -> MAIN.post(ShizukuBridge::onBinderReceived));
        Shizuku.addBinderDeadListener(() -> MAIN.post(ShizukuBridge::onBinderDead));
        final long expectedGeneration = binderEventGeneration;
        Thread probe = new Thread(() -> {
            boolean alive = isRunning();
            MAIN.post(() -> {
                if (binderEventGeneration == expectedGeneration && alive && !binderAlive) {
                    onBinderReceived();
                }
            });
        }, "shizuku-binder-probe");
        probe.setDaemon(true);
        probe.start();
        Shizuku.addRequestPermissionResultListener((requestCode, grantResult) -> MAIN.post(() -> {
            if (requestCode != activePermissionRequestCode
                    || permissionSessionId == 0L
                    || permissionSessionId != activeSessionId) {
                return;
            }
            long sid = permissionSessionId;
            requestingPermission = false;
            permissionSessionId = 0L;
            activePermissionRequestCode = 0;
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                connect(sid);
                changed();
            } else {
                endGrantSession(sid);
            }
        }));
    }

    public static void addListener(Runnable listener) { LISTENERS.add(listener); }
    private static void changed() { for (Runnable listener : LISTENERS) listener.run(); }

    private static void cancelBindTimeout() {
        if (bindTimeoutRunnable != null) {
            MAIN.removeCallbacks(bindTimeoutRunnable);
            bindTimeoutRunnable = null;
        }
    }

    private static void cancelTimers() {
        cancelBindTimeout();
        if (sessionTimeoutRunnable != null) {
            MAIN.removeCallbacks(sessionTimeoutRunnable);
            sessionTimeoutRunnable = null;
        }
    }

    static void onBinderReceived() {
        binderEventGeneration++;
        binderAlive = true;
        automaticRebindUsed = false;
        long sid = activeSessionId;
        if (sid != 0L) connect(sid);
        changed();
    }

    static void onBinderDead() {
        binderEventGeneration++;
        binderAlive = false;
        long sid = activeSessionId;
        if (sid != 0L && grantInFlightSessionId == 0L) {
            endGrantSession(sid);
        } else {
            disconnected();
        }
    }

    private static void disconnected() {
        service = null;
        serviceSessionId = 0L;
        binding = false;
        requestingPermission = false;
        permissionSessionId = 0L;
        activePermissionRequestCode = 0;
        cancelBindTimeout();
        changed();
    }

    private static void helperDisconnected(long expectedSessionId, IBinder expectedBinder) {
        if (expectedSessionId != activeSessionId) return;
        ISettingsService current = service;
        // Death callbacks from a superseded helper must not clear a newer binding.
        if (current == null || current.asBinder() != expectedBinder) return;
        disconnected();
        if (activeSessionId == expectedSessionId && !automaticRebindUsed && isAuthorized()) {
            automaticRebindUsed = true;
            connect(expectedSessionId);
        }
    }

    public static boolean isRunning() {
        try { return Shizuku.pingBinder(); } catch (RuntimeException e) { return false; }
    }

    static boolean isBinderAlive() {
        return binderAlive;
    }

    static boolean isInstalled(Context context) {
        return isPackageInstalled(context, MANAGER_PACKAGE);
    }

    static boolean isPackageInstalled(Context context, String packageName) {
        if (context == null || packageName == null || packageName.isEmpty()) return false;
        try {
            PackageManager pm = context.getPackageManager();
            if (pm == null) return false;
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0));
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    public static boolean isAuthorized() {
        try {
            return isRunning() && !Shizuku.isPreV11()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) { return false; }
    }

    public static boolean isReady() {
        return isReady(activeSessionId);
    }

    static boolean isReady(long sessionId) {
        ISettingsService current = service;
        return sessionId != 0L && sessionId == activeSessionId && sessionId == serviceSessionId
                && isAuthorized() && current != null && current.asBinder().pingBinder();
    }

    static ISettingsService serviceForSession(long sessionId) {
        return isReady(sessionId) ? service : null;
    }

    static boolean isGrantSessionActive() { return activeSessionId != 0L; }

    static boolean isGrantSessionActive(long sessionId) {
        return sessionId != 0L && sessionId == activeSessionId;
    }

    static boolean isGrantInFlight() { return grantInFlightSessionId != 0L; }

    static void markGrantInFlight(long sessionId, boolean inFlight) {
        if (inFlight) {
            if (sessionId != 0L && sessionId == activeSessionId) grantInFlightSessionId = sessionId;
        } else if (grantInFlightSessionId == sessionId) {
            grantInFlightSessionId = 0L;
        }
    }

    static boolean isConnecting() { return binding; }

    static boolean isRequestingPermission() { return requestingPermission; }

    static void clearStalePermissionRequest() {
        if (!requestingPermission) return;
        requestingPermission = false;
        permissionSessionId = 0L;
        activePermissionRequestCode = 0;
        long sid = activeSessionId;
        if (sid != 0L) {
            if (isAuthorized()) {
                connect(sid);
                changed();
            } else {
                endGrantSession(sid);
            }
            return;
        }
        changed();
    }

    static long beginGrantSession() {
        SessionConnection previousConnection = activeConnection;
        cancelTimers();
        if (args != null && previousConnection != null && grantInFlightSessionId == 0L) {
            try { Shizuku.unbindUserService(args, previousConnection, false); } catch (RuntimeException ignored) { }
        }
        long id = ++nextSessionId;
        if (id == 0L) id = ++nextSessionId;
        activeSessionId = id;
        activeConnection = new SessionConnection(id);
        service = null;
        serviceSessionId = 0L;
        binding = false;
        requestingPermission = false;
        activePermissionRequestCode = 0;
        permissionSessionId = 0L;
        automaticRebindUsed = false;
        final long timeoutSessionId = id;
        sessionTimeoutRunnable = () -> {
            if (activeSessionId == timeoutSessionId && grantInFlightSessionId == 0L) {
                endGrantSession(timeoutSessionId);
            }
        };
        MAIN.postDelayed(sessionTimeoutRunnable, SESSION_TIMEOUT_MS);
        return id;
    }

    public static void connect() {
        connect(activeSessionId);
    }

    static void connect(long sessionId) {
        if (sessionId == 0L || sessionId != activeSessionId || activeConnection == null) return;
        if (app == null || DirectGmsAccess.isReady(app) || !isAuthorized() || isReady(sessionId) || binding) return;
        cancelBindTimeout();
        binding = true;
        final SessionConnection conn = activeConnection;
        try {
            Shizuku.bindUserService(args, conn);
            bindTimeoutRunnable = () -> {
                if (activeSessionId == sessionId && binding) {
                    binding = false;
                    if (!isReady(sessionId) && grantInFlightSessionId == 0L) {
                        endGrantSession(sessionId);
                    } else {
                        changed();
                    }
                }
            };
            MAIN.postDelayed(bindTimeoutRunnable, BIND_TIMEOUT_MS);
        } catch (RuntimeException e) {
            binding = false;
            endGrantSession(sessionId);
        }
    }

    public static void requestPermission() {
        requestPermission(activeSessionId);
    }

    static void requestPermission(long sessionId) {
        if (sessionId == 0L || sessionId != activeSessionId) return;
        automaticRebindUsed = false;
        if (isAuthorized()) {
            requestingPermission = false;
            permissionSessionId = 0L;
            activePermissionRequestCode = 0;
            connect(sessionId);
            return;
        }
        if (isRunning()) {
            int code = 1000 + (int) Math.floorMod(sessionId, 10000L);
            activePermissionRequestCode = code;
            permissionSessionId = sessionId;
            requestingPermission = true;
            try {
                Shizuku.requestPermission(code);
                changed();
            } catch (RuntimeException e) {
                requestingPermission = false;
                permissionSessionId = 0L;
                activePermissionRequestCode = 0;
                endGrantSession(sessionId);
            }
        }
    }

    static void endGrantSession() {
        long current = activeSessionId;
        if (current != 0L) endGrantSession(current);
    }

    static void endGrantSession(long sessionId) {
        if (sessionId == 0L || sessionId != activeSessionId) return;
        SessionConnection conn = activeConnection;
        activeSessionId = 0L;
        activeConnection = null;
        if (grantInFlightSessionId == sessionId) grantInFlightSessionId = 0L;
        cancelTimers();
        if (args != null && conn != null) {
            try { Shizuku.unbindUserService(args, conn, true); } catch (RuntimeException ignored) { }
        }
        disconnected();
    }

    static void grantDiagnosticAccess(long sessionId, ISettingsService targetService) throws RemoteException {
        if (sessionId == 0L || targetService == null || !isAuthorized() || !targetService.asBinder().pingBinder()) {
            throw new IllegalStateException("Shizuku unavailable");
        }
        targetService.grantDiagnosticAccess();
    }
}
