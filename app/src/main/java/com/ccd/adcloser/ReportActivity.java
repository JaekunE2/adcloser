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

import java.util.ArrayList;
import java.util.List;

/**
 * 광고 오동작 신고 화면.
 *
 * 설계 원칙 (보안):
 *  - 서버로 전송하지 않는다. 인터넷 권한도 없다. 사용자가 고른 메일/공유 앱을 통해서만 나간다.
 *    → 수신 서버가 없으므로 "이상한 데이터·악성 페이로드 주입" 같은 서버 공격면이 존재하지 않는다.
 *  - 보내는 모든 텍스트는 sanitize(제어문자·개행 제거, 길이 제한)한다.
 *    → 광고 앱이 심어 놓은 악의적 라벨이 메일 제목 헤더에 개행을 끼워 넣는(header injection) 것을 막는다.
 *  - 첨부는 시스템 선택기(SAF)로만 받는다. 파일 바이트를 우리가 열거나 파싱하지 않는다(실행·역직렬화 없음).
 *    개수·용량·MIME 타입을 검증하고, 이상하면 조용히 거른다.
 *  - 진단 정보에는 개인정보가 들어가지 않는다(앱 버전·기기 모델·광고 패키지/플래그뿐).
 */
public class ReportActivity extends Activity {

    private static final int REQ_PICK = 1001;
    private static final int MAX_ATTACH = 5;
    private static final long MAX_BYTES = 50L * 1024 * 1024;   // 50 MB per file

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
    private final List<Uri> attachments = new ArrayList<>();
    private final String[] TYPES = {
            "광고가 안 닫혀요", "광고가 아닌데 눌러요", "앱이 멈추거나 오작동", "기타"
    };
    private int selectedType = 0;
    private final List<TextView> chips = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE);

        ScrollView outer = new ScrollView(this);
        outer.setBackgroundColor(C_BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, dp(24));
        outer.addView(root);

        // ── Header ──────────────────────────────────────────────
        TextView title = new TextView(this);
        title.setText("광고 오동작 신고");
        title.setTextSize(24);
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("안 닫히는 광고, 잘못 눌리는 화면, 앱 오작동을 알려주세요. "
                + "서버로 보내지 않고, 고르신 메일/공유 앱으로만 전송됩니다.");
        sub.setTextSize(13);
        sub.setTextColor(C_SUB);
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        // ── Card: 받는 사람 ─────────────────────────────────────
        LinearLayout c1 = card(root);
        label(c1, "받는 사람 (이메일)");
        emailField = new EditText(this);
        emailField.setHint("you@example.com");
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
        hint(c1, "이 기기에만 저장됩니다. 비워두면 보낼 때 앱을 직접 고릅니다.");

        // ── Card: 문제 유형 ─────────────────────────────────────
        LinearLayout c2 = card(root);
        label(c2, "문제 유형");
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
        label(c3, "자세한 설명");
        descField = new EditText(this);
        descField.setHint("어떤 앱의 어떤 광고였는지, 어떻게 동작했는지 적어주세요.");
        descField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        descField.setMinLines(4);
        descField.setGravity(Gravity.TOP | Gravity.START);
        descField.setTextColor(C_TEXT);
        descField.setTextSize(15);
        c3.addView(descField);

        // ── Card: 첨부 ──────────────────────────────────────────
        LinearLayout c4 = card(root);
        label(c4, "스크린샷 · 영상 첨부");
        hint(c4, "먼저 스크린샷이나 화면 녹화를 찍은 뒤 첨부하세요. 최대 " + MAX_ATTACH + "개, 파일당 50MB.");
        Button pick = accentButton("＋ 스크린샷 / 영상 첨부", false);
        pick.setOnClickListener(v -> pickMedia());
        c4.addView(pick);
        attachBox = new LinearLayout(this);
        attachBox.setOrientation(LinearLayout.VERTICAL);
        attachBox.setPadding(0, dp(6), 0, 0);
        c4.addView(attachBox);

        // ── Card: 진단 정보 ─────────────────────────────────────
        LinearLayout c5 = card(root);
        label(c5, "함께 보내는 진단 정보");
        hint(c5, "개인정보는 포함되지 않습니다. 보내기 전에 아래 내용을 확인하세요.");
        diagView = new TextView(this);
        diagView.setTextSize(12);
        diagView.setTextColor(C_SUB);
        diagView.setTypeface(Typeface.MONOSPACE);
        diagView.setBackgroundColor(0xFFF8F9FB);
        diagView.setPadding(dp(10), dp(10), dp(10), dp(10));
        diagView.setTextIsSelectable(true);
        c5.addView(diagView);

        // ── Send buttons ────────────────────────────────────────
        Button sendMail = accentButton("이메일로 보내기", true);
        LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) sendMail.getLayoutParams();
        blp.topMargin = dp(10);
        sendMail.setOnClickListener(v -> send(true));
        root.addView(sendMail);

        Button share = accentButton("다른 앱으로 공유", false);
        LinearLayout.LayoutParams blp2 = (LinearLayout.LayoutParams) share.getLayoutParams();
        blp2.topMargin = dp(8);
        share.setOnClickListener(v -> send(false));
        root.addView(share);

        TextView footer = new TextView(this);
        footer.setText("이 앱은 서버로 아무것도 전송하지 않습니다. 인터넷 권한이 없으며, "
                + "리포트는 사용자가 선택한 메일/공유 앱을 통해서만 나갑니다.");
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
            toast("첨부를 열 수 없습니다.");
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
            if (attachments.size() >= MAX_ATTACH) { toast("첨부는 최대 " + MAX_ATTACH + "개입니다."); break; }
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
                toast("이미지/영상만 첨부할 수 있습니다.");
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
            if (size > MAX_BYTES) { toast("50MB가 넘는 파일은 첨부할 수 없습니다."); return false; }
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
            rm.setText("삭제");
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
        return "첨부 파일";
    }

    // ── Diagnostics (no personal data) ──────────────────────────

    private void updateDiag() {
        diagView.setText(buildDiagnostics());
    }

    private String buildDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("유형: ").append(TYPES[selectedType]).append('\n');
        sb.append("앱 버전: ").append(appVersion()).append('\n');
        sb.append("기기: ").append(sanitize(Build.MANUFACTURER + " " + Build.MODEL, 60)).append('\n');
        sb.append("안드로이드: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("접근성 서비스: ").append(isServiceEnabled() ? "켜짐" : "꺼짐").append('\n');
        sb.append("지금까지 닫은 광고: ").append(prefs.getInt(Prefs.COUNT, 0)).append("개\n");
        String lastAd = prefs.getString(Prefs.LAST_AD, "");
        if (!TextUtils.isEmpty(lastAd)) sb.append("직전 광고: ").append(sanitize(lastAd, 400)).append('\n');
        String log = prefs.getString(Prefs.LOG, "");
        if (!TextUtils.isEmpty(log)) {
            sb.append("최근 기록:\n");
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
        String subject = sanitize("[광고 자동닫기] 신고: " + TYPES[selectedType], 120);
        String desc = sanitizeMultiline(descField.getText() == null ? "" : descField.getText().toString(), 4000);
        String body = (desc.isEmpty() ? "" : desc + "\n\n") + "--- 진단 정보 ---\n" + buildDiagnostics();

        try {
            Intent intent;
            if (attachments.isEmpty()) {
                if (preferEmail && !email.isEmpty()) {
                    // Pure email, no attachment → mailto gives the cleanest compose UX.
                    intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
                    intent.putExtra(Intent.EXTRA_EMAIL, new String[]{email});
                    intent.putExtra(Intent.EXTRA_SUBJECT, subject);
                    intent.putExtra(Intent.EXTRA_TEXT, body);
                    startActivity(Intent.createChooser(intent, "이메일 앱 선택"));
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
            startActivity(Intent.createChooser(intent, preferEmail ? "이메일 앱 선택" : "공유할 앱 선택"));
        } catch (Exception e) {
            toast("보낼 앱을 찾지 못했습니다.");
        }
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
