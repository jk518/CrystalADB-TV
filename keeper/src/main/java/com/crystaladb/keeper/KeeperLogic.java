package com.crystaladb.keeper;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class KeeperLogic {
    private static final String PREFS = "keeper_prefs";
    public static final String ACTION_TICK = "com.crystaladb.keeper.INTERNAL_TICK";
    private static final ExecutorService NET_POOL = Executors.newSingleThreadExecutor();

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean canWriteSecure(Context ctx) {
        try {
            int cur = Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.ADB_ENABLED, 0);
            Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.ADB_ENABLED, cur);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String readProp(String key) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            Method m = cls.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            if (v != null && !v.toString().isEmpty()) return v.toString();
        } catch (Throwable ignored) {}
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"getprop", key});
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line = br.readLine();
            p.waitFor();
            return line == null ? "" : line.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean checkTcpPortBlocking(int port) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", port), 300);
            s.close();
            return true;
        } catch (Throwable t) {
            try { s.close(); } catch (Throwable ignored) {}
            return false;
        }
    }

    private static boolean isPortListening(int port) {
        try {
            Future<Boolean> f = NET_POOL.submit(new java.util.concurrent.Callable<Boolean>() {
                @Override public Boolean call() { return checkTcpPortBlocking(port); }
            });
            return Boolean.TRUE.equals(f.get(600, TimeUnit.MILLISECONDS));
        } catch (Throwable t) {
            return false;
        }
    }

    public static synchronized String apply(Context ctx) {
        SharedPreferences p = prefs(ctx);
        StringBuilder log = new StringBuilder();
        boolean enabled = p.getBoolean("enabled", true);
        boolean wifi = p.getBoolean("wifi", true);
        int port = p.getInt("port", 5555);

        if (enabled && canWriteSecure(ctx)) {
            try {
                Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.ADB_ENABLED, 1);
                log.append("adb_enabled 已设为 1");
            } catch (Throwable t) {
                log.append("adb_enabled 写入失败：").append(t.getMessage());
            }
            if (wifi) {
                try {
                    Settings.Global.putInt(ctx.getContentResolver(), "adb_wifi_enabled", 1);
                    log.append("，adb_wifi_enabled 已设为 1\n");
                } catch (Throwable t) {
                    log.append("，adb_wifi_enabled 写入异常\n");
                }
            } else {
                log.append("\n");
            }
        } else {
            log.append(enabled ? "未获得 WRITE_SECURE_SETTINGS 授权，请用手机端一键授权\n" : "保活总开关当前关闭\n");
        }

        // Honest verification: read real adbd tcp property and probe listening ports.
        String propPort = readProp("service.adb.tcp.port");
        log.append("service.adb.tcp.port = ").append(propPort.isEmpty() ? "(空)" : propPort).append("\n");
        Set<Integer> ports = new LinkedHashSet<>();
        ports.add(5555);
        ports.add(port);
        try {
            int pp = Integer.parseInt(propPort.trim());
            if (pp > 0 && pp <= 65535) ports.add(pp);
        } catch (Throwable ignored) {}

        List<String> openList = new ArrayList<>();
        List<String> closedList = new ArrayList<>();
        for (Integer pt : ports) {
            if (isPortListening(pt)) openList.add(String.valueOf(pt));
            else closedList.add(String.valueOf(pt));
        }
        if (!openList.isEmpty()) {
            log.append("TCP 端口实测：").append(join(openList, ",")).append(" 正在监听 ✓");
        } else {
            log.append("TCP 端口实测：").append(join(closedList, ",")).append(" 均未监听 ✗");
            if (enabled) {
                log.append("\n注意：开关已写入但网络 ADB 端口未开放。安卓 11+ 部分固件需在开发者选项手动开启「无线调试」一次，或系统限制了免 root 自启 adbd。");
            }
        }

        scheduleNext(ctx, enabled);
        String out = log.toString().trim();
        p.edit().putString("last_log", out).putLong("last_time", System.currentTimeMillis()).apply();
        return out;
    }

    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    public static void scheduleNext(Context ctx, boolean enabled) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ctx, BootAndTickReceiver.class).setAction(ACTION_TICK);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 7701, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        if (!enabled) return;
        long triggerAt = System.currentTimeMillis() + 65_000L;
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
        } catch (Throwable t) {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        }
    }
}
