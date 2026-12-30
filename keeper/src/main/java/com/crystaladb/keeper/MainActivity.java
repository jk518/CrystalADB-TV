package com.crystaladb.keeper;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.provider.Settings;

public class MainActivity extends Activity {
    private TextView status;

    private Button mkBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(17);
        b.setAllCaps(false);
        b.setMinHeight(92);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 12, 0, 12);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView mkLabel(String text, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(Color.WHITE);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        KeeperLogic.apply(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(17, 24, 39));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = 44;
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        root.addView(mkLabel("电视ADB开启助手 · 电视端保活", 28, true));
        TextView sub = mkLabel("安装一次并授权后，电视开机和系统唤醒会自动把 ADB 开关写回。仅在你开启保活期间生效。", 16, false);
        sub.setTextColor(Color.rgb(180, 197, 224));
        root.addView(sub);

        Button toggle = mkBtn("开关：切换保活");
        Button wifiToggle = mkBtn("无线调试：切换");
        root.addView(toggle);
        root.addView(wifiToggle);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final EditText portInput = new EditText(this);
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setTextColor(Color.WHITE);
        portInput.setText(String.valueOf(KeeperLogic.prefs(this).getInt("port", 5555)));
        portInput.setHint("TCP 端口 5555");
        portInput.setHintTextColor(Color.GRAY);
        portInput.setTextSize(20);
        row.addView(portInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button savePort = mkBtn("保存端口");
        row.addView(savePort, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        Button runNow = mkBtn("立即执行一次保活写入");
        root.addView(runNow);
        status = mkLabel("", 16, false);
        status.setTypeface(Typeface.MONOSPACE);
        root.addView(status);

        toggle.setText("保活总开关：" + (KeeperLogic.prefs(this).getBoolean("enabled", true) ? "已开启（点此关闭）" : "已关闭（点此开启）"));
        wifiToggle.setText("同时保持无线调试开启：" + (KeeperLogic.prefs(this).getBoolean("wifi", true) ? "是" : "否"));

        toggle.setOnClickListener(v -> {
            boolean n = !KeeperLogic.prefs(this).getBoolean("enabled", true);
            KeeperLogic.prefs(this).edit().putBoolean("enabled", n).apply();
            KeeperLogic.apply(this);
            toggle.setText("保活总开关：" + (n ? "已开启（点此关闭）" : "已关闭（点此开启）"));
            refreshStatus();
        });
        wifiToggle.setOnClickListener(v -> {
            boolean n = !KeeperLogic.prefs(this).getBoolean("wifi", true);
            KeeperLogic.prefs(this).edit().putBoolean("wifi", n).apply();
            KeeperLogic.apply(this);
            wifiToggle.setText("同时保持无线调试开启：" + (n ? "是" : "否"));
            refreshStatus();
        });
        savePort.setOnClickListener(v -> {
            int p = 5555;
            try { p = Integer.parseInt(portInput.getText().toString().trim()); } catch (Exception ignored) {}
            if (p < 1 || p > 65535) p = 5555;
            KeeperLogic.prefs(this).edit().putInt("port", p).apply();
            KeeperLogic.apply(this);
            refreshStatus();
        });
        runNow.setOnClickListener(v -> { KeeperLogic.apply(this); refreshStatus(); });

        setContentView(scroll);
        refreshStatus();
    }

    private void refreshStatus() {
        boolean ok = KeeperLogic.canWriteSecure(this);
        String last = KeeperLogic.prefs(this).getString("last_log", "尚未执行");
        int adben = Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, -1);
        int wifi = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", -1);
        status.setText("\n安全设置权限(WRITE_SECURE_SETTINGS)：" + (ok ? "已授予 ✓" : "未授予 ✗（请回手机端点一键授权）")
                + "\n当前 adb_enabled = " + adben + "，adb_wifi_enabled = " + wifi
                + "\n\n最近一次执行结果：\n" + last);
    }
}
