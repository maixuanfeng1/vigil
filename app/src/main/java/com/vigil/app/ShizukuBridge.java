package com.vigil.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;
import java.util.concurrent.CopyOnWriteArraySet;
import rikka.shizuku.Shizuku;

/** Owns the authorized helper binding for the lifetime of the application process. */
public final class ShizukuBridge {
    static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    private static final int REQUEST_CODE = 426;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();
    private static volatile ISettingsService service;
    private static Shizuku.UserServiceArgs args;
    private static Context app;
    private static boolean binding;
    private static boolean requestingPermission;
    private static boolean initialized;
    private static boolean automaticRebindUsed;
    private static long binderEventGeneration;
    private static volatile boolean binderAlive;
    private static final Runnable BIND_TIMEOUT = () -> {
        binding = false;
        changed();
    };

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            MAIN.post(() -> {
                if (!DiagnosticPreferences.enhanced(app) || !isAuthorized()) { disable(); return; }
                MAIN.removeCallbacks(BIND_TIMEOUT);
                binding = false;
                if (binder != null && binder.pingBinder()) {
                    service = ISettingsService.Stub.asInterface(binder);
                    try { binder.linkToDeath(() -> MAIN.post(() -> helperDisconnected(binder)), 0); }
                    catch (RemoteException e) { service = null; }
                }
                changed();
            });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            MAIN.post(() -> {
                ISettingsService current = service;
                if (current != null && !current.asBinder().pingBinder()) helperDisconnected(current.asBinder());
            });
        }
    };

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
        Shizuku.addRequestPermissionResultListener((requestCode, grantResult) -> {
            if (requestCode == REQUEST_CODE) MAIN.post(() -> {
                requestingPermission = false;
                if (grantResult == PackageManager.PERMISSION_GRANTED) connect();
                changed();
            });
        });
    }

    public static void addListener(Runnable listener) { LISTENERS.add(listener); }
    private static void changed() { for (Runnable listener : LISTENERS) listener.run(); }

    static void onBinderReceived() {
        binderEventGeneration++;
        binderAlive = true;
        automaticRebindUsed = false;
        connect();
        changed();
    }

    static void onBinderDead() {
        binderEventGeneration++;
        binderAlive = false;
        disconnected();
    }

    private static void disconnected() {
        service = null;
        binding = false;
        requestingPermission = false;
        MAIN.removeCallbacks(BIND_TIMEOUT);
        changed();
    }

    private static void helperDisconnected(IBinder expectedBinder) {
        ISettingsService current = service;
        // Death callbacks from a superseded helper must not clear a newer binding.
        if (current == null || current.asBinder() != expectedBinder) return;
        disconnected();
        if (!automaticRebindUsed && isAuthorized()) {
            automaticRebindUsed = true;
            connect();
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

    @SuppressWarnings("deprecation")
    static boolean isPackageInstalled(Context context, String packageName) {
        if (context == null || packageName == null || packageName.isEmpty()) return false;
        try {
            PackageManager pm = context.getPackageManager();
            if (pm == null) return false;
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0));
            } else {
                pm.getPackageInfo(packageName, 0);
            }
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
        ISettingsService current = service;
        return isAuthorized() && current != null && current.asBinder().pingBinder();
    }

    static boolean isConnecting() { return binding; }

    static boolean isRequestingPermission() { return requestingPermission; }

    static void clearStalePermissionRequest() {
        if (!requestingPermission) return;
        requestingPermission = false;
        if (isAuthorized()) connect();
        changed();
    }

    static IBinder sessionBinder() {
        ISettingsService current = service;
        return current == null ? null : current.asBinder();
    }

    static EnhancedStatus.Access accessState(Context context) {
        if (!DiagnosticPreferences.enhanced(context)) return EnhancedStatus.Access.DISABLED;
        if (!isRunning()) return EnhancedStatus.Access.NOT_RUNNING;
        if (!isAuthorized()) return EnhancedStatus.Access.NOT_AUTHORIZED;
        return isReady() ? EnhancedStatus.Access.READY : EnhancedStatus.Access.CONNECTING;
    }

    public static void connect() {
        if (app == null || DirectGmsAccess.isReady(app) || !DiagnosticPreferences.enhanced(app) ||
                !isAuthorized() || isReady() || binding) return;
        MAIN.removeCallbacks(BIND_TIMEOUT);
        binding = true;
        try {
            Shizuku.bindUserService(args, CONNECTION);
            MAIN.postDelayed(BIND_TIMEOUT, 10000L);
        } catch (RuntimeException e) {
            binding = false;
            changed();
        }
    }

    public static void requestPermission() {
        automaticRebindUsed = false;
        if (isAuthorized()) { requestingPermission = false; connect(); return; }
        if (isRunning()) {
            requestingPermission = true;
            try {
                Shizuku.requestPermission(REQUEST_CODE);
                changed();
            } catch (RuntimeException e) {
                requestingPermission = false;
                changed();
            }
        }
    }

    public static void disable() {
        try { Shizuku.unbindUserService(args, CONNECTION, true); } catch (RuntimeException ignored) { }
        disconnected();
    }
    public static String readWhitelist() throws RemoteException {
        ISettingsService current = service;
        if (!isReady() || current == null) throw new IllegalStateException("Shizuku unavailable");
        return current.readWhitelist(Process.myUid() / 100000);
    }
    public static String gcmConnectionState() throws RemoteException {
        ISettingsService current = service;
        if (!isReady() || current == null) return EnhancedStatus.Result.NO_DATA.name();
        return current.gcmConnectionState(Process.myUid() / 100000);
    }
    static void grantDiagnosticAccess() throws RemoteException {
        ISettingsService current = service;
        if (!isReady() || current == null) throw new IllegalStateException("Shizuku unavailable");
        current.grantDiagnosticAccess();
    }
    public static int runtimeBitness() throws RemoteException {
        ISettingsService current = service;
        if (!isReady() || current == null) return 0;
        return current.runtimeBitness();
    }
}
