package org.zeeg.zmdrop;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Прогресс скачивания прямо в приложении (не только в шторке): имя файла, полоса,
 * «12 МБ из 21 МБ», в конце — «готово» или текст ошибки. Данные шлёт DownloadService.
 */
final class DownloadPanel {
    static final String ACTION = "org.zeeg.zmdrop.DL_PROGRESS";
    static final String EXTRA_NAME = "name", EXTRA_DONE = "done", EXTRA_TOTAL = "total",
            EXTRA_STATE = "state", EXTRA_TEXT = "text";
    static final int RUNNING = 0, FINISHED = 1, FAILED = 2;

    private final Activity act;
    private final LinearLayout box;
    private final TextView title, status;
    private final ProgressBar bar;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hide = new Runnable() {
        @Override public void run() { box.setVisibility(View.GONE); }
    };
    private final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { show(i); }
    };

    static void send(Context ctx, String name, long done, long total, int state, String text) {
        ctx.sendBroadcast(new Intent(ACTION).setPackage(ctx.getPackageName())
                .putExtra(EXTRA_NAME, name).putExtra(EXTRA_DONE, done).putExtra(EXTRA_TOTAL, total)
                .putExtra(EXTRA_STATE, state).putExtra(EXTRA_TEXT, text));
    }

    DownloadPanel(Activity act, FrameLayout root) {
        this.act = act;
        box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        // прогресс живёт поверх портала, в «Манге» он тоже чёрно-белый
        boolean manga = "manga".equals(act.getSharedPreferences("zmdrop", Context.MODE_PRIVATE).getString("look_theme", ""));
        bg.setColor(manga ? 0xF2000000 : 0xF2271C2F);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), manga ? 0xFFFFFFFF : 0x26FFFFFF);
        box.setBackground(bg);
        box.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21) box.setElevation(dp(8));

        title = text(15, 0xFFF6EDF4);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        status = text(13, 0xFF9C889A);

        box.addView(title);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(10));
        bp.topMargin = dp(6);
        bp.bottomMargin = dp(4);
        box.addView(bar, bp);
        box.addView(status);
        box.setOnClickListener(v -> box.setVisibility(View.GONE));   // смахнуть касанием

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lp.setMargins(dp(10), 0, dp(10), dp(84));   // над кнопкой «Отправить»
        root.addView(box, lp);
    }

    void register() {
        act.registerReceiver(rx, new IntentFilter(ACTION));
    }

    void unregister() {
        try { act.unregisterReceiver(rx); } catch (Exception ignored) { }
    }

    private void show(Intent i) {
        int state = i.getIntExtra(EXTRA_STATE, RUNNING);
        long done = i.getLongExtra(EXTRA_DONE, 0), total = i.getLongExtra(EXTRA_TOTAL, -1);
        String text = i.getStringExtra(EXTRA_TEXT);
        ui.removeCallbacks(hide);
        box.setVisibility(View.VISIBLE);
        title.setText((state == RUNNING ? "Скачиваю: " : "") + i.getStringExtra(EXTRA_NAME));
        if (state == RUNNING) {
            bar.setVisibility(View.VISIBLE);
            if (total > 0) {
                bar.setIndeterminate(false);
                bar.setProgress((int) Math.min(1000, done * 1000 / total));
                status.setText(DownloadService.human(done) + " из " + DownloadService.human(total)
                        + " · " + (done * 100 / total) + "%");
            } else {
                bar.setIndeterminate(true);
                status.setText(done > 0 ? DownloadService.human(done) : (text != null ? text : "Подготовка…"));
            }
            status.setTextColor(0xFF9C889A);
        } else {
            bar.setIndeterminate(false);
            bar.setProgress(state == FINISHED ? 1000 : bar.getProgress());
            bar.setVisibility(state == FINISHED ? View.VISIBLE : View.GONE);
            status.setText(text);
            status.setTextColor(state == FINISHED ? 0xFF8FE3B0 : 0xFFFF8A8A);
            ui.postDelayed(hide, state == FINISHED ? 5000 : 12000);
        }
    }

    private TextView text(int sp, int color) {
        TextView t = new TextView(act);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setBackgroundColor(Color.TRANSPARENT);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }
}
