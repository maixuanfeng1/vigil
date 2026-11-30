package com.vigil.app;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Shizuku helper; its fixed GMS reader also supports explicit app-UID diagnostic grants. */
public final class SettingsUserService extends ISettingsService.Stub {
    public SettingsUserService(Context context) { }
    public SettingsUserService() { }

    @Override public synchronized String gcmConnectionState(int userId) {
        return readGcmState(userId);
    }

    static String readGcmState(int userId) {
        validate(userId);
        try {
            return GmsConnectionState.parse(runBounded(262144, "/system/bin/dumpsys", "-t", "3", "activity",
                    "--user", Integer.toString(userId), "service", "com.google.android.gms/.gcm.GcmService"), userId).name();
        } catch (CommandFailure e) { return e.result.name(); }
        catch (RuntimeException e) { return EnhancedStatus.Result.READ_FAILED.name(); }
    }

    @Override public int runtimeBitness() { return android.os.Process.is64Bit() ? 64 : 32; }

    @Override public synchronized void grantDiagnosticAccess() {
        int identity = android.os.Process.myUid();
        if (identity != 0 && identity != android.os.Process.SHELL_UID)
            throw new SecurityException("Privileged helper required");
        int caller = android.os.Binder.getCallingUid();
        String user = Integer.toString(DiagnosticGrantTarget.userForUid(caller));
        DiagnosticGrantTarget.requireOwnPackage(run("/system/bin/cmd", "package", "list", "packages", "-U",
                "--user", user, "--uid", Integer.toString(caller)), caller);
        // The package, permissions and operations are constants; no caller-provided command is run.
        run("/system/bin/pm", "grant", "--user", user, BuildConfig.APPLICATION_ID, DirectGmsAccess.DUMP);
        run("/system/bin/pm", "grant", "--user", user, BuildConfig.APPLICATION_ID, DirectGmsAccess.USAGE);
        // Intentionally allow ACCESS_RESTRICTED_SETTINGS before GET_USAGE_STATS on Android 13+ so
        // OEM permission sync (e.g. HyperOS) does not later downgrade GET_USAGE_STATS to ignore.
        String[] allowRestricted = DiagnosticGrantTarget.restrictedSettingsCommand(user, Build.VERSION.SDK_INT);
        if (allowRestricted != null) {
            try {
                run(allowRestricted);
            } catch (CommandFailure e) {
                // Best-effort: catch only CommandFailure (let thread interruption propagate) and
                // log the failure category without blocking core diagnostic grants.
                android.util.Log.w("FCMGuardGrant",
                        "Best-effort ACCESS_RESTRICTED_SETTINGS allow failed: " + e.result);
            }
        }
        run(DiagnosticGrantTarget.usageStatsCommand(user));
    }

    private static void validate(int userId) {
        if (userId < 0 || userId > 21474) throw new IllegalArgumentException("Invalid user");
    }
    @Override public synchronized String readWhitelist(int userId) {
        validate(userId);
        String value = run("/system/bin/settings", "--user", Integer.toString(userId),
                "get", "system", SettingsGuard.KEY).trim();
        return "null".equals(value) ? null : value;
    }
    private static final class CommandFailure extends IllegalStateException {
        final EnhancedStatus.Result result;
        CommandFailure(EnhancedStatus.Result result) { super(result.name()); this.result = result; }
    }

    private static String run(String... command) {
        return runBounded(65536, command);
    }
    private static String runBounded(int limit, String... command) {
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            final InputStream input = process.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            CountDownLatch drained = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicBoolean truncated = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicBoolean readFailed = new java.util.concurrent.atomic.AtomicBoolean();
            Thread reader = new Thread(() -> {
                try (InputStream stream = input) {
                    byte[] buffer = new byte[1024];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        if (output.size() + count > limit) { truncated.set(true); break; }
                        output.write(buffer, 0, count);
                    }
                } catch (java.io.IOException ignored) {
                    readFailed.set(true);
                } finally {
                    drained.countDown();
                }
            }, "settings-output");
            reader.setDaemon(true);
            reader.start();
            long deadline = SystemClock.elapsedRealtime() + 4000L;
            while (true) {
                try {
                    int exit = process.exitValue();
                    if (!drained.await(1, TimeUnit.SECONDS)) throw new CommandFailure(EnhancedStatus.Result.TIMEOUT);
                    String result = new String(output.toByteArray(), StandardCharsets.UTF_8);
                    if (truncated.get() || readFailed.get()) throw new CommandFailure(EnhancedStatus.Result.READ_FAILED);
                    if (exit != 0) {
                        EnhancedStatus.Result reason = CommandOutput.failure(result);
                        throw new CommandFailure(reason == null ? EnhancedStatus.Result.READ_FAILED : reason);
                    }
                    return result;
                } catch (IllegalThreadStateException running) {
                    if (SystemClock.elapsedRealtime() >= deadline) throw new CommandFailure(EnhancedStatus.Result.TIMEOUT);
                    Thread.sleep(20);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Settings operation interrupted", e);
        } catch (java.io.IOException e) {
            throw new CommandFailure(EnhancedStatus.Result.COMMAND_UNSUPPORTED);
        } finally {
            if (process != null) process.destroy();
        }
    }

    @Override public synchronized void destroy() {
        System.exit(0);
    }
}
