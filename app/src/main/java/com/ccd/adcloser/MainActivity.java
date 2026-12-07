package com.ccd.adcloser;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Touch VPN-style control screen: a big central shield "connect" button for protection on/off,
 * with a spring press, a breathing ring when protected, and smooth state fades (effect design
 * drafted by GPT, tuned to the app's blue palette). All behavior is unchanged.
 */
public class MainActivity extends Activity {

    private static final int C_BG     = 0xFFF4F6F9;
    private static final int C_CARD   = 0xFFFFFFFF;
    private static final int C_TEXT   = 0xFF1F2937;
    private static final int C_SUB    = 0xFF6B7280;
    private static final int C_LINE   = 0xFFE5E7EB;
    private static final int C_BLUE   = 0xFF1E88E5;
    private static final int C_BLUE2  = 0xFF1565C0;

    // hero button face colors by state
    private static final int FACE_PROTECTED = 0xFF0E5FAE;
    private static final int FACE_PAUSED    = 0xFF2E6CA6;
    private static final int FACE_OFF       = 0xFF3E6C98;
    private static final int RING_CYAN      = 0xFF9CF5FF;

    private static final int ST_OFF = 0, ST_PAUSED = 1, ST_PROTECTED = 2;

    private SharedPreferences prefs;
    private ShieldButton heroBtn;
    private ImageView heroIcon;
    private View ring;
    private TextView heroState;
    private TextView heroSub;
    private TextView countView;
    private TextView logView;

    // effect state
    private GradientDrawable face;
    private ValueAnimator breath, transition;
    private int faceColor = FACE_OFF;
    private float iconAlpha = 0.62f;
    private float ringStrength = 0f;
    private float breathAlpha = 0.30f;
    private int shownState = -1;

    /** Big shield button with a spring press (scale down on press, overshoot back). */
    private static class ShieldButton extends FrameLayout {
        ShieldButton(Context c) { super(c); setClickable(true); setFocusable(true); }
        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            boolean down = isPressed() && isEnabled();
            animate().cancel();
            animate().scaleX(down ? 0.97f : 1f).scaleY(down ? 0.97f : 1f)
                    .setDuration(down ? 90 : 240)
                    .setInterpolator(down ? new DecelerateInterpolator() : new OvershootInterpolator(0.65f))
                    .start();
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);

        ScrollView outer = new ScrollView(this);
        outer.setBackgroundColor(C_BG);
        outer.setVerticalScrollBarEnabled(false);
        outer.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, dp(24));
        outer.addView(root);

        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextSize(22);
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(4), 0, 0, dp(14));
        root.addView(title);

        // ── Hero card (blue gradient, big shield button) ────────
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable hb = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{C_BLUE, C_BLUE2});
        hb.setCornerRadius(dp(22));
        hero.setBackground(hb);
        hero.setPadding(dp(20), dp(28), dp(20), dp(28));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(14);
        hero.setLayoutParams(hlp);
        if (Build.VERSION.SDK_INT >= 21) hero.setElevation(dp(3));

        heroBtn = new ShieldButton(this);
        int ringSize = dp(176);
        heroBtn.setLayoutParams(new LinearLayout.LayoutParams(ringSize, ringSize));

        // breathing ring (decorative, behind the shield)
        ring = new View(this);
        GradientDrawable outline = new GradientDrawable();
        outline.setShape(GradientDrawable.OVAL);
        outline.setColor(Color.TRANSPARENT);
        outline.setStroke(dp(2), RING_CYAN);
        ring.setBackground(outline);
        ring.setAlpha(0f);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        rlp.setMargins(dp(6), dp(6), dp(6), dp(6));
        heroBtn.addView(ring, rlp);

        // face disc
        face = new GradientDrawable();
        face.setShape(GradientDrawable.OVAL);
        face.setColor(faceColor);

        heroIcon = new ImageView(this);
        heroIcon.setImageResource(R.drawable.ic_shield);
        heroIcon.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        heroIcon.setBackground(face);
        heroIcon.setAlpha(iconAlpha);
        int icSize = dp(132);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(icSize, icSize, Gravity.CENTER);
        heroIcon.setPadding(dp(30), dp(30), dp(30), dp(30));
        heroIcon.setLayoutParams(ilp);
        heroBtn.addView(heroIcon);
        heroBtn.setOnClickListener(v -> onHeroTap());
        hero.addView(heroBtn);

        heroState = new TextView(this);
        heroState.setTextSize(20);
        heroState.setTypeface(Typeface.DEFAULT_BOLD);
        heroState.setTextColor(Color.WHITE);
        heroState.setGravity(Gravity.CENTER);
        heroState.setPadding(0, dp(18), 0, dp(2));
        hero.addView(heroState);

        heroSub = new TextView(this);
        heroSub.setTextSize(13);
        heroSub.setTextColor(0xCCFFFFFF);
        heroSub.setGravity(Gravity.CENTER);
        hero.addView(heroSub);

        root.addView(hero);

        // ── Stat card ───────────────────────────────────────────
        LinearLayout statCard = card(root);
        TextView statLbl = new TextView(this);
        statLbl.setText(getString(R.string.stat_closed));
        statLbl.setTextSize(13);
        statLbl.setTextColor(C_SUB);
        statCard.addView(statLbl);
        countView = new TextView(this);
        countView.setTextSize(30);
        countView.setTypeface(Typeface.DEFAULT_BOLD);
        countView.setTextColor(C_BLUE2);
        statCard.addView(countView);

        // ── Settings card ───────────────────────────────────────
        LinearLayout setCard = card(root);
        label(setCard, getString(R.string.settings_title));
        switchRow(setCard, getString(R.string.sw_enabled), Prefs.ENABLED, true, true);
        divider(setCard);
        switchRow(setCard, getString(R.string.sw_progress), Prefs.PROGRESS, true, false);
        divider(setCard);
        switchRow(setCard, getString(R.string.sw_visit), Prefs.VISIT, true, false);
        divider(setCard);
        switchRow(setCard, getString(R.string.sw_aggressive), Prefs.AGGRESSIVE, false, false);

        // ── Report button ───────────────────────────────────────
        TextView report = accentButton(getString(R.string.report_button));
        report.setOnClickListener(v -> startActivity(new Intent(this, ReportActivity.class)));
        root.addView(report);

        // ── Recent log card ─────────────────────────────────────
        LinearLayout logCard = card(root);
        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView logTitle = new TextView(this);
        logTitle.setText(getString(R.string.recent_title));
        logTitle.setTextSize(13);
        logTitle.setTextColor(C_TEXT);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logHead.addView(logTitle);
        TextView clear = new TextView(this);
        clear.setText(getString(R.string.clear_log));
        clear.setTextSize(13);
        clear.setTextColor(C_BLUE);
        clear.setPadding(dp(10), dp(4), dp(4), dp(4));
        clear.setOnClickListener(v -> {
            prefs.edit().putString(Prefs.LOG, "").putInt(Prefs.COUNT, 0).apply();
            refresh();
        });
        logHead.addView(clear);
        logCard.addView(logHead);

        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextColor(C_SUB);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setBackgroundColor(0xFFF8F9FB);
        logView.setPadding(dp(10), dp(10), dp(10), dp(10));
        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(180));
        svlp.topMargin = dp(8);
        sv.setLayoutParams(svlp);
        sv.addView(logView);
        logCard.addView(sv);

        // breathing animator (runs only while protected + visible)
        breath = ValueAnimator.ofFloat(0.30f, 0.65f);
        breath.setDuration(2400);
        breath.setRepeatCount(ValueAnimator.INFINITE);
        breath.setRepeatMode(ValueAnimator.REVERSE);
        breath.setInterpolator(new AccelerateDecelerateInterpolator());
        breath.addUpdateListener(a -> { breathAlpha = (float) a.getAnimatedValue(); updateRing(); });

        setContentView(outer);
    }

    private void onHeroTap() {
        if (!isServiceEnabled()) {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        boolean on = !prefs.getBoolean(Prefs.ENABLED, true);
        prefs.edit().putBoolean(Prefs.ENABLED, on).apply();
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (breath != null) breath.cancel();
        if (transition != null) transition.cancel();
    }

    private void refresh() {
        boolean granted = isServiceEnabled();
        boolean on = prefs.getBoolean(Prefs.ENABLED, true);
        int state = !granted ? ST_OFF : (on ? ST_PROTECTED : ST_PAUSED);
        showState(state);
        countView.setText(String.valueOf(prefs.getInt(Prefs.COUNT, 0)));
        String log = prefs.getString(Prefs.LOG, "");
        logView.setText(TextUtils.isEmpty(log) ? getString(R.string.log_empty) : log);
    }

    private void updateRing() { if (ring != null) ring.setAlpha(ringStrength * breathAlpha); }

    private void showState(int state) {
        heroState.setText(getString(state == ST_PROTECTED ? R.string.state_protected
                : state == ST_PAUSED ? R.string.state_paused : R.string.state_off));
        heroSub.setText(getString(state == ST_PROTECTED ? R.string.state_protected_sub
                : state == ST_PAUSED ? R.string.state_paused_sub : R.string.state_off_sub));
        if (state == shownState) return;
        shownState = state;

        boolean active = state == ST_PROTECTED;
        if (active) { if (!breath.isStarted()) breath.start(); }
        else breath.cancel();

        final int targetColor = active ? FACE_PROTECTED : state == ST_PAUSED ? FACE_PAUSED : FACE_OFF;
        final float targetIcon = active ? 1f : state == ST_PAUSED ? 0.82f : 0.62f;
        final float targetRing = active ? 1f : 0f;
        final int fromColor = faceColor;
        final float fromIcon = iconAlpha, fromRing = ringStrength;
        final ArgbEvaluator colors = new ArgbEvaluator();

        if (transition != null) transition.cancel();
        transition = ValueAnimator.ofFloat(0f, 1f);
        transition.setDuration(220);
        transition.setInterpolator(new DecelerateInterpolator());
        transition.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            faceColor = (int) colors.evaluate(t, fromColor, targetColor);
            iconAlpha = fromIcon + (targetIcon - fromIcon) * t;
            ringStrength = fromRing + (targetRing - fromRing) * t;
            face.setColor(faceColor);
            heroIcon.setAlpha(iconAlpha);
            updateRing();
        });
        transition.start();
    }

    // ── UI helpers ──────────────────────────────────────────────

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), C_LINE);
        c.setBackground(bg);
        int p = dp(16);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        if (Build.VERSION.SDK_INT >= 21) c.setElevation(dp(1));
        parent.addView(c);
        return c;
    }

    private void label(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(C_TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(6));
        parent.addView(t);
    }

    private void divider(LinearLayout parent) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        v.setBackgroundColor(C_LINE);
        parent.addView(v);
    }

    private void switchRow(LinearLayout parent, String text, final String key,
                           boolean def, final boolean refreshOnChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        TextView t = new TextView(this);
        t.setText(text.trim());
        t.setTextSize(15);
        t.setTextColor(C_TEXT);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        Switch sw = new Switch(this);
        sw.setChecked(prefs.getBoolean(key, def));
        sw.setOnCheckedChangeListener((bv, c) -> {
            prefs.edit().putBoolean(key, c).apply();
            if (refreshOnChange) refresh();
        });
        row.addView(sw);
        parent.addView(row);
    }

    private TextView accentButton(String text) {
        TextView bt = new TextView(this);
        bt.setText(text);
        bt.setTextSize(15);
        bt.setTypeface(Typeface.DEFAULT_BOLD);
        bt.setGravity(Gravity.CENTER);
        bt.setTextColor(C_BLUE2);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFEAF2FD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0xFFBBD6F5);
        bt.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.bottomMargin = dp(12);
        bt.setLayoutParams(lp);
        bt.setClickable(true);
        return bt;
    }

    private boolean isServiceEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(flat)) return false;
        String me = getPackageName() + "/" + AdCloserService.class.getName();
        String me2 = getPackageName() + "/.AdCloserService";
        return flat.contains(me) || flat.contains(me2);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
