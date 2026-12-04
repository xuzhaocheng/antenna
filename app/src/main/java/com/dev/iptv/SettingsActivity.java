package com.dev.iptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 设置:源地址可在电视上直接改,也可以开局域网页用手机改。 */
public class SettingsActivity extends Activity {

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private LinearLayout list;
    private ConfigServer server;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0E1216);
        root.setPadding(dp(64), dp(40), dp(64), dp(40));

        TextView title = new TextView(this);
        title.setText("设置");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(30);
        root.addView(title);

        TextView tip = new TextView(this);
        tip.setText("改完后重新打开应用生效");
        tip.setTextColor(0xFF7A8794);
        tip.setTextSize(15);
        tip.setPadding(0, dp(8), 0, 0);
        root.addView(tip);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(24), 0, 0);
        sv.addView(list, new ViewGroup.LayoutParams(MATCH, WRAP));
        root.addView(sv, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        setContentView(root);
        rebuild();
    }

    private void rebuild() {
        list.removeAllViews();
        list.addView(item("播放源\n" + Config.playlist(this), new Runnable() {
            public void run() { edit("播放源", Config.playlist(SettingsActivity.this), true); }
        }));
        list.addView(item("节目单源\n" + Config.epg(this), new Runnable() {
            public void run() { edit("节目单源", Config.epg(SettingsActivity.this), false); }
        }));
        final boolean fs = Config.fullscreenSd(this);
        list.addView(item("标清拉伸铺满\n" + (fs ? "开（4:3 台放大铺满屏幕）" : "关（4:3 台保持原比例）"),
                new Runnable() {
            public void run() {
                Config.setFullscreenSd(SettingsActivity.this, !Config.fullscreenSd(SettingsActivity.this));
                rebuild();
            }
        }));
        ConfigServer shared = ConfigServer.shared(this);
        String lan = shared.isRunning()
                ? "局域网配置（已开启）\nhttp://" + ConfigServer.localIp() + ":" + ConfigServer.PORT
                : "局域网配置（已关闭）\n点击开启，用手机浏览器填写源地址";
        list.addView(item(lan, new Runnable() {
            public void run() { toggleServer(); }
        }));
        list.addView(item("恢复默认源", new Runnable() {
            public void run() { confirmReset(); }
        }));
        list.addView(item("返回", new Runnable() {
            public void run() { finish(); }
        }));
    }

    private TextView item(String text, final Runnable action) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFFE6EDF3);
        t.setTextSize(19);
        t.setLineSpacing(dp(4), 1f);
        t.setPadding(dp(20), dp(14), dp(20), dp(14));
        t.setBackgroundColor(0xFF171C22);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.bottomMargin = dp(10);
        t.setLayoutParams(lp);
        t.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                v.setBackgroundColor(has ? 0xFF02CAB0 : 0xFF171C22);
                ((TextView) v).setTextColor(has ? 0xFF04211D : 0xFFE6EDF3);
            }
        });
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        return t;
    }

    private void edit(String title, String cur, final boolean playlist) {
        final EditText et = new EditText(this);
        et.setText(cur);
        et.setSingleLine(false);
        et.setTextSize(16);
        et.setPadding(dp(16), dp(12), dp(16), dp(12));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(et)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String v = et.getText().toString().trim();
                        if (playlist) Config.setPlaylist(SettingsActivity.this, v);
                        else Config.setEpg(SettingsActivity.this, v);
                        rebuild();
                        Toast.makeText(SettingsActivity.this, "已保存，重新打开应用生效", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toggleServer() {
        server = ConfigServer.shared(this);
        if (server.isRunning()) {
            server.stop();
            Toast.makeText(this, "局域网配置已关闭(下次启动应用会重新开启)", Toast.LENGTH_LONG).show();
        } else {
            server.start();
            Toast.makeText(this, "手机打开 http://" + ConfigServer.localIp() + ":" + ConfigServer.PORT,
                    Toast.LENGTH_LONG).show();
        }
        rebuild();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this)
                .setMessage("恢复成默认源？")
                .setPositiveButton("恢复", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        Config.reset(SettingsActivity.this);
                        rebuild();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // 不在这里关服务:它由主界面启动并常驻,这里只是操作同一个实例
    @Override
    protected void onDestroy() {
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
