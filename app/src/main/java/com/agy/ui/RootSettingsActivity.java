package com.agy.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.agy.root.RootPrefs;
import com.agy.root.RootProbe;

/**
 * Native settings screen for Root execution mode, reached from the
 * launcher long-press shortcut "Root 设置".
 *
 * Turning the switch on probes {@code su -c id} (raising the Magisk
 * prompt); the mode only stays on when the probe is granted. Probing
 * never happens at app start.
 */
public final class RootSettingsActivity extends Activity {

    private Switch modeSwitch;
    private TextView statusView;
    private Button probeButton;
    private boolean probing;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Root 执行模式");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        modeSwitch = new Switch(this);
        modeSwitch.setText("以 Root 身份执行智能体命令");
        modeSwitch.setTextSize(16);
        modeSwitch.setPadding(0, dp(16), 0, dp(8));
        modeSwitch.setChecked(RootPrefs.isRootMode(this));
        modeSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (probing) {
                    return;
                }
                if (isChecked) {
                    probeThenEnable();
                } else {
                    RootPrefs.setRootMode(RootSettingsActivity.this, false);
                    refreshStatus();
                    toast("Root 执行模式已关闭，命令恢复为应用身份执行");
                }
            }
        });
        root.addView(modeSwitch);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setPadding(0, dp(4), 0, dp(8));
        root.addView(statusView);

        probeButton = new Button(this);
        probeButton.setText("重新探测 Root 状态");
        probeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                probeOnly();
            }
        });
        root.addView(probeButton);

        TextView desc = new TextView(this);
        desc.setTextSize(14);
        desc.setPadding(0, dp(16), 0, 0);
        desc.setText("开启后，智能体的命令将通过 su 以 root 身份执行，可读写系统文件、"
                + "管理其他应用与系统设置。\n\n"
                + "安全护栏：删除系统路径、写块设备、改防火墙、重启、安装 Magisk 模块等"
                + "危险命令，执行前会弹出确认（60 秒未确认自动拒绝）；普通命令直接执行。\n\n"
                + "注意：root 下一条误判的命令即可损坏系统或数据。仅在已 Root 的设备上可用；"
                + "若刚在 Magisk 里改了授权，点上方「重新探测」刷新状态。");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(desc);
        root.addView(scroll);

        setContentView(root);
        refreshStatus();
    }

    private void probeThenEnable() {
        probing = true;
        modeSwitch.setEnabled(false);
        probeButton.setEnabled(false);
        statusView.setText("正在探测 Root 状态…（如弹出 Magisk 授权，请点允许）");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int state = RootProbe.probe(RootSettingsActivity.this);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        probing = false;
                        modeSwitch.setEnabled(true);
                        probeButton.setEnabled(true);
                        if (state == RootProbe.GRANTED) {
                            RootPrefs.setRootMode(RootSettingsActivity.this, true);
                            toast("Root 已授权，执行模式已开启");
                        } else {
                            modeSwitch.setChecked(false);
                            toast(state == RootProbe.NO_SU
                                    ? "未检测到 su：设备未 Root，无法开启"
                                    : "Root 未授权：请在 Magisk 中允许后重试");
                        }
                        refreshStatus();
                    }
                });
            }
        }, "RootProbe").start();
    }

    private void probeOnly() {
        probing = true;
        probeButton.setEnabled(false);
        modeSwitch.setEnabled(false);
        statusView.setText("正在探测 Root 状态…（如弹出 Magisk 授权，请点允许）");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int state = RootProbe.probe(RootSettingsActivity.this);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        probing = false;
                        probeButton.setEnabled(true);
                        modeSwitch.setEnabled(true);
                        if (state != RootProbe.GRANTED
                                && RootPrefs.isRootMode(RootSettingsActivity.this)) {
                            RootPrefs.setRootMode(RootSettingsActivity.this, false);
                            modeSwitch.setChecked(false);
                            toast("Root 授权已失效，执行模式已自动关闭");
                        }
                        refreshStatus();
                    }
                });
            }
        }, "RootProbe").start();
    }

    private void refreshStatus() {
        int state = RootPrefs.probeState(this);
        String text;
        switch (state) {
            case RootProbe.GRANTED:
                text = "Root 状态：已授权";
                break;
            case RootProbe.DENIED:
                text = "Root 状态：未授权（Magisk 未允许）";
                break;
            case RootProbe.NO_SU:
                text = "Root 状态：无 su（设备未 Root）";
                break;
            default:
                text = RootProbe.suBinaryExists()
                        ? "Root 状态：未探测（开启开关时将探测）"
                        : "Root 状态：无 su（设备未 Root）";
                break;
        }
        text += RootPrefs.isRootMode(this)
                ? "\n当前：Root 执行模式开启"
                : "\n当前：应用身份执行（默认）";
        statusView.setText(text);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
