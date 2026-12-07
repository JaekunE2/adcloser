package com.ccd.adcloser;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Simple control screen: enable the accessibility service, toggle options, see what was closed. */
public class MainActivity extends Activity {

    private SharedPreferences prefs;
    private TextView status;
    private TextView logView;
    private TextView countView;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);

        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextSize(22);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView intro = new TextView(this);
        intro.setText(getString(R.string.intro));
        intro.setPadding(0, dp(6), 0, dp(12));
        root.addView(intro);

        status = new TextView(this);
        status.setPadding(0, 0, 0, dp(8));
        root.addView(status);

        Button openAcc = new Button(this);
        openAcc.setText(getString(R.string.open_accessibility));
        openAcc.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(openAcc);

        Switch enabled = new Switch(this);
        enabled.setText(getString(R.string.sw_enabled));
        enabled.setTextSize(16);
        enabled.setPadding(0, dp(14), 0, dp(6));
        enabled.setChecked(prefs.getBoolean(Prefs.ENABLED, true));
        enabled.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.ENABLED, c).apply());
        root.addView(enabled);

        Switch progress = new Switch(this);
        progress.setText(getString(R.string.sw_progress));
        progress.setTextSize(16);
        progress.setPadding(0, dp(6), 0, dp(6));
        progress.setChecked(prefs.getBoolean(Prefs.PROGRESS, true));
        progress.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.PROGRESS, c).apply());
        root.addView(progress);

        Switch visit = new Switch(this);
        visit.setText(getString(R.string.sw_visit));
        visit.setTextSize(16);
        visit.setPadding(0, dp(6), 0, dp(6));
        visit.setChecked(prefs.getBoolean(Prefs.VISIT, true));
        visit.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.VISIT, c).apply());
        root.addView(visit);

        Switch aggressive = new Switch(this);
        aggressive.setText(getString(R.string.sw_aggressive));
        aggressive.setTextSize(16);
        aggressive.setPadding(0, dp(6), 0, dp(6));
        aggressive.setChecked(prefs.getBoolean(Prefs.AGGRESSIVE, false));
        aggressive.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.AGGRESSIVE, c).apply());
        root.addView(aggressive);

        Button report = new Button(this);
        report.setText(getString(R.string.report_button));
        report.setAllCaps(false);
        report.setPadding(0, dp(10), 0, dp(10));
        report.setOnClickListener(v ->
                startActivity(new Intent(this, ReportActivity.class)));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(14);
        report.setLayoutParams(rlp);
        root.addView(report);

        countView = new TextView(this);
        countView.setPadding(0, dp(14), 0, dp(4));
        countView.setTypeface(countView.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(countView);

        TextView logTitle = new TextView(this);
        logTitle.setText(getString(R.string.recent_title));
        logTitle.setPadding(0, dp(6), 0, dp(4));
        root.addView(logTitle);

        logView = new TextView(this);
        logView.setTextSize(13);
        logView.setTextColor(Color.DKGRAY);
        logView.setBackgroundColor(0xFFF0F0F0);
        logView.setPadding(dp(10), dp(10), dp(10), dp(10));

        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220));
        sv.setLayoutParams(lp);
        sv.addView(logView);
        root.addView(sv);

        Button clear = new Button(this);
        clear.setText(getString(R.string.clear_log));
        clear.setOnClickListener(v -> {
            prefs.edit().putString(Prefs.LOG, "").putInt(Prefs.COUNT, 0).apply();
            refresh();
        });
        root.addView(clear);

        ScrollView outer = new ScrollView(this);
        outer.addView(root);
        setContentView(outer);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean on = isServiceEnabled();
        status.setText(on ? getString(R.string.status_on) : getString(R.string.status_off));
        status.setTextColor(on ? 0xFF1B8A3A : 0xFFC0392B);
        countView.setText(getString(R.string.count_label, prefs.getInt(Prefs.COUNT, 0)));
        String log = prefs.getString(Prefs.LOG, "");
        logView.setText(TextUtils.isEmpty(log) ? getString(R.string.log_empty) : log);
    }

    private boolean isServiceEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(flat)) return false;
        String me = getPackageName() + "/" + AdCloserService.class.getName();
        String me2 = getPackageName() + "/.AdCloserService";
        return flat.contains(me) || flat.contains(me2);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
