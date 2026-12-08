package com.ccd.adcloser;

public final class Prefs {
    public static final String NAME = "adcloser";
    public static final String ENABLED = "enabled";       // master on/off inside the app (default true)
    public static final String AGGRESSIVE = "aggressive"; // also tap corner-X images (default false)
    public static final String PROGRESS = "progress";     // nudge action-required playable ads along (default true)
    public static final String VISIT = "visit";           // tap the "Google Play visit" button when a reward ad is stuck (default true)
    public static final String LOG = "log";               // recent close lines, newest first
    public static final String COUNT = "count";           // total closes
    public static final String REPORT_EMAIL = "report_email"; // report destination, set locally by the user (never shipped)
    public static final String LAST_AD = "last_ad";        // compact context of the most recent ad surface, for diagnostics
    public static final String EXCLUDE = "exclude";        // user-excluded packages (newline-separated); never acted on
    public static final String ACTED = "acted";            // recently-acted packages (newline, newest-first), for the exclude UI
    // Auto-update (checks the public GitHub Releases API; no token, no personal data sent)
    public static final String UPDATE_CHECK_AT = "update_check_at"; // last time we queried GitHub (ms), to throttle
    public static final String UPDATE_VER = "update_ver";          // latest release version seen (e.g. "4.6")
    public static final String UPDATE_URL = "update_url";          // that release's page URL (opened in the browser)
    private Prefs() { }
}
