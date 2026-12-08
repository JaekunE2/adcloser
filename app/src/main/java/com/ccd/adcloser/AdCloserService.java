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
import android.view.accessibility.AccessibilityWindowInfo;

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
    private static final String[] IGNORE_PKG = {
            "com.android.systemui", "com.ccd.adcloser", "com.samsung.android.app.smartcapture",
            // Our own control/companion apps are WebView-based but are NOT ads — never act in them.
            "dev.homelink", "com.ccd.pickle", "com.ccd.homelink" };
    // Packages that host reward/offerwall ads — nudging is only allowed on these or inside a WebView ad.
    private static final String[] AD_HOST = {
            "reward", "pincrux", "bokyem", "cashcharge", "offerwall", "adison", "buzzvil", "tnkfactory",
            "ironsource", "applovin", "admob", "unityads", "vungle", "mbridge", "adcolony", "tapjoy", "pangle" };

    // ---- action-required (playable) ad detection ----
    // These make the ad a "do something first" screen: we nudge it so the real close/CTA appears.
    private static final String[] HINT_SWIPE = { "스와이프", "드래그", "밀어", "당겨", "이동하여", "밀기", "swipe", "drag" };
    private static final String[] HINT_TAP = { "탭하여", "탭 하여", "터치하여", "눌러서 시작", "두 번 탭", "두번 탭",
            "tap to", "tap here", "tap now", "클릭하여" };
    private static final String[] HINT_ADCTA = { "google play", "app store", "앱스토어", "지금 플레이", "지금 설치",
            "설치하고", "광고를 끝까지", "play 스토어", "플레이 스토어" };
    // The "go visit the store" button (distinct from an install button). Tapped only when a reward ad is stuck.
    private static final String[] VISIT_WORDS = { "google play", "app store", "앱스토어", "play 스토어",
            "플레이 스토어", "스토어 방문", "스토어로", "방문하기", "방문하고" };
    // If a label also says one of these, it's an install/download action, never a mere visit — don't tap.
    private static final String[] INSTALL_WORDS = { "설치", "install", "다운로드", "download", "받기" };

    private static final int NONE = 0, WORD = 1, GLYPH = 2;
    // A real close/skip label is short. Longer text (a sentence that merely mentions "건너뛰기") is not a button.
    private static final int MAX_LABEL = 24;

    // Keep re-scanning for this long after any screen change, to catch a late/returning close button.
    private static final long POLL_WINDOW_MS = 14000;
    // While an ad is actually on screen, keep scanning much longer — playables show their skip/X late.
    private static final long AD_ACTIVE_MS = 60000;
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
    // This pass is on a real ad surface (known reward host OR a fullscreen-ad activity). A labeled close
    // (닫기 / 건너뛰기 / ✕) is auto-tapped ONLY when this is true — so the host app's own screens (e.g. an
    // event/landing page with its own 닫기/X that the user is navigating into) are never closed.
    private boolean curAdCtx;
    private boolean hasVisit;           // a "visit the store" button was seen this pass
    private Rect visitRect;             // its bounds (for the stuck-reward exception)
    private boolean allowBareCorner;    // this pass is a known reward ad → an unlabeled corner X may be the close

    // Report #5 fix (cashcharge TEMU 룰렛 false close): inside a reward host (isAdHost) the user often OPENS an ad
    // on purpose to earn points (a TEMU 룰렛/영상, a watch-to-earn offer). Its corner X appears immediately, and
    // closing it at once robs the user of the reward — the same class of problem as the 모니모 case. So an UNLABELED
    // end-card X on a reward-host surface is tapped only after the same X has persisted this long; a leftover /
    // abandoned end-card outlasts the window and still closes. Recognised fullscreen-ad activities (Moloco/AppLovin
    // …) and labeled WORD closes (닫기/건너뛰기) are NOT gated — only the bare 엔드카드 X on a reward host.
    private static final long ENDCARD_DWELL_MS = 12000;
    private int endcardCx = -99999, endcardCy = -99999;
    private long endcardFirstAt = 0L;

    // "stuck reward ad → tap the Google Play visit button" exception
    private static final long VISIT_DELAY_MS = 12000;   // only after the ad has been stuck this long
    private String adSessionPkg = "";
    private long adSessionStart = 0L;
    private int visitTaps = 0;
    private long lastVisitAt = 0L;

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
    private String lastWinClass = "";   // foreground activity/window class, for ad-surface gating
    private long lastAdCtxAt = 0L;      // throttle for recordAdContext (diagnostics sink)
    // A fullscreen ad activity (Moloco/AppLovin/Fyber-Inneractive/... interstitial). Used so the unlabeled
    // corner-X close is tapped ONLY on a real ad surface, never on the host app's own screens.
    private static final String[] AD_ACTIVITY = {
            "fullscreen", "interstitial", "adactivity", "adrenderer", "applovin", "moloco",
            "inneractive", "mbridge", "vungle", "adcolony", "mraid", "rewardedvideo", "rewarded" };
    private long playEnteredAt = 0L;    // when the Play Store came to the front
    private long lastBackAt = 0L;
    private int backAttempts = 0;
    private String lastPkg = "";
    private final SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    private Handler handler;
    private Runnable poller;
    private volatile boolean polling = false;
    private volatile long pollUntil = 0L;
    // Keeps the poller alive across brief windows where getRootInActiveWindow() returns null (common while a
    // Moloco/AppLovin webview is being torn down/rebuilt). Refreshed every pass that confirms an ad surface,
    // so a transient null root can't let pollUntil lapse and leave the ad sitting untouched.
    private volatile long adActiveUntil = 0L;
    private static final long AD_ACTIVE_HOLD_MS = 120000;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);
        handler = new Handler(Looper.getMainLooper());
        poller = new Runnable() {
            @Override public void run() {
                long u = SystemClock.uptimeMillis();
                if (prefs != null && prefs.getBoolean(Prefs.ENABLED, true)
                        && (u < pollUntil || u < adActiveUntil)) {
                    try { runDetection(null); } catch (Exception ignored) { }
                    handler.postDelayed(this, POLL_MS);
                } else {
                    polling = false;   // sleep until the next screen change wakes us
                }
            }
        };
        // An ad may already be on screen when we (re)connect, with no new event coming. Scan right away.
        pollUntil = SystemClock.uptimeMillis() + AD_ACTIVE_MS;
        ensurePoller();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (prefs == null) prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);
        if (!prefs.getBoolean(Prefs.ENABLED, true)) return;

        // Any screen change means an ad may be (dis)appearing soon — keep watching for a while.
        pollUntil = SystemClock.uptimeMillis() + POLL_WINDOW_MS;
        ensurePoller();

        // Track the foreground window/activity class so we only trust unlabeled corner-X detection on an actual
        // fullscreen ad surface — NOT on the reward host app's own screens (which also have corner buttons).
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence c = event.getClassName();
            if (c != null && c.length() > 0) lastWinClass = c.toString();
        }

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

    /**
     * The node tree to scan. getRootInActiveWindow() frequently returns null on pure timer passes while a
     * Moloco/AppLovin ad webview is up (the ad window isn't the "active" focused window), which left ads
     * sitting untouched between events. Fall back to the topmost application window via getWindows() so a
     * timer pass can still see — and tap — the ad's Skip/X when no event is firing.
     */
    private AccessibilityNodeInfo getActiveRoot() {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r != null) return r;
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws == null || ws.isEmpty()) return null;
            AccessibilityWindowInfo topApp = null, topAny = null;
            for (AccessibilityWindowInfo w : ws) {
                if (w == null) continue;
                if (topAny == null || w.getLayer() > topAny.getLayer()) topAny = w;
                if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        && (topApp == null || w.getLayer() > topApp.getLayer())) topApp = w;
            }
            AccessibilityWindowInfo pick = topApp != null ? topApp : topAny;
            if (pick != null) {
                AccessibilityNodeInfo rr = pick.getRoot();
                if (rr != null) return rr;
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** One detection pass over the active window. pkgHint is the event package, or null for a timer pass. */
    private void runDetection(String pkgHint) {
        if (prefs == null || !prefs.getBoolean(Prefs.ENABLED, true)) return;

        AccessibilityNodeInfo root = getActiveRoot();
        if (root == null) return;

        String pkg = pkgHint;
        if (pkg == null || pkg.isEmpty()) {
            CharSequence rp = root.getPackageName();
            pkg = rp == null ? "" : rp.toString();
        }
        for (String ig : IGNORE_PKG) if (pkg.equals(ig)) return;
        if (isUserExcluded(pkg)) return;   // user added this app to the exclude list → do nothing here

        long tnow = SystemClock.uptimeMillis();
        if (!pkg.equals(lastPkg)) {
            lastPkg = pkg;
            if (pkg.equals(PLAY_PKG)) { playEnteredAt = tnow; backAttempts = 0; }
        }
        // In the Play Store: if an ad sent us here and it's stuck, go back to the original app.
        if (pkg.equals(PLAY_PKG)) { maybeReturnFromPlay(); return; }

        int sw = getScreenW(), sh = getScreenH();
        fWeb = fAdCta = fSwipe = fTap = false;
        hasVisit = false; visitRect = null;
        allowBareCorner = isAdHost(pkg);   // only trust an unlabeled corner X inside a known reward ad
        curAdCtx = isAdHost(pkg) || isAdActivity(lastWinClass);   // labeled closes need real ad evidence
        List<Candidate> found = new ArrayList<>();
        scan(root, found, 0, false, sw, sh);
        // Keep scanning while an ad is (or may still be) on top. This must NOT depend only on the
        // action-required flags (fAdCta/fSwipe/fTap): a Moloco/AppLovin fullscreen ad often shows just a
        // "Skip"/X and none of those flags, so the window would expire and the app would sit idle with the
        // Skip button visible (observed: 40-min gaps between skips). While a known reward-ad host is in front,
        // or a close button is already on screen, re-arm the long window every pass so polling never stops.
        if (fAdCta || fSwipe || fTap || isAdHost(pkg) || fWeb || !found.isEmpty()) {
            adSeenAt = tnow;                              // an ad is on top right now
            pollUntil = tnow + AD_ACTIVE_MS;             // keep scanning so a late / reloaded skip/X is caught
            adActiveUntil = tnow + AD_ACTIVE_HOLD_MS;    // survive transient null-root passes during webview churn
            ensurePoller();
            if (tnow - lastAdCtxAt > 4000) {             // throttled: remember the current ad surface for a user report
                lastAdCtxAt = tnow;
                recordAdContext(pkg, found);
            }
        }
        // Track how long the current reward-ad has been up (for the stuck-ad visit exception).
        if (isAdHost(pkg)) {
            if (!pkg.equals(adSessionPkg) || tnow - adSessionStart > 90000) {
                adSessionPkg = pkg; adSessionStart = tnow; visitTaps = 0;
            }
        }
        Candidate best = pick(found);
        if (best == null) {
            endcardCx = -99999; endcardFirstAt = 0L;   // no end-card on screen → reset its dwell timer
            // No close button yet. If this is an action-required ad stuck on a "do something" screen,
            // nudge it (safe centre gesture) so the real close/CTA appears, then our normal pass handles it.
            maybeNudge(pkg, sw, sh);
            // Still stuck with only a "Google Play visit" button? Tap it (reward ads that need a store visit).
            maybeVisit(pkg);
            return;
        }
        nudgeCount = 0;   // a close is on screen → stop nudging this ad

        // Report #5 end-card dwell gate (reward hosts only). Give the user time to engage with an ad they opened
        // on purpose before closing its bare corner X; a leftover end-card outlasts the window and still closes.
        boolean isEndcard = best.why != null && best.why.startsWith("엔드카드");
        if (!isEndcard) {
            endcardCx = -99999; endcardFirstAt = 0L;   // current close isn't an end-card → reset the timer
        } else if (isAdHost(pkg) && !isAdActivity(lastWinClass)) {
            int ex = best.rect.centerX(), ey = best.rect.centerY();
            long tn = SystemClock.uptimeMillis();
            boolean sameX = Math.abs(ex - endcardCx) < 80 && Math.abs(ey - endcardCy) < 80;
            if (!sameX) { endcardCx = ex; endcardCy = ey; endcardFirstAt = tn; }   // new end-card → start its dwell
            if (tn - endcardFirstAt < ENDCARD_DWELL_MS) return;   // still inside the user's engage window → wait
        }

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
            if (!sameEpisode) {                     // counts once + emits a single CLOSED signal per episode
                lastClosedAt = now; lastClosedPkg = pkg;   // anchor the episode at the first logged close,
                log(pkg, best.why);                        // NOT every retry tap, or an actively-tapped ad never re-logs
            }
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
        if (web) {
            fWeb = true;
            // A WebView's virtual children (the end-card's Button/Image/text) are often NOT populated in the
            // service's cached tree on a timer pass (no content event) — so a static ad end-card looks empty and
            // its close X is missed. Force a fresh fetch so getChild() returns the current in-page elements.
            try { node.refresh(); } catch (Exception ignored) { }
        }

        String t = norm(node.getText());
        String d = norm(node.getContentDescription());
        String label = !t.isEmpty() ? t : d;

        if (!label.isEmpty()) {
            for (String s : HINT_SWIPE) if (label.contains(s)) { fSwipe = true; break; }
            for (String s : HINT_TAP)   if (label.contains(s)) { fTap = true; break; }
            for (String s : HINT_ADCTA) if (label.contains(s)) { fAdCta = true; break; }
            // the pure "visit the store" button (short label, no install/download word)
            if (!hasVisit && label.length() <= 24 && !hasWord(label, INSTALL_WORDS) && hasWord(label, VISIT_WORDS)) {
                Rect vr = new Rect();
                node.getBoundsInScreen(vr);
                if (vr.width() > 0 && vr.height() > 0 && vr.width() < 700 && vr.height() < 400) {
                    visitRect = vr; hasVisit = true;
                }
            }
        }

        if (!label.isEmpty() && !blocked(label)) {
            int type = classify(label);
            if (type != NONE) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                boolean okSize = r.width() > 0 && r.height() > 0 && r.width() < 700 && r.height() < 700;
                boolean corner = nearCorner(r, sw, sh);
                boolean smallGlyph = r.width() < 260 && r.height() < 260;
                // A labeled close (WORD like 닫기/건너뛰기, or a bare ✕ GLYPH in a corner) is auto-tapped ONLY on a
                // real ad surface (curAdCtx = known reward host OR a fullscreen-ad activity). This stops the service
                // from closing the host app's OWN screens — e.g. a 모니모 event/landing page whose 닫기/X the user is
                // trying to navigate INTO was being tapped before the user could reach the "go to ad" button.
                // Reward apps (isAdHost) and recognised ad activities (Moloco/AppLovin/AdMob …) still close normally.
                boolean accept = okSize && curAdCtx && (type == WORD || (corner && smallGlyph));
                if (accept) addCandidate(out, node, r, label, type == WORD, web, sw, sh);
            }
        } else if (label.isEmpty()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            boolean small = r.width() > 0 && r.width() < 220 && r.height() > 0 && r.height() < 220;
            boolean imageOrView = cn != null && (cn.toString().contains("Image")
                    || cn.toString().contains("Button") || cn.toString().endsWith(".View"));
            // Unlabeled end-card close: a small image/view in a TOP corner of a reward-ad WebView. These are
            // often NOT clickable in the a11y tree (AppLovin/Moloco draw the X themselves), so we don't require
            // clickable — a coordinate tap on it closes the card. Top corners only, to avoid the bottom "i"/buttons.
            // Only on a confirmed ad surface: inside the ad's WebView (web), or a fullscreen-ad activity. The
            // reward host app's own MainActivity is native (web=false) and NOT an ad activity, so its corner
            // buttons are never tapped — this is what stops the false taps seen on cashcharge MainActivity.
            boolean onAd = web || isAdActivity(lastWinClass);
            if (allowBareCorner && onAd && small && imageOrView && adCardCloseZone(r, sw, sh)) {
                // Unlabeled end-card close (Image/Button/View). AppLovin/Moloco draw a non-clickable X; Fyber uses
                // a small Button that may report clickable=false in the a11y tree — so we do NOT require clickable,
                // only the ad surface + the end-card close zone (top corner / top-right of the card).
                addCandidate(out, node, r, "엔드카드 X", false, web, sw, sh);
            } else if (allowBareCorner && onAd
                    && node.isClickable() && small && adCardCloseZone(r, sw, sh)) {
                // Fyber/Inneractive clickable end-card X that isn't an Image/Button/View (e.g. a FrameLayout).
                addCandidate(out, node, r, "엔드카드 X(코너)", false, web, sw, sh);
            } else if (prefs.getBoolean(Prefs.AGGRESSIVE, false) && node.isClickable() && !web) {
                boolean imageLike = cn != null && (cn.toString().contains("Image") || cn.toString().contains("Button"));
                if (imageLike && small && nearCorner(r, sw, sh)) addCandidate(out, node, r, "코너 X(적극모드)", false, false, sw, sh);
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

    private static boolean extremeTopCorner(Rect r, int sw, int sh) {
        if (sw <= 0 || sh <= 0) return false;
        int cx = r.centerX(), cy = r.centerY();
        boolean side = cx < sw * 0.18f || cx > sw * 0.82f;
        boolean top = cy < sh * 0.15f;
        return side && top;
    }

    /**
     * Close-X zone for a confirmed ad end-card (gated by the ad-surface check at the call site). Covers the extreme
     * top corner AND the top-right of an inner card: some interstitial end-cards (Fyber/Inneractive) draw the X
     * at the top-right of a card that starts mid-screen, e.g. [990,898] on 1080×2400 (38% down) — too low for
     * extremeTopCorner. Large install/CTA buttons are excluded separately by the small-size check.
     */
    private static boolean adCardCloseZone(Rect r, int sw, int sh) {
        if (sw <= 0 || sh <= 0) return false;
        if (extremeTopCorner(r, sw, sh)) return true;
        int cx = r.centerX(), cy = r.centerY();
        return cx > sw * 0.80f && cy < sh * 0.42f;   // top-right of the end-card (above the rating/CTA rows)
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
        boolean smallBtn = w > 0 && h > 0 && w <= 360 && h <= 360;   // a real X/close button, not a big panel

        // A candidate inside a WebView/creative (incl. the Moloco "Skip"=Google-Play CTA, w≈320) almost always
        // ignores ACTION_CLICK: clickNode() returns success while nothing happens on screen, so tap() thought
        // it had closed the ad and never tried a real touch. Those MUST be tapped by coordinate gesture first.
        boolean gestureFirst = c.inWebView || (smallBtn && attempt % 2 == 0);
        if (gestureFirst) {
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
     * interaction so it advances to where the real close/CTA appears. Only on screens that explicitly ask for
     * an interaction (a swipe/tap INSTRUCTION). A mere store CTA (fAdCta: "Google Play"/"지금 설치") is NOT a
     * reason to nudge — a VIDEO ad also carries such a CTA, and nudging it would tap the video and open the
     * store (false click-through). The gesture stays in the centre safe zone — away from the top CTA/countdown,
     * the bottom banner, and the bottom-left "i" info button. Capped per ad so it can't flail forever.
     */
    private void maybeNudge(String pkg, int sw, int sh) {
        if (prefs == null || !prefs.getBoolean(Prefs.PROGRESS, true)) return;
        if (sw <= 0 || sh <= 0) return;

        // Only nudge when the ad explicitly instructs a swipe/tap (playable), AND we're on a real ad surface.
        // fAdCta alone (a store CTA, present on ordinary video ads too) must NOT trigger a nudge/tap.
        // A bare WebView (fWeb) is NOT enough: ordinary WebView apps (e.g. our homelink hub) carry "드래그/
        // swipe" text in their own UI and were being dragged. Require a known reward host OR a fullscreen-ad
        // activity before ever performing a gesture, so a plain WebView app is never nudged.
        boolean hint = fSwipe || fTap;
        boolean adSurface = isAdHost(pkg) || isAdActivity(lastWinClass);
        if (!hint || !adSurface) { nudgeCount = 0; return; }   // not an interactive playable → never nudge

        long now = SystemClock.uptimeMillis();
        if (!pkg.equals(lastNudgePkg) || now - lastNudgeAt > 9000) nudgeCount = 0;   // new ad session
        if (now - lastNudgeAt < 2200) return;      // one nudge at a time
        if (nudgeCount >= 20) return;              // long-stuck ad: stop and let the user act

        int cx = sw / 2;
        boolean ok; String why;
        if (fTap && !fSwipe) {
            ok = gestureTap(cx, (int) (sh * 0.5f)); why = "행동형 진행(탭)";
        } else {
            // Vary the gesture so drag-to-move / joystick playables actually advance, staying in the safe zone
            // (clear of the top CTA/countdown, the bottom banner, and the bottom-left "i" info button).
            switch (nudgeCount % 4) {
                case 0:  ok = gestureSwipe(cx, (int) (sh * 0.62f), cx, (int) (sh * 0.40f), 280); why = "행동형 진행(스와이프↑)"; break;
                case 1:  ok = gestureSwipe(cx, (int) (sh * 0.44f), cx, (int) (sh * 0.66f), 280); why = "행동형 진행(스와이프↓)"; break;
                case 2:  // lower-right drag — where joystick/drag controls usually sit (away from the left 'i')
                         ok = gestureSwipe((int) (sw * 0.62f), (int) (sh * 0.72f), (int) (sw * 0.62f), (int) (sh * 0.58f), 320);
                         why = "행동형 진행(드래그)"; break;
                default: ok = gestureTap(cx, (int) (sh * 0.5f)); why = "행동형 진행(탭)"; break;
            }
        }
        if (ok) {
            lastNudgeAt = now; lastNudgePkg = pkg; nudgeCount++; adSeenAt = now;
            log(pkg, why, false);
        }
    }

    private static boolean isAdHost(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(Locale.ROOT);
        for (String h : AD_HOST) if (p.contains(h)) return true;
        return false;
    }

    /** True if the user put this package on the exclude list (exact package, one per line). */
    private boolean isUserExcluded(String pkg) {
        if (prefs == null || pkg == null || pkg.isEmpty()) return false;
        String ex = prefs.getString(Prefs.EXCLUDE, "");
        if (ex.isEmpty()) return false;
        for (String line : ex.split("\n")) {
            String e = line.trim();
            if (!e.isEmpty() && pkg.equals(e)) return true;
        }
        return false;
    }

    /** Record a package we just acted on, so the settings screen can offer a one-tap exclude for it. */
    private void rememberActed(String pkg) {
        if (prefs == null || pkg == null || pkg.isEmpty()) return;
        try {
            String cur = prefs.getString(Prefs.ACTED, "");
            ArrayDeque<String> lines = new ArrayDeque<>();
            lines.add(pkg);
            if (!cur.isEmpty()) for (String s : cur.split("\n")) {
                String t = s.trim();
                if (!t.isEmpty() && !t.equals(pkg)) lines.add(t);   // distinct, newest-first
            }
            while (lines.size() > 12) lines.removeLast();
            StringBuilder sb = new StringBuilder();
            for (String s : lines) { if (sb.length() > 0) sb.append('\n'); sb.append(s); }
            prefs.edit().putString(Prefs.ACTED, sb.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** True when the foreground activity is a fullscreen ad/interstitial — i.e. an actual ad is on screen. */
    private static boolean isAdActivity(String cls) {
        if (cls == null) return false;
        String c = cls.toLowerCase(Locale.ROOT);
        for (String m : AD_ACTIVITY) if (c.contains(m)) return true;
        return false;
    }

    private static boolean hasWord(String label, String[] words) {
        for (String w : words) if (label.contains(w)) return true;
        return false;
    }

    /**
     * Stuck-reward exception: some reward ads only reveal the close/reward after you tap their "Google Play"
     * visit button and come back. Tap that button — but only under tight conditions, so we never randomly
     * open the store: toggle on, no close present (checked by caller), a known reward-ad package, a real
     * visit button that is NOT an install/download button, the ad has been stuck ≥12s, and at most twice per
     * ad. After this, the Play auto-return (above) brings us back and the close gets tapped.
     */
    private void maybeVisit(String pkg) {
        if (prefs == null || !prefs.getBoolean(Prefs.VISIT, true)) return;
        if (!hasVisit || visitRect == null) return;
        if (!isAdHost(pkg)) return;
        long now = SystemClock.uptimeMillis();
        if (now - adSessionStart < VISIT_DELAY_MS) return;   // let a timed skip/X appear first
        if (visitTaps >= 2) return;
        if (now - lastVisitAt < 8000) return;
        if (gestureTap(visitRect.centerX(), visitRect.centerY())) {
            visitTaps++; lastVisitAt = now; adSeenAt = now;
            log(pkg, "방문 버튼 자동탭(스토어)", false);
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
            rememberActed(pkg);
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

    /** Remember a compact, sanitized snapshot of the current ad surface so a user report can describe it.
     *  Diagnostics only — no personal data, no screen text, just package/window/flags. */
    private void recordAdContext(String pkg, List<Candidate> found) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("pkg=").append(pkg == null ? "?" : pkg);
            if (lastWinClass != null && !lastWinClass.isEmpty()) sb.append(" win=").append(lastWinClass);
            sb.append(" web=").append(fWeb).append(" cta=").append(fAdCta)
              .append(" swipe=").append(fSwipe).append(" tap=").append(fTap)
              .append(" close=").append(found == null ? 0 : found.size());
            if (found != null && !found.isEmpty() && found.get(0).why != null)
                sb.append(" first=").append(found.get(0).why);
            String s = sb.toString();
            if (s.length() > 400) s = s.substring(0, 400);
            prefs.edit().putString(Prefs.LAST_AD, s).apply();
        } catch (Exception ignored) { }
    }

    private static String shortPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "?";
        String[] parts = pkg.split("\\.");
        return parts.length >= 2 ? parts[parts.length - 2] + "." + parts[parts.length - 1] : pkg;
    }
}
