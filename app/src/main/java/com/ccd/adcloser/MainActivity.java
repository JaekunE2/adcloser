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
        title.setText("광고 자동닫기");
        title.setTextSize(22);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView intro = new TextView(this);
        intro.setText("화면에 뜨는 광고의 닫기(X)·건너뛰기 버튼을 백그라운드에서 자동으로 눌러 닫아줍니다.");
        intro.setPadding(0, dp(6), 0, dp(12));
        root.addView(intro);

        status = new TextView(this);
        status.setPadding(0, 0, 0, dp(8));
        root.addView(status);

        Button openAcc = new Button(this);
        openAcc.setText("접근성 설정 열기 (서비스 켜기)");
        openAcc.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(openAcc);

        Switch enabled = new Switch(this);
        enabled.setText("  작동 (광고 자동닫기 ON/OFF)");
        enabled.setTextSize(16);
        enabled.setPadding(0, dp(14), 0, dp(6));
        enabled.setChecked(prefs.getBoolean(Prefs.ENABLED, true));
        enabled.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.ENABLED, c).apply());
        root.addView(enabled);

        Switch progress = new Switch(this);
        progress.setText("  행동형 광고 자동 진행: 스와이프/탭 요구 광고를 중앙에서 눌러 진행");
        progress.setTextSize(16);
        progress.setPadding(0, dp(6), 0, dp(6));
        progress.setChecked(prefs.getBoolean(Prefs.PROGRESS, true));
        progress.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.PROGRESS, c).apply());
        root.addView(progress);

        Switch visit = new Switch(this);
        visit.setText("  멈춘 리워드 광고의 'Google Play 방문' 버튼 자동 탭 (설치 버튼은 안 누름)");
        visit.setTextSize(16);
        visit.setPadding(0, dp(6), 0, dp(6));
        visit.setChecked(prefs.getBoolean(Prefs.VISIT, true));
        visit.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.VISIT, c).apply());
        root.addView(visit);

        Switch aggressive = new Switch(this);
        aggressive.setText("  적극 모드: 글자 없는 코너 X 이미지도 탭 (오탭 가능성 ↑)");
        aggressive.setTextSize(16);
        aggressive.setPadding(0, dp(6), 0, dp(6));
        aggressive.setChecked(prefs.getBoolean(Prefs.AGGRESSIVE, false));
        aggressive.setOnCheckedChangeListener((bv, c) ->
                prefs.edit().putBoolean(Prefs.AGGRESSIVE, c).apply());
        root.addView(aggressive);

        Button report = new Button(this);
        report.setText("⚠  광고 오동작 신고 (안 닫힘 · 오탭 등)");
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
        logTitle.setText("최근 닫은 광고");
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
        clear.setText("기록 지우기");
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
        status.setText(on ? "● 접근성 서비스: 켜짐" : "○ 접근성 서비스: 꺼짐 — 아래 버튼으로 켜주세요");
        status.setTextColor(on ? 0xFF1B8A3A : 0xFFC0392B);
        countView.setText("지금까지 닫은 광고: " + prefs.getInt(Prefs.COUNT, 0) + "개");
        String log = prefs.getString(Prefs.LOG, "");
        logView.setText(TextUtils.isEmpty(log) ? "(아직 없음)" : log);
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
