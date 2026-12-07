package com.ccd.adcloser;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;

/**
 * 광고 오동작 신고 화면.
 *
 * 설계 원칙 (보안):
 *  - 기본 전송은 상태 없는 프록시(HTTPS)로 POST → 프록시가 GitHub 이슈를 만들고 즉시 잊는다.
 *    프록시 주소는 APK에 박지 않고, 고정된 GitHub raw 포인터(endpoint.json)에서 읽어온다(회선 IP가 바뀌어도 자동 추적).
 *    수신 측(GX10)엔 어떤 신고 데이터도 쌓이지 않는다(이슈 본문·첨부는 GitHub에만).
 *  - 악성 입력 방어: 보내는 모든 텍스트는 sanitize(제어문자·개행 제거, 길이 제한), 서버도 동일하게 재검증.
 *    공유 키(X-Adcloser-Key)는 속도 제한을 위한 1차 관문일 뿐이고, 진짜 방어는 서버의 레이트리밋·형식/크기 검증·이미지 매직바이트 검사다.
 *  - 첨부는 시스템 선택기(SAF)로만 받는다. 파일 바이트를 실행·역직렬화하지 않는다. 서버 전송은 이미지 1장(png/jpeg/webp)만,
 *    개수·용량·MIME을 검증하고, 영상·대용량은 '다른 앱으로 공유' 폴백으로 보낸다.
 *  - 진단 정보에는 개인정보가 들어가지 않는다(앱 버전·기기 모델·광고 패키지/플래그뿐).
 *  - GitHub 토큰·SMTP 등 어떤 비밀값도 APK에 들어있지 않다.
 */
public class ReportActivity extends Activity {

    private static final int REQ_PICK = 1001;
    private static final int MAX_ATTACH = 5;
    private static final long MAX_BYTES = 50L * 1024 * 1024;   // 50 MB per file

    // ── Report delivery (stateless proxy → GitHub issue) ───────────────
    /** Stable pointer. The proxy's real address (sslip.io, follows the home line's public IP) lives here, not in the APK. */
    private static final String POINTER_URL =
            "https://raw.githubusercontent.com/JaekunE2/adcloser/main/endpoint.json";
    /** Shared app key — only a speed bump; the server's rate-limit + validation is the real defense. Not a secret token. */
    private static final String APP_KEY = "3be50e2a3b7c31f106c6a6c455530f3c";
    /** Stable, locale-independent type codes the server expects (chip order). */
    private static final String[] TYPE_CODES = { "ad-not-closing", "false-tap", "malfunction", "other" };
    /** Raw image bytes cap we base64 into the request (server hard-caps at 8 MB; stay under the 11 MB body limit). */
    private static final long MAX_SEND_IMAGE = 6L * 1024 * 1024;

    private static final int C_BG     = 0xFFF4F6F9;
    private static final int C_CARD   = 0xFFFFFFFF;
    private static final int C_ACCENT = 0xFF3B5BDB;   // indigo
    private static final int C_ACCENT2= 0xFF1F2937;   // dark slate
    private static final int C_TEXT   = 0xFF1F2937;
    private static final int C_SUB    = 0xFF6B7280;
    private static final int C_LINE   = 0xFFE5E7EB;
    private static final int C_CHIPBG = 0xFFEFF1F5;

    private SharedPreferences prefs;
    private EditText emailField;
    private EditText descField;
    private TextView diagView;
    private LinearLayout attachBox;
    private Button sendBtn;
    private volatile boolean sending = false;
    private final List<Uri> attachments = new ArrayList<>();
    private String[] TYPES;
    private int selectedType = 0;
    private final List<TextView> chips = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);

        TYPES = new String[]{
                getString(R.string.type_notclose),
                getString(R.string.type_falsetap),
                getString(R.string.type_malfunction),
                getString(R.string.type_other)
        };

        ScrollView outer = new ScrollView(this);
        outer.setBackgroundColor(C_BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, dp(24));
        outer.addView(root);

        // ── Header ──────────────────────────────────────────────
        TextView title = new TextView(this);
        title.setText(getString(R.string.report_title));
        title.setTextSize(24);
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText(getString(R.string.report_sub));
        sub.setTextSize(13);
        sub.setTextColor(C_SUB);
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        // ── Card: 받는 사람 ─────────────────────────────────────
        LinearLayout c1 = card(root);
        label(c1, getString(R.string.lbl_email));
        emailField = new EditText(this);
        emailField.setHint(getString(R.string.hint_email));
        emailField.setSingleLine(true);
        emailField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        emailField.setText(prefs.getString(Prefs.REPORT_EMAIL, ""));
        emailField.setTextColor(C_TEXT);
        emailField.setTextSize(15);
        emailField.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                prefs.edit().putString(Prefs.REPORT_EMAIL, s.toString().trim()).apply();
            }
        });
        c1.addView(emailField);
        hint(c1, getString(R.string.hint_email_note));

        // ── Card: 문제 유형 ─────────────────────────────────────
        LinearLayout c2 = card(root);
        label(c2, getString(R.string.lbl_type));
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        // simple wrap: two rows of chips
        LinearLayout r1 = new LinearLayout(this); r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout r2 = new LinearLayout(this); r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setPadding(0, dp(8), 0, 0);
        for (int i = 0; i < TYPES.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setText(TYPES[i]);
            chip.setTextSize(13);
            chip.setPadding(dp(14), dp(9), dp(14), dp(9));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.rightMargin = dp(8);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(v -> { selectedType = idx; styleChips(); updateDiag(); });
            chips.add(chip);
            (i < 2 ? r1 : r2).addView(chip);
        }
        c2.addView(r1);
        c2.addView(r2);
        styleChips();

        // ── Card: 설명 ──────────────────────────────────────────
        LinearLayout c3 = card(root);
        label(c3, getString(R.string.lbl_desc));
        descField = new EditText(this);
        descField.setHint(getString(R.string.hint_desc));
        descField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        descField.setMinLines(4);
        descField.setGravity(Gravity.TOP | Gravity.START);
        descField.setTextColor(C_TEXT);
        descField.setTextSize(15);
        c3.addView(descField);

        // ── Card: 첨부 ──────────────────────────────────────────
        LinearLayout c4 = card(root);
        label(c4, getString(R.string.lbl_attach));
        hint(c4, getString(R.string.attach_hint, MAX_ATTACH));
        Button pick = accentButton(getString(R.string.btn_attach), false);
        pick.setOnClickListener(v -> pickMedia());
        c4.addView(pick);
        attachBox = new LinearLayout(this);
        attachBox.setOrientation(LinearLayout.VERTICAL);
        attachBox.setPadding(0, dp(6), 0, 0);
        c4.addView(attachBox);

        // ── Card: 진단 정보 ─────────────────────────────────────
        LinearLayout c5 = card(root);
        label(c5, getString(R.string.lbl_diag));
        hint(c5, getString(R.string.diag_hint));
        diagView = new TextView(this);
        diagView.setTextSize(12);
        diagView.setTextColor(C_SUB);
        diagView.setTypeface(Typeface.MONOSPACE);
        diagView.setBackgroundColor(0xFFF8F9FB);
        diagView.setPadding(dp(10), dp(10), dp(10), dp(10));
        diagView.setTextIsSelectable(true);
        c5.addView(diagView);

        // ── Send buttons ────────────────────────────────────────
        sendBtn = accentButton(getString(R.string.btn_send_report), true);
        LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) sendBtn.getLayoutParams();
        blp.topMargin = dp(10);
        sendBtn.setOnClickListener(v -> sendToServer());
        root.addView(sendBtn);

        Button share = accentButton(getString(R.string.btn_send_share), false);
        LinearLayout.LayoutParams blp2 = (LinearLayout.LayoutParams) share.getLayoutParams();
        blp2.topMargin = dp(8);
        share.setOnClickListener(v -> send(false));
        root.addView(share);

        TextView footer = new TextView(this);
        footer.setText(getString(R.string.report_footer));
        footer.setTextSize(11);
        footer.setTextColor(C_SUB);
        footer.setPadding(dp(2), dp(14), dp(2), 0);
        root.addView(footer);

        setContentView(outer);
        updateDiag();
    }

    // ── UI helpers ──────────────────────────────────────────────

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), C_LINE);
        c.setBackground(bg);
        int p = dp(14);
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
        t.setTextColor(C_ACCENT2);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(8));
        parent.addView(t);
    }

    private void hint(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(11);
        t.setTextColor(C_SUB);
        t.setPadding(0, dp(6), 0, 0);
        parent.addView(t);
    }

    private Button accentButton(String text, boolean filled) {
        Button bt = new Button(this);
        bt.setText(text);
        bt.setAllCaps(false);
        bt.setTextSize(15);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        if (filled) {
            bg.setColor(C_ACCENT);
            bt.setTextColor(Color.WHITE);
        } else {
            bg.setColor(0x00000000);
            bg.setStroke(dp(1), C_ACCENT);
            bt.setTextColor(C_ACCENT);
        }
        bt.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        bt.setLayoutParams(lp);
        return bt;
    }

    private void styleChips() {
        for (int i = 0; i < chips.size(); i++) {
            TextView chip = chips.get(i);
            boolean on = (i == selectedType);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(20));
            bg.setColor(on ? C_ACCENT : C_CHIPBG);
            chip.setBackground(bg);
            chip.setTextColor(on ? Color.WHITE : C_TEXT);
            chip.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    // ── Attachments (system picker only; we never read the bytes) ───────

    private void pickMedia() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast(getString(R.string.toast_open_fail));
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null) return;
        List<Uri> picked = new ArrayList<>();
        ClipData cd = data.getClipData();
        if (cd != null) {
            for (int i = 0; i < cd.getItemCount(); i++) picked.add(cd.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            picked.add(data.getData());
        }
        for (Uri u : picked) {
            if (u == null) continue;
            if (attachments.size() >= MAX_ATTACH) { toast(getString(R.string.toast_max, MAX_ATTACH)); break; }
            if (!validAttachment(u)) continue;
            if (attachments.contains(u)) continue;
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { /* not all providers support this; read grant at send time */ }
            attachments.add(u);
        }
        renderAttachments();
    }

    /** Defensive validation: allow only image/video, cap size, so a hostile file can't be smuggled in. */
    private boolean validAttachment(Uri u) {
        try {
            String type = getContentResolver().getType(u);
            if (type == null || !(type.startsWith("image/") || type.startsWith("video/"))) {
                toast(getString(R.string.toast_image_only));
                return false;
            }
            long size = -1;
            Cursor cs = getContentResolver().query(u, null, null, null, null);
            if (cs != null) {
                try {
                    int si = cs.getColumnIndex(OpenableColumns.SIZE);
                    if (cs.moveToFirst() && si >= 0 && !cs.isNull(si)) size = cs.getLong(si);
                } finally { cs.close(); }
            }
            if (size > MAX_BYTES) { toast(getString(R.string.toast_too_big)); return false; }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void renderAttachments() {
        attachBox.removeAllViews();
        for (final Uri u : attachments) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            TextView name = new TextView(this);
            name.setText("📎 " + displayName(u));
            name.setTextSize(13);
            name.setTextColor(C_TEXT);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            name.setLayoutParams(nlp);
            row.addView(name);
            TextView rm = new TextView(this);
            rm.setText(getString(R.string.attach_remove));
            rm.setTextSize(13);
            rm.setTextColor(0xFFC0392B);
            rm.setPadding(dp(10), 0, dp(4), 0);
            rm.setOnClickListener(v -> { attachments.remove(u); renderAttachments(); });
            row.addView(rm);
            attachBox.addView(row);
        }
    }

    private String displayName(Uri u) {
        try {
            Cursor cs = getContentResolver().query(u, null, null, null, null);
            if (cs != null) {
                try {
                    int ni = cs.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (cs.moveToFirst() && ni >= 0 && !cs.isNull(ni)) return sanitize(cs.getString(ni), 60);
                } finally { cs.close(); }
            }
        } catch (Exception ignored) { }
        return getString(R.string.attach_default_name);
    }

    // ── Diagnostics (no personal data) ──────────────────────────

    private void updateDiag() {
        diagView.setText(buildDiagnostics());
    }

    private String buildDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.diag_type)).append(": ").append(TYPES[selectedType]).append('\n');
        sb.append(getString(R.string.diag_appver)).append(": ").append(appVersion()).append('\n');
        sb.append(getString(R.string.diag_device)).append(": ").append(sanitize(Build.MANUFACTURER + " " + Build.MODEL, 60)).append('\n');
        sb.append(getString(R.string.diag_android)).append(": ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append(getString(R.string.diag_service)).append(": ").append(isServiceEnabled() ? getString(R.string.diag_on) : getString(R.string.diag_off)).append('\n');
        sb.append(getString(R.string.diag_count)).append(": ").append(prefs.getInt(Prefs.COUNT, 0)).append('\n');
        String lastAd = prefs.getString(Prefs.LAST_AD, "");
        if (!TextUtils.isEmpty(lastAd)) sb.append(getString(R.string.diag_lastad)).append(": ").append(sanitize(lastAd, 400)).append('\n');
        String log = prefs.getString(Prefs.LOG, "");
        if (!TextUtils.isEmpty(log)) {
            sb.append(getString(R.string.diag_recent)).append(":\n");
            String[] lines = log.split("\n");
            for (int i = 0; i < Math.min(5, lines.length); i++) sb.append("  ").append(sanitize(lines[i], 120)).append('\n');
        }
        String s = sb.toString();
        if (s.length() > 2000) s = s.substring(0, 2000);
        return s;
    }

    private String appVersion() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Exception e) { return "?"; }
    }

    private boolean isServiceEnabled() {
        try {
            String flat = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(flat)) return false;
            return flat.contains(getPackageName() + "/" + AdCloserService.class.getName())
                    || flat.contains(getPackageName() + "/.AdCloserService");
        } catch (Exception e) { return false; }
    }

    // ── Send (email / share intent only) ────────────────────────

    private void send(boolean preferEmail) {
        String email = sanitize(prefs.getString(Prefs.REPORT_EMAIL, ""), 120).replaceAll("\\s", "");
        String subject = sanitize(getString(R.string.report_subject, TYPES[selectedType]), 120);
        String desc = sanitizeMultiline(descField.getText() == null ? "" : descField.getText().toString(), 4000);
        String body = (desc.isEmpty() ? "" : desc + "\n\n") + getString(R.string.diag_section) + "\n" + buildDiagnostics();

        try {
            Intent intent;
            if (attachments.isEmpty()) {
                if (preferEmail && !email.isEmpty()) {
                    // Pure email, no attachment → mailto gives the cleanest compose UX.
                    intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
                    intent.putExtra(Intent.EXTRA_EMAIL, new String[]{email});
                    intent.putExtra(Intent.EXTRA_SUBJECT, subject);
                    intent.putExtra(Intent.EXTRA_TEXT, body);
                    startActivity(Intent.createChooser(intent, getString(R.string.chooser_email)));
                    return;
                }
                intent = new Intent(Intent.ACTION_SEND);
                intent.setType("text/plain");
            } else if (attachments.size() == 1) {
                intent = new Intent(Intent.ACTION_SEND);
                intent.setType(mimeFor(attachments));
                intent.putExtra(Intent.EXTRA_STREAM, attachments.get(0));
            } else {
                intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
                intent.setType(mimeFor(attachments));
                ArrayList<Uri> list = new ArrayList<>(attachments);
                intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, list);
            }
            if (!email.isEmpty()) intent.putExtra(Intent.EXTRA_EMAIL, new String[]{email});
            intent.putExtra(Intent.EXTRA_SUBJECT, subject);
            intent.putExtra(Intent.EXTRA_TEXT, body);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (!attachments.isEmpty()) {
                // attach URIs to the ClipData too, so the read grant reliably reaches the target app
                ClipData clip = ClipData.newUri(getContentResolver(), "attachment", attachments.get(0));
                for (int i = 1; i < attachments.size(); i++)
                    clip.addItem(new ClipData.Item(attachments.get(i)));
                intent.setClipData(clip);
            }
            startActivity(Intent.createChooser(intent, preferEmail ? getString(R.string.chooser_email) : getString(R.string.chooser_share)));
        } catch (Exception e) {
            toast(getString(R.string.toast_no_app));
        }
    }

    // ── Send to the stateless proxy → GitHub issue (primary path) ───────

    private void sendToServer() {
        if (sending) return;
        final String typeCode = TYPE_CODES[Math.max(0, Math.min(selectedType, TYPE_CODES.length - 1))];
        String emailOpt = sanitize(prefs.getString(Prefs.REPORT_EMAIL, ""), 120).replaceAll("\\s", "");
        final String desc = sanitizeMultiline(
                (emailOpt.isEmpty() ? "" : getString(R.string.diag_contact) + ": " + emailOpt + "\n")
                        + (descField.getText() == null ? "" : descField.getText().toString()), 4000);
        final String diag = sanitizeMultiline(buildDiagnostics(), 4000);
        final String ver = appVersion();

        // one image only; video / oversized goes through the Share fallback
        final Uri imageUri = firstImageUnder(MAX_SEND_IMAGE);
        final String imageMime = imageUri == null ? null : normalizeImageMime(getContentResolver().getType(imageUri));
        final boolean videoNote = hasVideoAttachment() || (imageUri == null && !attachments.isEmpty());

        sending = true;
        sendBtn.setEnabled(false);
        sendBtn.setText(getString(R.string.toast_sending));

        new Thread(() -> {
            String err = null; int issueNo = -1;
            try {
                String endpoint = resolveEndpoint();
                JSONObject o = new JSONObject();
                o.put("type", typeCode);
                o.put("description", desc);
                o.put("diagnostics", diag);
                o.put("appVersion", ver);
                if (imageUri != null && imageMime != null) {
                    byte[] bytes = readAllBytes(imageUri, MAX_SEND_IMAGE);
                    if (bytes != null && bytes.length > 0) {
                        JSONObject im = new JSONObject();
                        im.put("mime", imageMime);
                        im.put("b64", Base64.encodeToString(bytes, Base64.NO_WRAP));
                        o.put("image", im);
                    }
                }
                issueNo = postReport(endpoint, o.toString());
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String ferr = err; final int fno = issueNo;
            runOnUiThread(() -> {
                sending = false;
                sendBtn.setEnabled(true);
                sendBtn.setText(getString(R.string.btn_send_report));
                if (ferr == null) {
                    toast(fno > 0 ? getString(R.string.toast_sent, fno) : getString(R.string.toast_sent_ok));
                    if (videoNote) toast(getString(R.string.toast_video_share));
                } else {
                    toast(getString(R.string.toast_send_fail));
                }
            });
        }).start();
    }

    /** Read the current proxy address from the stable GitHub pointer. */
    private String resolveEndpoint() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(POINTER_URL).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Accept", "application/json");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new Exception("pointer " + code);
            String url = new JSONObject(readStream(c.getInputStream(), 4096)).optString("url", "");
            if (!url.startsWith("https://")) throw new Exception("bad endpoint");
            return url;
        } finally {
            c.disconnect();
        }
    }

    private int postReport(String endpoint, String json) throws Exception {
        URL u = new URL(endpoint.replaceAll("/+$", "") + "/report");
        HttpsURLConnection c = (HttpsURLConnection) u.openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("X-Adcloser-Key", APP_KEY);
        byte[] out = json.getBytes("UTF-8");
        c.setFixedLengthStreamingMode(out.length);
        OutputStream os = c.getOutputStream();
        os.write(out);
        os.close();
        int code = c.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
        String body = is == null ? "" : readStream(is, 2048);
        c.disconnect();
        if (code < 200 || code >= 300) throw new Exception("server " + code);
        try { return new JSONObject(body).optInt("issue", -1); } catch (Exception e) { return -1; }
    }

    private static String readStream(InputStream is, int cap) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[2048]; int n, total = 0;
        while ((n = is.read(buf)) != -1) { total += n; if (total > cap) break; bo.write(buf, 0, n); }
        is.close();
        return bo.toString("UTF-8");
    }

    /** Stream the attachment bytes; return null if it exceeds the cap (so we skip the image, text still sends). */
    private byte[] readAllBytes(Uri u, long cap) {
        try {
            InputStream is = getContentResolver().openInputStream(u);
            if (is == null) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n; long total = 0;
            while ((n = is.read(buf)) != -1) {
                total += n;
                if (total > cap) { is.close(); return null; }
                bo.write(buf, 0, n);
            }
            is.close();
            return bo.toByteArray();
        } catch (Exception e) { return null; }
    }

    private Uri firstImageUnder(long cap) {
        for (Uri u : attachments) {
            String t = getContentResolver().getType(u);
            if (t != null && t.startsWith("image/") && normalizeImageMime(t) != null) {
                long sz = sizeOf(u);
                if (sz < 0 || sz <= cap) return u;
            }
        }
        return null;
    }

    private boolean hasVideoAttachment() {
        for (Uri u : attachments) {
            String t = getContentResolver().getType(u);
            if (t != null && t.startsWith("video/")) return true;
        }
        return false;
    }

    private long sizeOf(Uri u) {
        try {
            Cursor cs = getContentResolver().query(u, null, null, null, null);
            if (cs != null) {
                try {
                    int si = cs.getColumnIndex(OpenableColumns.SIZE);
                    if (cs.moveToFirst() && si >= 0 && !cs.isNull(si)) return cs.getLong(si);
                } finally { cs.close(); }
            }
        } catch (Exception ignored) { }
        return -1;
    }

    /** Server accepts only png/jpeg/webp. Returns the canonical MIME or null to skip. */
    private static String normalizeImageMime(String t) {
        if (t == null) return null;
        if (t.equals("image/png")) return "image/png";
        if (t.equals("image/jpeg") || t.equals("image/jpg")) return "image/jpeg";
        if (t.equals("image/webp")) return "image/webp";
        return null;
    }

    private String mimeFor(List<Uri> us) {
        boolean img = false, vid = false;
        for (Uri u : us) {
            String t = getContentResolver().getType(u);
            if (t == null) continue;
            if (t.startsWith("image/")) img = true;
            else if (t.startsWith("video/")) vid = true;
        }
        if (img && !vid) return "image/*";
        if (vid && !img) return "video/*";
        return "*/*";
    }

    // ── Sanitization ────────────────────────────────────────────

    /** Strip control characters (incl. CR/LF/TAB) and cap length. Blocks header injection and oversized payloads. */
    private static String sanitize(CharSequence in, int maxLen) {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < in.length() && sb.length() < maxLen; i++) {
            char c = in.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') { sb.append(' '); continue; }
            if (c < 0x20) continue;            // drop other control chars
            sb.append(c);
        }
        return sb.toString().trim();
    }

    /** Like sanitize() but keeps newlines (for the email BODY, which is not header-sensitive). */
    private static String sanitizeMultiline(CharSequence in, int maxLen) {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < in.length() && sb.length() < maxLen; i++) {
            char c = in.charAt(i);
            if (c == '\r') continue;
            if (c == '\n' || c == '\t') { sb.append(c); continue; }
            if (c < 0x20) continue;
            sb.append(c);
        }
        return sb.toString().trim();
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
