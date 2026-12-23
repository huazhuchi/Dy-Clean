package io.github.huazhuchi.dyclean;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 评论清理助手 · 本地清理本人发出的评论 */
public class MainActivity extends Activity {

    private static final int C_BG = 0xFFF4F5F9;
    private static final int C_CARD = 0xFFFFFFFF;
    private static final int C_ACCENT = 0xFFFE2C55;
    private static final int C_TEXT = 0xFF161823;
    private static final int C_SUB = 0xFF8A8B91;
    private static final int C_OK = 0xFF12B76A;
    private static final int C_WARN = 0xFFF79009;

    /** 赞赏/支持链接：爱发电赞赏页。 */
    private static final String DONATE_URL = "https://afdian.com/a/2Z1S6C";

    private TextView tvState, tvCid, tvReady, tvProgress, tvLog;
    private ProgressBar bar;
    private Button btnClean;

    private final StringBuilder logBuf = new StringBuilder();
    private BroadcastReceiver recv;
    private boolean registered;
    private String lastStateSig = "";

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        try {
            getWindow().setStatusBarColor(C_BG);
            getWindow().setNavigationBarColor(C_BG);
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        } catch (Throwable ignored) {}

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(C_BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("评论清理助手");
        title.setTextSize(24);
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("本地工具 · 仅清理本人发出的评论 · 不联网不上传");
        sub.setTextSize(12);
        sub.setTextColor(C_SUB);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        subLp.bottomMargin = dp(14);
        root.addView(sub, subLp);

        // 状态卡片
        LinearLayout statusCard = makeCard();
        tvState = addRow(statusCard, "运行状态", "● 未连接", C_SUB);
        tvCid = addRow(statusCard, "待清理评论", "0 条", C_TEXT);
        tvReady = addRow(statusCard, "清理环境", "待检测", C_SUB);
        root.addView(statusCard, cardLp(dp(14)));

        // 操作卡片
        LinearLayout actionCard = makeCard();

        btnClean = new Button(this);
        btnClean.setText("一键清理本人评论");
        btnClean.setTextSize(17);
        btnClean.setTextColor(Color.WHITE);
        btnClean.setTypeface(Typeface.DEFAULT_BOLD);
        btnClean.setAllCaps(false);
        btnClean.setBackground(gradient(C_ACCENT, 14, 0));
        btnClean.setPadding(0, dp(14), 0, dp(14));
        btnClean.setOnClickListener(v -> onCleanClick());
        actionCard.addView(btnClean, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button btnRefresh = new Button(this);
        btnRefresh.setText("刷新状态");
        btnRefresh.setTextSize(13);
        btnRefresh.setTextColor(C_ACCENT);
        btnRefresh.setAllCaps(false);
        btnRefresh.setBackground(gradient(0x00000000, 12, 1, C_ACCENT));
        LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        refreshLp.topMargin = dp(10);
        btnRefresh.setOnClickListener(v -> sendStatusQuery());
        actionCard.addView(btnRefresh, refreshLp);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        try {
            if (bar.getProgressDrawable() != null) {
                bar.getProgressDrawable().setColorFilter(C_ACCENT, PorterDuff.Mode.SRC_IN);
            }
        } catch (Throwable ignored) {}
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barLp.topMargin = dp(14);
        actionCard.addView(bar, barLp);

        tvProgress = new TextView(this);
        tvProgress.setText("先打开短视频 App 的「消息 → 互动消息 → 发出的评论」向下滑一滑，再点上方按钮。");
        tvProgress.setTextSize(12);
        tvProgress.setTextColor(C_SUB);
        tvProgress.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progLp.topMargin = dp(8);
        actionCard.addView(tvProgress, progLp);

        root.addView(actionCard, cardLp(dp(19)));

        // 日志卡片
        LinearLayout logCard = makeCard();
        TextView logTitle = new TextView(this);
        logTitle.setText("操作记录");
        logTitle.setTextSize(14);
        logTitle.setTextColor(C_TEXT);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logCard.addView(logTitle);

        tvLog = new TextView(this);
        tvLog.setText("");
        tvLog.setTextSize(11);
        tvLog.setTextColor(0xFF3A3B45);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setBackground(gradient(0xFFF1F2F6, 10, 0));
        tvLog.setPadding(dp(10), dp(10), dp(10), dp(10));
        tvLog.setMinHeight(dp(160));
        tvLog.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        logLp.topMargin = dp(10);
        logCard.addView(tvLog, logLp);

        root.addView(logCard, cardLp(dp(14)));

        // 赞赏卡片
        LinearLayout donateCard = makeCard();
        TextView donateTitle = new TextView(this);
        donateTitle.setText("支持作者");
        donateTitle.setTextSize(14);
        donateTitle.setTextColor(C_TEXT);
        donateTitle.setTypeface(Typeface.DEFAULT_BOLD);
        donateCard.addView(donateTitle);

        TextView donateTip = new TextView(this);
        donateTip.setText("如果这个工具帮到了你，欢迎通过 爱发电 赞赏支持，感谢你的一杯咖啡。");
        donateTip.setTextSize(12);
        donateTip.setTextColor(C_SUB);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(6);
        donateCard.addView(donateTip, tipLp);

        Button btnDonate = new Button(this);
        btnDonate.setText("爱发电 · 赞赏支持");
        btnDonate.setTextSize(13);
        btnDonate.setTextColor(C_ACCENT);
        btnDonate.setAllCaps(false);
        btnDonate.setBackground(gradient(0x00000000, 12, 1, C_ACCENT));
        LinearLayout.LayoutParams donateLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        donateLp.topMargin = dp(10);
        btnDonate.setOnClickListener(v -> openDonate());
        donateCard.addView(btnDonate, donateLp);

        root.addView(donateCard, cardLp(dp(14)));

        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);

        recv = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                if (i == null || i.getAction() == null) return;
                if (DouyinCleanerModule.ACTION_STATE.equals(i.getAction())) onState(i);
                else if (DouyinCleanerModule.ACTION_PROGRESS.equals(i.getAction())) onProgress(i);
            }
        };
    }

    // ---------- 广播接收 ----------

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter();
        f.addAction(DouyinCleanerModule.ACTION_STATE);
        f.addAction(DouyinCleanerModule.ACTION_PROGRESS);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(recv, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(recv, f);
            }
            registered = true;
        } catch (Throwable t) {
            appendLog("初始化失败");
        }
        sendStatusQuery();
    }

    @Override
    protected void onDestroy() {
        if (registered) {
            try { unregisterReceiver(recv); } catch (Throwable ignored) {}
            registered = false;
        }
        super.onDestroy();
    }

    private void onState(Intent i) {
        int cids = i.getIntExtra("cids", 0);
        boolean ready = i.getBooleanExtra("ready", false);

        tvState.setText("● 已连接");
        tvState.setTextColor(C_OK);
        tvCid.setText(cids + " 条");
        tvReady.setText(ready ? "就绪 ✓" : "未就绪");
        tvReady.setTextColor(ready ? C_OK : C_WARN);

        String sig = cids + "|" + ready;
        if (!sig.equals(lastStateSig)) {
            lastStateSig = sig;
            appendLog("已连接 · 待清理 " + cids + " 条" + (ready ? " · 环境就绪" : ""));
        }
    }

    private void onProgress(Intent i) {
        int idx = i.getIntExtra("idx", 0);
        int total = i.getIntExtra("total", 0);
        boolean ok = i.getBooleanExtra("ok", true);
        boolean done = i.getBooleanExtra("done", false);

        bar.setMax(Math.max(total, 1));
        bar.setProgress(Math.min(idx, Math.max(total, 1)));
        if (done) {
            tvProgress.setText("清理完成：共处理 " + total + " 条");
            appendLog("全部完成 · 共 " + total + " 条");
        } else {
            tvProgress.setText("正在清理  " + idx + " / " + total);
            appendLog("[" + idx + "/" + total + "] " + (ok ? "成功" : "跳过/失败"));
        }
    }

    private void onCleanClick() {
        bar.setProgress(0);
        tvProgress.setText("已开始清理，请稍候…");
        appendLog("开始清理");
        try {
            Intent i = new Intent(DouyinCleanerModule.ACTION_DELETE);
            i.setPackage(DouyinCleanerModule.TARGET);
            sendBroadcast(i);
        } catch (Throwable t) {
            appendLog("发送失败");
        }
    }

    private void openDonate() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(DONATE_URL));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            appendLog("已打开 爱发电 赞赏页");
        } catch (Throwable t) {
            appendLog("无法打开赞赏页");
        }
    }

    private void sendStatusQuery() {        try {
            Intent i = new Intent(DouyinCleanerModule.ACTION_STATUS);
            i.setPackage(DouyinCleanerModule.TARGET);
            sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    // ---------- UI 工具 ----------

    private GradientDrawable gradient(int color, int radiusDp, int strokeDp) {
        return gradient(color, radiusDp, strokeDp, 0);
    }

    private GradientDrawable gradient(int color, int radiusDp, int strokeDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) g.setStroke(dp(strokeDp), strokeColor);
        return g;
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(gradient(C_CARD, 16, 0));
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setElevation(dp(1f));
        return card;
    }

    private LinearLayout.LayoutParams cardLp(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        return lp;
    }

    private TextView addRow(LinearLayout card, String name, String value, int valueColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));

        TextView k = new TextView(this);
        k.setText(name);
        k.setTextSize(13);
        k.setTextColor(C_SUB);
        row.addView(k, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(13);
        v.setTextColor(valueColor);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setGravity(Gravity.END);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));

        card.addView(row);
        return v;
    }

    private void appendLog(String msg) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        logBuf.append('[').append(t).append("] ").append(msg).append('\n');
        if (logBuf.length() > 4000) logBuf.delete(0, logBuf.length() - 4000);
        if (tvLog != null) tvLog.setText(logBuf.toString());
    }
}
