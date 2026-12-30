package com.crystaladb.probe;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Runs via CLASSPATH=/data/local/tmp/crystal_probe.apk app_process / com.crystaladb.probe.AppProbe
 * Executed as shell (uid 2000), can read every package's localized label, version and icon.
 */
public final class AppProbe {
    public static void main(String[] args) {
        try {
            Context ctx = systemContext();
            PackageManager pm = ctx.getPackageManager();
            String mode = args.length > 0 ? args[0] : "list";
            DataOutputStream out = new DataOutputStream(new FileOutputStream(FileDescriptor.out));
            if ("icon".equals(mode) && args.length > 1) {
                byte[] png = iconPng(pm, args[1]);
                out.writeInt(png.length);
                out.write(png);
                out.flush();
            } else {
                List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                final PackageManager fpm = pm;
                Collections.sort(apps, new Comparator<ApplicationInfo>() {
                    @Override
                    public int compare(ApplicationInfo a, ApplicationInfo b) {
                        String la = safeLabel(fpm, a);
                        String lb = safeLabel(fpm, b);
                        return la.compareToIgnoreCase(lb);
                    }
                });
                out.writeInt(apps.size());
                for (ApplicationInfo ai : apps) {
                    String label = safeLabel(pm, ai);
                    String ver = "";
                    try {
                        android.content.pm.PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                        if (pi.versionName != null) ver = pi.versionName;
                    } catch (Throwable ignored) {}
                    boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    out.writeUTF(ai.packageName);
                    out.writeUTF(label == null ? "" : label);
                    out.writeUTF(ver);
                    out.writeBoolean(sys);
                    out.writeBoolean(ai.enabled);
                }
                out.flush();
            }
            System.out.flush();
            Runtime.getRuntime().exit(0);
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            try (java.io.PrintWriter pw = new java.io.PrintWriter("/data/local/tmp/probe_err.txt", "UTF-8")) {
                t.printStackTrace(pw);
            } catch (Throwable ignored) {}
            try {
                DataOutputStream err = new DataOutputStream(new FileOutputStream(FileDescriptor.out));
                String msg = "probe error: " + root.toString();
                if (msg.length() > 600) msg = msg.substring(0, 600);
                err.writeInt(-1);
                err.writeUTF(msg);
                err.flush();
            } catch (Throwable ignored) {}
            Runtime.getRuntime().exit(2);
        }
    }

    private static Context systemContext() throws Throwable {
        Throwable firstError = null;
        try {
            Class<?> cls = Class.forName("android.app.ActivityThread");
            try {
                android.os.Looper.prepareMainLooper();
            } catch (Throwable ignored) {}
            Method m = cls.getDeclaredMethod("systemMain");
            m.setAccessible(true);
            Object at = m.invoke(null);
            Method getCtx = cls.getDeclaredMethod("getSystemContext");
            getCtx.setAccessible(true);
            Context ctx = (Context) getCtx.invoke(at);
            Context best = ctx;
            try {
                Method getApp = cls.getDeclaredMethod("getApplication");
                getApp.setAccessible(true);
                Application app = (Application) getApp.invoke(at);
                if (app != null) best = app;
            } catch (Throwable ignored) {}
            best.getPackageManager().getInstalledApplications(0);
            return best;
        } catch (Throwable t1) {
            firstError = t1;
        }
        // Strategy 2: create system context directly from a fresh ActivityThread instance
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object atInst = atCls.getDeclaredConstructor().newInstance();
            java.lang.reflect.Constructor<?> ci = Class.forName("android.app.ContextImpl").getDeclaredConstructor(atCls);
            ci.setAccessible(true);
            Context ctx = (Context) ci.newInstance(atInst);
            Method pmM = ctx.getClass().getDeclaredMethod("getPackageManager");
            pmM.setAccessible(true);
            ctx.getPackageManager().getInstalledApplications(0);
            return ctx;
        } catch (Throwable t2) {
            if (firstError != null) firstError.addSuppressed(t2);
        }
        throw firstError != null ? firstError : new IllegalStateException("no context");
    }

    private static String safeLabel(PackageManager pm, ApplicationInfo ai) {
        try {
            CharSequence cs = ai.loadLabel(pm);
            return cs == null ? ai.packageName : cs.toString().trim();
        } catch (Throwable t) {
            return ai.packageName;
        }
    }

    private static byte[] iconPng(PackageManager pm, String pkg) throws Exception {
        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
        Drawable d = null;
        try {
            android.content.res.Resources res = pm.getResourcesForApplication(ai);
            if (ai.icon != 0) {
                try {
                    d = res.getDrawable(ai.icon, null);
                } catch (Throwable ignored) {
                    try { d = res.getDrawable(ai.icon); } catch (Throwable ignored2) {}
                }
            }
            if (d == null) {
                try { d = ai.loadUnbadgedIcon(pm); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}

        int size = 96;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        if (d != null) {
            try {
                d.setBounds(0, 0, size, size);
                d.draw(canvas);
            } catch (Throwable ignored) {
                drawLetterTile(canvas, pkg);
            }
        } else {
            drawLetterTile(canvas, pkg);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 95, baos);
        bmp.recycle();
        return baos.toByteArray();
    }

    private static void drawLetterTile(Canvas canvas, String pkg) {
        int color = 0xFF3B6BFF | ((pkg.hashCode() & 0x3F3F3F) << 2);
        android.graphics.Paint bg = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        bg.setColor(color);
        canvas.drawRoundRect(0, 0, 96, 96, 20, 20, bg);
        android.graphics.Paint fg = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        fg.setColor(0xFFFFFFFF);
        fg.setTextSize(44);
        fg.setTextAlign(android.graphics.Paint.Align.CENTER);
        String ch = pkg.substring(0, 1).toUpperCase();
        canvas.drawText(ch, 48, 62, fg);
    }
}
