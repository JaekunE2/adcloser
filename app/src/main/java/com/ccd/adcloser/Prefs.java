package com.ccd.adcloser;

public final class Prefs {
    public static final String NAME = "adcloser";
    public static final String ENABLED = "enabled";       // master on/off inside the app (default true)
    public static final String AGGRESSIVE = "aggressive"; // also tap corner-X images (default false)
    public static final String PROGRESS = "progress";     // nudge action-required playable ads along (default true)
    public static final String LOG = "log";               // recent close lines, newest first
    public static final String COUNT = "count";           // total closes
    private Prefs() { }
}
