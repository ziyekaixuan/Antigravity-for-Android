package com.agy.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.agy.root.RootConfirm;

/**
 * Dialog shown before a dangerous root command runs. Displays the full
 * command text and lets the user allow or reject it; the gateway thread
 * waits in {@link RootConfirm} for at most 60 seconds.
 */
public final class RootConfirmActivity extends Activity {

    public static final String EXTRA_REQUEST_ID = "root_request_id";

    private String requestId;
    private boolean decided;
    private TextView countdownView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            RootConfirm.Pending p = RootConfirm.pendingFor(requestId);
            if (p == null) {
                finish();
                return;
            }
            long remainMs = p.deadlineMs - System.currentTimeMillis();
            if (remainMs <= 0) {
                decide(false);
                return;
            }
            if (countdownView != null) {
                countdownView.setText((remainMs / 1000 + 1) + " 秒内未确认将自动拒绝");
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestId = getIntent() != null
                ? getIntent().getStringExtra(EXTRA_REQUEST_ID) : null;
        RootConfirm.Pending p = RootConfirm.pendingFor(requestId);
        if (p == null) {
            finish();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("危险命令确认");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView reason = new TextView(this);
        reason.setText("Root 模式下，智能体请求执行一条危险命令（" + p.reason + "）。\n"
                + "请核对完整命令后再决定：");
        reason.setTextSize(14);
        reason.setPadding(0, dp(12), 0, dp(8));
        root.addView(reason);

        TextView cmdView = new TextView(this);
        cmdView.setText(p.cmd);
        cmdView.setTypeface(Typeface.MONOSPACE);
        cmdView.setTextSize(13);
        cmdView.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(cmdView);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(160));
        root.addView(scroll, scrollParams);

        countdownView = new TextView(this);
        countdownView.setTextSize(13);
        countdownView.setPadding(0, dp(10), 0, dp(10));
        root.addView(countdownView);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);

        Button reject = new Button(this);
        reject.setText("拒绝");
        reject.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                decide(false);
            }
        });
        LinearLayout.LayoutParams rejectParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rejectParams.rightMargin = dp(8);
        buttons.addView(reject, rejectParams);

        Button allow = new Button(this);
        allow.setText("允许执行");
        allow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                decide(true);
            }
        });
        buttons.addView(allow, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(buttons);
        setContentView(root);
        setFinishOnTouchOutside(false);
        handler.post(ticker);
    }

    private void decide(boolean allowed) {
        if (decided) {
            return;
        }
        decided = true;
        RootConfirm.resolve(requestId, allowed);
        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        // Dismissing the dialog without a decision (back, swipe away)
        // counts as rejection; a configuration change re-creates us with
        // the same request id, so don't resolve in that case.
        if (!decided && !isChangingConfigurations()) {
            RootConfirm.resolve(requestId, false);
        }
        super.onDestroy();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
