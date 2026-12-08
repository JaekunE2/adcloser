package com.ccd.adcloser;

import android.animation.AnimatorSet;
import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.StateListAnimator;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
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

    // hero button face colors by state — blue while protecting, grey when paused/off
    private static final int FACE_PROTECTED = 0xFF0E5FAE;
    private static final int FACE_PAUSED    = 0xFF8A94A0;
    private static final int FACE_OFF       = 0xFFAEB6BF;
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
    private LinearLayout excludeBody;

    // effect state
    private GradientDrawable face;
    private ValueAnimator breath, transition;
    private int faceColor = FACE_OFF;
    private float iconAlpha = 0.62f;
    private float ringStrength = 0f;
    private float breathAlpha = 0.30f;
    private int shownState = -1;

    // GPT-designed micro-interactions
    private View pulseRing;
    private EdgeWaveView edgeWave;
    private android.animation.ObjectAnimator waveAnim;
    private AnimatorSet pulse;
    private ValueAnimator counter;
    private int displayedCount = -1;
    private int targetCount = -1;
    private Switch enabledSwitch;
    private boolean syncing = false;   // guard: syncing the ENABLED switch from the hero toggle
    private LinearLayout updateBanner; // "new version available" bar (hidden until a check finds one)
    private TextView updateText;

    /** Big shield button; the spring press is driven by a StateListAnimator (see installPress). */
    private static class ShieldButton extends FrameLayout {
        ShieldButton(Context c) { super(c); setClickable(true); setFocusable(true); }
    }

    /**
     * A bright "wave" segment that travels around the shield's rim while protecting. A ring drawn with a
     * SweepGradient (mostly transparent with one luminous arc); rotating the view sends the arc along the edge.
     */
    private static class EdgeWaveView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float stroke;
        EdgeWaveView(Context c, float strokeW) {
            super(c);
            stroke = strokeW;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(strokeW);
            paint.setStrokeCap(Paint.Cap.ROUND);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            // one luminous arc riding on a transparent ring; rotation animates it around the rim.
            // same hue (RING_CYAN) with rising alpha toward the head, fading to transparent at the seam.
            int rgb = RING_CYAN & 0x00FFFFFF;
            int clear = rgb;                 // alpha 0
            int mid   = 0x559CF5FF;          // ~33%
            int bright = RING_CYAN;          // full
            int[] colors = { clear, clear, mid, bright, clear };
            float[] pos  = { 0f, 0.70f, 0.88f, 0.97f, 1f };
            paint.setShader(new SweepGradient(w / 2f, h / 2f, colors, pos));
        }
        @Override protected void onDraw(Canvas cv) {
            float pad = stroke;
            cv.drawOval(pad, pad, getWidth() - pad, getHeight() - pad, paint);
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

        // ── Update banner (hidden until a GitHub Releases check finds a newer version) ──
        updateBanner = new LinearLayout(this);
        updateBanner.setOrientation(LinearLayout.HORIZONTAL);
        updateBanner.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable ub = new GradientDrawable();
        ub.setColor(0xFF0E7A5F);                 // calm green = "something good is available"
        ub.setCornerRadius(dp(14));
        updateBanner.setBackground(ub);
        updateBanner.setForeground(ripple(null, null, 0x33FFFFFF));
        int ubp = dp(14);
        updateBanner.setPadding(ubp, dp(12), ubp, dp(12));
        updateText = new TextView(this);
        updateText.setTextColor(0xFFFFFFFF);
        updateText.setTextSize(14);
        updateText.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams utlp =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        updateBanner.addView(updateText, utlp);
        TextView utGo = new TextView(this);
        utGo.setText(getString(R.string.update_action));
        utGo.setTextColor(0xFFFFFFFF);
        utGo.setTextSize(14);
        utGo.setTypeface(Typeface.DEFAULT_BOLD);
        updateBanner.addView(utGo);
        updateBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams ublp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ublp.bottomMargin = dp(14);
        root.addView(updateBanner, ublp);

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

        // edge wave (a bright arc that travels around the shield rim while protecting)
        edgeWave = new EdgeWaveView(this, dp(3));
        edgeWave.setAlpha(0f);
        int waveSize = dp(150);
        heroBtn.addView(edgeWave, new FrameLayout.LayoutParams(waveSize, waveSize, Gravity.CENTER));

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

        // success pulse ring (separate from the breathing ring), behind the face
        pulseRing = new View(this);
        GradientDrawable pd = new GradientDrawable();
        pd.setShape(GradientDrawable.OVAL);
        pd.setColor(Color.TRANSPARENT);
        pd.setStroke(dp(2), RING_CYAN);
        pulseRing.setBackground(pd);
        pulseRing.setAlpha(0f);
        pulseRing.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        heroBtn.addView(pulseRing, 0, new FrameLayout.LayoutParams(dp(164), dp(164), Gravity.CENTER));

        // circular ripple over the shield face, spring press, soft shadow
        Drawable faceMask = new InsetDrawable(shape(Color.WHITE, 0, true), dp(22));
        heroBtn.setForeground(ripple(null, faceMask, 0x38FFFFFF));
        heroBtn.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline out) {
                int inset = dp(22);
                out.setOval(inset, inset, v.getWidth() - inset, v.getHeight() - inset);
            }
        });
        heroBtn.setElevation(dp(2));
        installPress(heroBtn, 0.97f, 4f);
        heroBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            onHeroTap();
        });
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

        // ── Excluded-apps card (fixes "taps a non-ad button in app X") ──
        LinearLayout exCard = card(root);
        label(exCard, getString(R.string.exclude_title));
        TextView exHint = new TextView(this);
        exHint.setText(getString(R.string.exclude_hint));
        exHint.setTextSize(12);
        exHint.setTextColor(C_SUB);
        exHint.setPadding(0, 0, 0, dp(8));
        exCard.addView(exHint);
        excludeBody = new LinearLayout(this);
        excludeBody.setOrientation(LinearLayout.VERTICAL);
        exCard.addView(excludeBody);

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

        // one-time staggered entrance (not on rotation/restore or on refresh)
        if (b == null) enterCards(hero, statCard, setCard, exCard, report, logCard);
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
        if (waveAnim != null) waveAnim.cancel();
        if (pulse != null) pulse.cancel();
        if (counter != null) {
            counter.cancel();
            if (targetCount >= 0) { displayedCount = targetCount; countView.setText(String.valueOf(targetCount)); }
        }
    }

    private void refresh() {
        boolean granted = isServiceEnabled();
        boolean on = prefs.getBoolean(Prefs.ENABLED, true);
        int state = !granted ? ST_OFF : (on ? ST_PROTECTED : ST_PAUSED);
        showState(state);
        if (enabledSwitch != null && enabledSwitch.isChecked() != on) {
            syncing = true; enabledSwitch.setChecked(on); syncing = false;
        }
        showCount(prefs.getInt(Prefs.COUNT, 0));
        String log = prefs.getString(Prefs.LOG, "");
        logView.setText(TextUtils.isEmpty(log) ? getString(R.string.log_empty) : log);
        buildExcludeCard();
        checkForUpdate(false);
    }

    // ── Auto-update (public GitHub Releases; opens the release page in the browser) ──

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) { return "0"; }
    }

    private void checkForUpdate(boolean force) {
        UpdateChecker.check(this, appVersion(), force, (newVersion, url) -> {
            if (updateBanner == null) return;
            updateText.setText(getString(R.string.update_available, newVersion));
            updateBanner.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception ignored) { }
            });
            if (updateBanner.getVisibility() != View.VISIBLE) {
                updateBanner.setVisibility(View.VISIBLE);
                updateBanner.setAlpha(0f);
                updateBanner.animate().alpha(1f).setDuration(260).start();
            }
        });
    }

    // ── Excluded apps ───────────────────────────────────────────

    private java.util.List<String> getList(String key) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        String s = prefs.getString(key, "");
        if (!TextUtils.isEmpty(s)) for (String p : s.split("\n")) {
            String t = p.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    private void setExcluded(java.util.List<String> list) {
        prefs.edit().putString(Prefs.EXCLUDE, TextUtils.join("\n", list)).apply();
    }

    /** A readable label for a package: the app's display name if installed, else the package name. */
    private String appLabel(String pkg) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) { return pkg; }
    }

    private void buildExcludeCard() {
        if (excludeBody == null) return;
        excludeBody.removeAllViews();
        java.util.List<String> excluded = getList(Prefs.EXCLUDE);
        java.util.List<String> acted = getList(Prefs.ACTED);

        // Currently excluded apps (with a "해제/Remove" action).
        if (excluded.isEmpty()) {
            TextView none = new TextView(this);
            none.setText(getString(R.string.exclude_none));
            none.setTextSize(13);
            none.setTextColor(C_SUB);
            none.setPadding(0, dp(2), 0, dp(6));
            excludeBody.addView(none);
        } else {
            for (final String pkg : excluded) {
                excludeBody.addView(appRow(pkg, getString(R.string.exclude_remove), false, v -> {
                    java.util.List<String> cur = getList(Prefs.EXCLUDE);
                    cur.remove(pkg);
                    setExcluded(cur);
                    refresh();
                }));
            }
        }

        divider(excludeBody);

        // Recently-acted apps the user can exclude in one tap (excludes the already-excluded ones).
        TextView head = new TextView(this);
        head.setText(getString(R.string.exclude_recent));
        head.setTextSize(12);
        head.setTextColor(C_SUB);
        head.setPadding(0, dp(8), 0, dp(4));
        excludeBody.addView(head);

        boolean any = false;
        for (final String pkg : acted) {
            if (excluded.contains(pkg)) continue;
            any = true;
            excludeBody.addView(appRow(pkg, getString(R.string.exclude_add), true, v -> {
                java.util.List<String> cur = getList(Prefs.EXCLUDE);
                if (!cur.contains(pkg)) cur.add(pkg);
                setExcluded(cur);
                refresh();
            }));
        }
        if (!any) {
            TextView none = new TextView(this);
            none.setText(getString(R.string.exclude_acted_none));
            none.setTextSize(13);
            none.setTextColor(C_SUB);
            none.setPadding(0, dp(2), 0, dp(2));
            excludeBody.addView(none);
        }
    }

    /** One row: app name + package, with an accent/plain action button on the right. */
    private LinearLayout appRow(String pkg, String action, boolean accent, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView name = new TextView(this);
        name.setText(appLabel(pkg));
        name.setTextSize(14);
        name.setTextColor(C_TEXT);
        texts.addView(name);
        TextView sub = new TextView(this);
        sub.setText(pkg);
        sub.setTextSize(11);
        sub.setTextColor(C_SUB);
        texts.addView(sub);
        row.addView(texts);

        TextView btn = new TextView(this);
        btn.setText(action);
        btn.setTextSize(13);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setTextColor(accent ? C_BLUE2 : C_SUB);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(accent ? 0xFFEAF2FD : 0xFFF1F3F6);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), accent ? 0xFFBBD6F5 : C_LINE);
        btn.setBackground(bg);
        btn.setPadding(dp(16), dp(8), dp(16), dp(8));
        btn.setClickable(true);
        btn.setOnClickListener(onClick);
        row.addView(btn);
        return row;
    }

    private void updateRing() { if (ring != null) ring.setAlpha(ringStrength * breathAlpha); }

    private void showState(int state) {
        heroState.setText(getString(state == ST_PROTECTED ? R.string.state_protected
                : state == ST_PAUSED ? R.string.state_paused : R.string.state_off));
        heroSub.setText(getString(state == ST_PROTECTED ? R.string.state_protected_sub
                : state == ST_PAUSED ? R.string.state_paused_sub : R.string.state_off_sub));

        boolean active = state == ST_PROTECTED;
        // breath + edge wave start/stop run BEFORE the same-state early return, so onResume re-arms them
        // after onPause cancelled them (otherwise returning to a still-protected screen stays static).
        if (active) { if (!breath.isStarted()) breath.start(); startEdgeWave(); }
        else { breath.cancel(); stopEdgeWave(); }

        if (state == shownState) return;
        int previous = shownState;
        shownState = state;

        // success pulse only on a real transition into Protected (not the very first layout)
        if (pulse != null) pulse.cancel();
        if (pulseRing != null) pulseRing.setAlpha(0f);
        if (active && previous != -1) playSuccessPulse();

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
        row.setPadding(dp(8), dp(10), dp(8), dp(10));
        row.setMinimumHeight(dp(56));
        TextView t = new TextView(this);
        t.setText(text.trim());
        t.setTextSize(15);
        t.setTextColor(C_TEXT);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        final Switch sw = new Switch(this);
        sw.setChecked(prefs.getBoolean(key, def));
        sw.setContentDescription(text.trim());
        row.addView(sw);

        // whole-row ripple + a soft colour flash when toggled (GPT-designed)
        final GradientDrawable rowFill = shape(Color.WHITE, dp(10), false);
        row.setBackground(ripple(rowFill, shape(Color.WHITE, dp(10), false), 0x183B82F6));
        row.setClickable(true);
        row.setOnClickListener(v -> sw.toggle());

        final ValueAnimator[] flash = { null };
        final int[] current = { Color.WHITE };
        sw.setOnCheckedChangeListener((bv, c) -> {
            if (syncing) return;   // programmatic sync from the hero toggle — don't re-save or flash
            prefs.edit().putBoolean(key, c).apply();
            if (refreshOnChange) refresh();
            if (flash[0] != null) flash[0].cancel();
            int tint = c ? 0xFFE7F2FF : 0xFFF0F2F5;
            flash[0] = ValueAnimator.ofObject(new ArgbEvaluator(), current[0], tint, Color.WHITE);
            flash[0].setDuration(260);
            flash[0].addUpdateListener(a -> { current[0] = (int) a.getAnimatedValue(); rowFill.setColor(current[0]); });
            flash[0].start();
        });
        if (Prefs.ENABLED.equals(key)) enabledSwitch = sw;
        parent.addView(row);
    }

    private TextView accentButton(String text) {
        TextView bt = new TextView(this);
        bt.setText(text);
        bt.setTextSize(15);
        bt.setTypeface(Typeface.DEFAULT_BOLD);
        bt.setGravity(Gravity.CENTER);
        bt.setTextColor(C_BLUE2);
        GradientDrawable normal = shape(0xFFEAF2FD, dp(14), false);
        normal.setStroke(dp(1), 0xFFBBD6F5);
        GradientDrawable pressed = shape(0xFFDCEAFF, dp(14), false);
        pressed.setStroke(dp(1), 0xFFA8C9F1);
        StateListDrawable tones = new StateListDrawable();
        tones.addState(new int[]{android.R.attr.state_pressed}, pressed);
        tones.addState(new int[]{}, normal);
        bt.setBackground(ripple(tones, shape(Color.WHITE, dp(14), false), 0x203B82F6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.bottomMargin = dp(12);
        bt.setLayoutParams(lp);
        bt.setClickable(true);
        installPress(bt, 0.985f, 0f);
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

    // ── effect helpers (GPT-designed) ───────────────────────────

    private GradientDrawable shape(int color, float radius, boolean oval) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        if (oval) d.setShape(GradientDrawable.OVAL);
        else d.setCornerRadius(radius);
        return d;
    }

    private RippleDrawable ripple(Drawable content, Drawable mask, int color) {
        return new RippleDrawable(ColorStateList.valueOf(color), content, mask);
    }

    private AnimatorSet pressFrame(View v, float scale, float z, long ms, TimeInterpolator curve) {
        AnimatorSet a = new AnimatorSet();
        a.playTogether(
                ObjectAnimator.ofFloat(v, View.SCALE_X, scale),
                ObjectAnimator.ofFloat(v, View.SCALE_Y, scale),
                ObjectAnimator.ofFloat(v, View.TRANSLATION_Z, dp(1) * z));
        a.setDuration(ms);
        a.setInterpolator(curve);
        return a;
    }

    /** Spring press via a StateListAnimator: scale down on press, overshoot back; survives cancel/scroll. */
    private void installPress(View v, float downScale, float restingZ) {
        StateListAnimator states = new StateListAnimator();
        states.addState(new int[]{android.R.attr.state_enabled, android.R.attr.state_pressed},
                pressFrame(v, downScale, 0, 85, new DecelerateInterpolator()));
        states.addState(new int[]{android.R.attr.state_enabled},
                pressFrame(v, 1f, restingZ, 240, new OvershootInterpolator(0.65f)));
        states.addState(new int[]{}, pressFrame(v, 1f, 0, 0, new LinearInterpolator()));
        v.setStateListAnimator(states);
        v.setClickable(true);
        v.setFocusable(true);
    }

    private void startEdgeWave() {
        if (edgeWave == null) return;
        boolean anim = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        edgeWave.animate().alpha(1f).setDuration(260).start();
        if (!anim) { edgeWave.setRotation(0f); return; }
        if (waveAnim == null) {
            waveAnim = ObjectAnimator.ofFloat(edgeWave, View.ROTATION, 0f, 360f);
            waveAnim.setDuration(2600);
            waveAnim.setInterpolator(new LinearInterpolator());
            waveAnim.setRepeatCount(ValueAnimator.INFINITE);
            waveAnim.setRepeatMode(ValueAnimator.RESTART);
        }
        if (!waveAnim.isStarted()) waveAnim.start();
    }

    private void stopEdgeWave() {
        if (edgeWave != null) edgeWave.animate().alpha(0f).setDuration(220).start();
        if (waveAnim != null) waveAnim.cancel();
    }

    private void playSuccessPulse() {
        if (pulseRing == null) return;
        if (pulse != null) pulse.cancel();
        pulse = new AnimatorSet();
        pulse.playTogether(
                ObjectAnimator.ofFloat(pulseRing, View.SCALE_X, .82f, 1.06f, 1f),
                ObjectAnimator.ofFloat(pulseRing, View.SCALE_Y, .82f, 1.06f, 1f),
                ObjectAnimator.ofFloat(pulseRing, View.ALPHA, 0f, .9f, .45f, 0f));
        pulse.setDuration(420);
        pulse.setInterpolator(new AccelerateDecelerateInterpolator());
        pulse.start();
    }

    private void enterCards(View... cards) {
        boolean animate = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        for (int i = 0; i < cards.length; i++) {
            View card = cards[i];
            if (card == null) continue;
            if (!animate) { card.setAlpha(1f); card.setTranslationY(0f); continue; }
            card.setAlpha(0f);
            card.setTranslationY(dp(12));
            card.animate().alpha(1f).translationY(0f)
                    .setStartDelay(i * 45L)
                    .setDuration(280)
                    .setInterpolator(new DecelerateInterpolator(1.8f))
                    .start();
        }
    }

    /** Count up from the currently shown value; instant on first show, reset, or a decrease. */
    private void showCount(int next) {
        if (next == targetCount) return;
        targetCount = next;
        if (counter != null) counter.cancel();
        boolean animate = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        if (displayedCount < 0 || next <= displayedCount || !animate) {
            displayedCount = next;
            countView.setText(String.valueOf(next));
            return;
        }
        counter = ValueAnimator.ofInt(displayedCount, next);
        counter.setDuration(320);
        counter.setInterpolator(new DecelerateInterpolator());
        counter.addUpdateListener(a -> {
            int value = (int) a.getAnimatedValue();
            if (value == displayedCount) return;
            displayedCount = value;
            countView.setText(String.valueOf(value));
        });
        counter.start();
    }
}
