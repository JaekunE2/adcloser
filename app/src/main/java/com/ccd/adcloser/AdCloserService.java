package com.ccd.adcloser;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Watches the screen and taps the close (X) / skip button of ad overlays.
 *
 * Anti-fake-X design: many ads paint a decoy X inside the ad creative (tapping it opens the ad),
 * while the real close is a native button at the screen edge (often with a "닫기/Close" description).
 *  - A node whose text/description is a close WORD (닫기, 건너뛰기, close, skip, 다시 보지 않기 …) is trusted.
 *  - A bare X GLYPH is tapped only when it is NOT inside a WebView/image ad view AND sits in a screen corner.
 *  - If the only X is inside the ad creative, we do nothing and wait for the real close to appear.
 * It never taps install/download/reward (ad-click) buttons or the system UI.
 *
 * Action-required ads: some reward ads make you go to Google Play and come back, or run a countdown,
 * before the real close appears — often WITHOUT firing a new accessibility event. So besides reacting to
 * events, we re-scan the active window on a short timer for a while after any screen change (pollUntil),
 * so a close/skip that shows up late still gets tapped automatically. We still never tap the CTA, so an
 * ad that truly requires an install/visit is left for the user; the moment a close becomes available we take it.
 */
public class AdCloserService extends AccessibilityService {

    // Bare close glyphs (visual X). Trusted only when native + in a screen corner (anti decoy).
    private static final String[] GLYPHS = { "x", "✕", "✖", "×", "⨉", "╳", "✗", "✘", "❌", "⊗" };
    // Close WORDS — matched as an exact label; trusted (a real close/skip label, rarely faked via a11y text).
    private static final String[] WORD_EXACT = {
            "닫기", "창 닫기", "광고 닫기", "✕ 닫기", "close", "close ad", "skip", "skip ad", "dismiss",
            "건너뛰기", "광고 건너뛰기", "나중에", "다음에", "안함", "안 함", "no thanks", "no, thanks",
            "그만보기", "그만 보기", "오늘 그만보기", "오늘 그만 보기", "maybe later", "later", "not now"
    };
    // Distinctive close phrases, safe even inside a longer label (action-required dismiss banners).
    private static final String[] WORD_CONTAINS = {
            "건너뛰기", "광고 닫기", "광고 건너뛰기", "skip ad", "close ad",
            "보지 않기", "보지않기", "그만보기", "그만 보기", "maybe later", "안 볼래요", "안볼래요"
    };
    // Never tap a node whose text/desc contains one of these — ad call-to-action traps.
    private static final String[] BLOCK_CONTAINS = {
            "설치", "install", "다운로드", "download", "받기", "무료", "자세히", "더보기",
            "learn more", "열기", "open", "실행", "play", "구독", "subscribe", "구매", "buy",
            "get it", "install now", "리뷰", "평점", "확인", "ok", "allow", "허용", "동의", "보상"
    };
    private static final String[] IGNORE_PKG = { "com.android.systemui", "com.ccd.adcloser" };

    // ---- action-required (playable) ad detection ----
    // These make the ad a "do something first" screen: we nudge it so the real close/CTA appears.
    private static final String[] HINT_SWIPE = { "스와이프", "드래그", "밀어", "당겨", "이동하여", "밀기", "swipe", "drag" };
    private static final String[] HINT_TAP = { "탭하여", "탭 하여", "터치하여", "눌러서 시작", "두 번 탭", "두번 탭",
            "tap to", "tap here", "tap now", "클릭하여" };
    private static final String[] HINT_ADCTA = { "google play", "app store", "앱스토어", "지금 플레이", "지금 설치",
            "설치하고", "광고를 끝까지", "play 스토어", "플레이 스토어" };

    private static final int NONE = 0, WORD = 1, GLYPH = 2;
    // A real close/skip label is short. Longer text (a sentence that merely mentions "건너뛰기") is not a button.
    private static final int MAX_LABEL = 24;

    // Keep re-scanning for this long after any screen change, to catch a late/returning close button.
    private static final long POLL_WINDOW_MS = 14000;
    private static final long POLL_MS = 1100;

    private SharedPreferences prefs;
    private long lastRun = 0L, lastTapAt = 0L;
    private int lastTapCx = -9999, lastTapCy = -9999;
    private int sameSpotAttempts = 0;   // how many times in a row we tapped (nearly) the same close

    private long lastNudgeAt = 0L;      // last time we nudged a playable ad along
    private int nudgeCount = 0;         // nudges in the current ad session (capped so we don't flail forever)
    private String lastNudgePkg = "";
    // flags gathered during a scan pass, used to decide whether the screen is an action-required ad
    private boolean fWeb, fAdCta, fSwipe, fTap;

    // auto-return from the Play Store when an ad dumped us there and it got stuck
    private static final String PLAY_PKG = "com.android.vending";
    private static final long AD_RECENT_MS = 45000;   // only treat Play as ad-induced if we just saw an ad
    private static final long PLAY_DWELL_MS = 3500;   // let the store "visit" register before going back
    private static final long BACK_GAP_MS = 2000;
    private static final int MAX_BACK = 4;
    private long adSeenAt = 0L;         // last time an ad screen was on top
    // Coalesce the "ad closed" signal: retries on the same ad (we may tap close 2-3x) count once.
    private static final long COALESCE_MS = 10000;
    private long lastClosedAt = 0L;
    private String lastClosedPkg = "";
    private long playEnteredAt = 0L;    // when the Play Store came to the front
    private long lastBackAt = 0L;
    private int backAttempts = 0;
    private String lastPkg = "";
    private final SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    private Handler handler;
    private Runnable poller;
    private volatile boolean polling = false;
    private volatile long pollUntil = 0L;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);
        handler = new Handler(Looper.getMainLooper());
        poller = new Runnable() {
            @Override public void run() {
                if (prefs != null && prefs.getBoolean(Prefs.ENABLED, true)
                        && SystemClock.uptimeMillis() < pollUntil) {
                    try { runDetection(null); } catch (Exception ignored) { }
                    handler.postDelayed(this, POLL_MS);
                } else {
                    polling = false;   // sleep until the next screen change wakes us
                }
            }
        };
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (prefs == null) prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(Prefs.ENABLED, true)) return;

        // Any screen change means an ad may be (dis)appearing soon — keep watching for a while.
        pollUntil = SystemClock.uptimeMillis() + POLL_WINDOW_MS;
        ensurePoller();

        long now = SystemClock.uptimeMillis();
        if (now - lastRun < 300) return;   // throttle the event-driven pass; the timer covers the gaps
        lastRun = now;

        CharSequence pkgCs = event.getPackageName();
        runDetection(pkgCs == null ? null : pkgCs.toString());
    }

    private void ensurePoller() {
        if (handler == null || poller == null) return;
        if (!polling) { polling = true; handler.postDelayed(poller, POLL_MS); }
    }

    /** One detection pass over the active window. pkgHint is the event package, or null for a timer pass. */
    private void runDetection(String pkgHint) {
        if (prefs == null || !prefs.getBoolean(Prefs.ENABLED, true)) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        String pkg = pkgHint;
        if (pkg == null || pkg.isEmpty()) {
            CharSequence rp = root.getPackageName();
            pkg = rp == null ? "" : rp.toString();
        }
        for (String ig : IGNORE_PKG) if (pkg.equals(ig)) return;

        long tnow = SystemClock.uptimeMillis();
        if (!pkg.equals(lastPkg)) {
            lastPkg = pkg;
            if (pkg.equals(PLAY_PKG)) { playEnteredAt = tnow; backAttempts = 0; }
        }
        // In the Play Store: if an ad sent us here and it's stuck, go back to the original app.
        if (pkg.equals(PLAY_PKG)) { maybeReturnFromPlay(); return; }

        int sw = getScreenW(), sh = getScreenH();
        fWeb = fAdCta = fSwipe = fTap = false;
        List<Candidate> found = new ArrayList<>();
        scan(root, found, 0, false, sw, sh);
        if (fAdCta || fSwipe || fTap) adSeenAt = tnow;   // an ad is on top right now
        Candidate best = pick(found);
        if (best == null) {
            // No close button yet. If this is an action-required ad stuck on a "do something" screen,
            // nudge it (safe centre gesture) so the real close/CTA appears, then our normal pass handles it.
            maybeNudge(pkg, sw, sh);
            return;
        }
        nudgeCount = 0;   // a close is on screen → stop nudging this ad

        long now = SystemClock.uptimeMillis();
        int cx = best.rect.centerX(), cy = best.rect.centerY();
        boolean sameSpot = Math.abs(cx - lastTapCx) < 60 && Math.abs(cy - lastTapCy) < 60;
        // Don't hammer the exact same button faster than the debounce allows.
        if (now - lastTapAt < 1800 && sameSpot) return;

        // Same close still here after a tap → our last method didn't dismiss it. Escalate / alternate.
        sameSpotAttempts = (sameSpot && now - lastTapAt < 8000) ? sameSpotAttempts + 1 : 0;

        if (tap(best, sameSpotAttempts)) {
            lastTapAt = now; lastTapCx = cx; lastTapCy = cy;
            adSeenAt = now;
            // One ad may take a few taps to close. Count it — and signal Pickle — only once per ~10s episode.
            boolean sameEpisode = pkg.equals(lastClosedPkg) && (now - lastClosedAt) < COALESCE_MS;
            lastClosedAt = now; lastClosedPkg = pkg;
            if (!sameEpisode) log(pkg, best.why);   // counts once + emits a single CLOSED signal
        }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (handler != null && poller != null) handler.removeCallbacks(poller);
        polling = false;
    }

    // ---- scanning ----

    private static final class Candidate {
        AccessibilityNodeInfo node; Rect rect; String why;
        boolean trusted;     // matched a close word / description (vs a bare glyph)
        boolean inWebView;   // inside an ad creative (WebView/image) — less trustworthy
        int cornerDist;      // px from the nearest screen corner (smaller = more edge-like)
        int area;
    }

    private void scan(AccessibilityNodeInfo node, List<Candidate> out, int depth, boolean inWebView, int sw, int sh) {
        if (node == null || depth > 45 || out.size() > 16) return;

        CharSequence cn = node.getClassName();
        boolean web = inWebView || (cn != null && cn.toString().contains("WebView"));
        if (web) fWeb = true;

        String t = norm(node.getText());
        String d = norm(node.getContentDescription());
        String label = !t.isEmpty() ? t : d;

        if (!label.isEmpty()) {
            for (String s : HINT_SWIPE) if (label.contains(s)) { fSwipe = true; break; }
            for (String s : HINT_TAP)   if (label.contains(s)) { fTap = true; break; }
            for (String s : HINT_ADCTA) if (label.contains(s)) { fAdCta = true; break; }
        }

        if (!label.isEmpty() && !blocked(label)) {
            int type = classify(label);
            if (type != NONE) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                boolean okSize = r.width() > 0 && r.height() > 0 && r.width() < 700 && r.height() < 700;
                boolean corner = nearCorner(r, sw, sh);
                // trusted word: accept anywhere a real label can be.
                // bare glyph: only when native (not in WebView) and parked in a screen corner — dodges decoy X.
                boolean accept = okSize && (type == WORD || (!web && corner));
                if (accept) addCandidate(out, node, r, label, type == WORD, web, sw, sh);
            }
        } else if (prefs.getBoolean(Prefs.AGGRESSIVE, false) && label.isEmpty() && node.isClickable() && !web) {
            boolean imageLike = cn != null && (cn.toString().contains("Image") || cn.toString().contains("Button"));
            if (imageLike) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                boolean small = r.width() > 0 && r.width() < 220 && r.height() > 0 && r.height() < 220;
                if (small && nearCorner(r, sw, sh)) addCandidate(out, node, r, "코너 X(적극모드)", false, false, sw, sh);
            }
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            scan(node.getChild(i), out, depth + 1, web, sw, sh);
        }
    }

    private void addCandidate(List<Candidate> out, AccessibilityNodeInfo node, Rect r, String why,
                              boolean trusted, boolean web, int sw, int sh) {
        Candidate c = new Candidate();
        c.node = AccessibilityNodeInfo.obtain(node);
        c.rect = r; c.why = why; c.trusted = trusted; c.inWebView = web;
        c.area = r.width() * r.height();
        c.cornerDist = cornerDistance(r, sw, sh);
        out.add(c);
    }

    private Candidate pick(List<Candidate> found) {
        Candidate best = null;
        for (Candidate c : found) {
            if (best == null) { best = c; continue; }
            if (c.trusted != best.trusted) { if (c.trusted) best = c; continue; }   // prefer word/desc
            if (c.inWebView != best.inWebView) { if (!c.inWebView) best = c; continue; } // prefer native
            if (c.cornerDist != best.cornerDist) { if (c.cornerDist < best.cornerDist) best = c; continue; } // prefer edge
            if (c.area < best.area) best = c;                                        // prefer smaller
        }
        return best;
    }

    // ---- geometry ----

    private static boolean nearCorner(Rect r, int sw, int sh) {
        if (sw <= 0 || sh <= 0) return true;    // unknown screen → don't over-restrict
        int cx = r.centerX(), cy = r.centerY();
        boolean side = cx < sw * 0.22f || cx > sw * 0.78f;
        boolean topBottom = cy < sh * 0.20f || cy > sh * 0.82f;
        return side && topBottom;
    }

    private static int cornerDistance(Rect r, int sw, int sh) {
        if (sw <= 0 || sh <= 0) return 0;
        int cx = r.centerX(), cy = r.centerY();
        int dx = Math.min(cx, sw - cx);   // distance to nearest vertical edge
        int dy = Math.min(cy, sh - cy);   // distance to nearest horizontal edge
        return dx + dy;
    }

    // ---- tapping ----

    /**
     * Tap the close button. Playable/WebView ad X buttons often ignore AccessibilityNodeInfo.ACTION_CLICK
     * (it reports success but nothing closes) and only honour a real touch at the button's screen center.
     * So a SMALL button is tapped with a coordinate gesture first; a LARGE region (a container that merely
     * carries a "close" label) is clicked via the node instead of poking a finger into its middle. If the
     * same close is still on screen on the next pass, `attempt` grows and we alternate the two methods so a
     * stubborn ad gets both — without ever tapping an install/CTA (pick() only returns real close candidates).
     */
    private boolean tap(Candidate c, int attempt) {
        int x = c.rect.centerX(), y = c.rect.centerY();
        int w = c.rect.width(), h = c.rect.height();
        boolean smallBtn = w > 0 && h > 0 && w <= 300 && h <= 300;   // a real X/close button, not a big panel

        boolean preferGesture = smallBtn && (attempt % 2 == 0);
        if (preferGesture) {
            if (gestureTap(x, y)) return true;
            return clickNode(c.node);
        } else {
            if (clickNode(c.node)) return true;
            return gestureTap(x, y);
        }
    }

    private boolean clickNode(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo clickable = nearestClickable(node);
        return clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private AccessibilityNodeInfo nearestClickable(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo n = node;
        int up = 0;
        while (n != null && up < 6) {
            if (n.isClickable() && n.isEnabled()) return n;
            n = n.getParent();
            up++;
        }
        return null;
    }

    private boolean gestureTap(int x, int y) {
        if (x < 0 || y < 0) return false;
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 40))
                .build();
        return dispatchGesture(g, null, null);
    }

    private boolean gestureSwipe(int x1, int y1, int x2, int y2, int durMs) {
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return false;
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, durMs)))
                .build();
        return dispatchGesture(g, null, null);
    }

    // ---- action-required (playable) ad nudging ----

    /**
     * When an ad is stuck on a "swipe / tap to continue" screen (no close button yet), perform a gentle
     * interaction so it advances to where the real close/CTA appears. Only on screens that look like a
     * playable ad (interaction hint text, or an app-store CTA inside a WebView). The gesture stays in the
     * centre safe zone — away from the top CTA/countdown, the bottom banner, and the bottom-left "i" info
     * button — so it never opens the store by itself. Capped per ad so it can't flail forever.
     */
    private void maybeNudge(String pkg, int sw, int sh) {
        if (prefs == null || !prefs.getBoolean(Prefs.PROGRESS, true)) return;
        if (sw <= 0 || sh <= 0) return;

        boolean playable = fSwipe || fTap || (fAdCta && fWeb);
        if (!playable) { nudgeCount = 0; return; }

        long now = SystemClock.uptimeMillis();
        if (!pkg.equals(lastNudgePkg) || now - lastNudgeAt > 9000) nudgeCount = 0;   // new ad session
        if (now - lastNudgeAt < 2200) return;      // one nudge at a time
        if (nudgeCount >= 8) return;               // give up and let the user act

        int cx = sw / 2;
        // swipe first (safest for "스와이프하여 이동"); alternate in a centre tap for "tap to continue" ads
        boolean doTap = (fTap && !fSwipe) || (nudgeCount % 2 == 1);
        boolean ok;
        if (doTap) {
            ok = gestureTap(cx, (int) (sh * 0.5f));
        } else {
            ok = gestureSwipe(cx, (int) (sh * 0.60f), cx, (int) (sh * 0.40f), 260);
        }
        if (ok) {
            lastNudgeAt = now; lastNudgePkg = pkg; nudgeCount++; adSeenAt = now;
            log(pkg, doTap ? "행동형 진행(탭)" : "행동형 진행(스와이프)", false);
        }
    }

    /** In the Play Store after an ad sent us here: dwell briefly, then press Back to return to the app. */
    private void maybeReturnFromPlay() {
        if (prefs == null || !prefs.getBoolean(Prefs.PROGRESS, true)) return;
        long now = SystemClock.uptimeMillis();
        if (now - adSeenAt > AD_RECENT_MS) return;        // user opened Play themselves → don't interfere
        if (now - playEnteredAt < PLAY_DWELL_MS) return;  // let the store visit register first
        if (backAttempts >= MAX_BACK) return;             // gave up; leave the user in Play
        if (now - lastBackAt < BACK_GAP_MS) return;
        if (performGlobalAction(GLOBAL_ACTION_BACK)) {
            lastBackAt = now; backAttempts++;
            log(PLAY_PKG, "플레이스토어 자동 복귀", false);
        }
    }

    // ---- helpers ----

    private int getScreenW() {
        try { return getResources().getDisplayMetrics().widthPixels; } catch (Exception e) { return 0; }
    }
    private int getScreenH() {
        try { return getResources().getDisplayMetrics().heightPixels; } catch (Exception e) { return 0; }
    }

    private static String norm(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString().trim().toLowerCase(Locale.ROOT);
    }

    private static int classify(String label) {
        if (label.length() > MAX_LABEL) return NONE;   // a sentence, not a close button
        for (String g : GLYPHS) if (label.equals(g)) return GLYPH;
        for (String w : WORD_EXACT) if (label.equals(w)) return WORD;
        for (String w : WORD_CONTAINS) if (label.contains(w)) return WORD;
        return NONE;
    }

    private static boolean blocked(String label) {
        for (String b : BLOCK_CONTAINS) if (label.contains(b)) return true;
        return false;
    }

    private void log(String pkg, String why) { log(pkg, why, true); }

    /** closed=true counts toward "ads closed"; false (a nudge) is logged for visibility only. */
    private void log(String pkg, String why, boolean closed) {
        try {
            String line = tf.format(new Date()) + "  " + shortPkg(pkg) + "  · " + why;
            String cur = prefs.getString(Prefs.LOG, "");
            ArrayDeque<String> lines = new ArrayDeque<>();
            if (!cur.isEmpty()) for (String s : cur.split("\n")) lines.add(s);
            lines.addFirst(line);
            while (lines.size() > 40) lines.removeLast();
            StringBuilder sb = new StringBuilder();
            for (String s : lines) { if (sb.length() > 0) sb.append('\n'); sb.append(s); }
            android.content.SharedPreferences.Editor e = prefs.edit().putString(Prefs.LOG, sb.toString());
            int n = prefs.getInt(Prefs.COUNT, 0);
            if (closed) { n += 1; e.putInt(Prefs.COUNT, n); }
            e.apply();
            // Signal for Pickle (or any adb watcher): a dedicated logcat tag. Watch with
            //   adb logcat -s ADCLOSER:I   →  "CLOSED pkg=<pkg> n=<count>" marks a finished ad removal.
            if (closed) Log.i(SIGNAL_TAG, "CLOSED pkg=" + pkg + " n=" + n + " why=" + why);
            else        Log.i(SIGNAL_TAG, "ACTION pkg=" + pkg + " " + why);
        } catch (Exception ignored) { }
    }

    private static final String SIGNAL_TAG = "ADCLOSER";

    private static String shortPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "?";
        String[] parts = pkg.split("\\.");
        return parts.length >= 2 ? parts[parts.length - 2] + "." + parts[parts.length - 1] : pkg;
    }
}
