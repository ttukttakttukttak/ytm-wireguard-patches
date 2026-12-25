package app.ytmwg.extension.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.ytmwg.extension.WireGuardConfig;
import app.ytmwg.extension.WireGuardEngine;

/**
 * Built-in dark-themed WireGuard settings screen embedded in YouTube Music.
 * Uses pure Android Framework views so it never depends on external layout resources or AndroidX.
 */
@SuppressWarnings("unused")
public final class WireGuardSettingsActivity extends Activity {
    private static final int REQUEST_PICK_CONF = 4091;

    private static final int COLOR_BG = 0xFF0F0F0F;
    private static final int COLOR_CARD = 0xFF1C1C1E;
    private static final int COLOR_INPUT = 0xFF141416;
    private static final int COLOR_BORDER = 0xFF2E2E32;
    private static final int COLOR_TEXT = 0xFFF5F5F7;
    private static final int COLOR_SUBTEXT = 0xFFA0A0A8;
    private static final int COLOR_ACCENT = 0xFFFF2D55;
    private static final int COLOR_OK = 0xFF30D158;
    private static final int COLOR_WARN = 0xFFFF9F0A;
    private static final int COLOR_ERR = 0xFFFF453A;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private TextView statusBadge;
    private Switch enableSwitch;
    private Switch disableQuicSwitch;
    private Switch allowFallbackSwitch;
    private Switch verboseLogSwitch;
    private Switch keepPlayingSwitch;
    private EditText configInput;
    private TextView summaryView;
    private TextView testResultView;
    private LinearLayout batteryWarningCard;
    private ScrollView logScrollView;
    private TextView logsView;
    private Button testBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar);
        super.onCreate(savedInstanceState);
        WireGuardEngine.setContext(this);

        if (getWindow() != null) {
            getWindow().setStatusBarColor(COLOR_BG);
            getWindow().setNavigationBarColor(COLOR_BG);
        }

        setContentView(buildContentView());
        loadSavedValues();
        refreshBatteryBanner();
        refreshStatusAndLogs();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshBatteryBanner();
        refreshStatusAndLogs();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdownNow();
    }

    private View buildContentView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(32));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(16));

        TextView backBtn = new TextView(this);
        backBtn.setText("←");
        backBtn.setTextColor(COLOR_TEXT);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        backBtn.setPadding(dp(4), dp(4), dp(14), dp(4));
        backBtn.setOnClickListener(v -> finish());
        header.addView(backBtn);

        TextView title = new TextView(this);
        title.setText("WireGuard 내장 프록시");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, titleLp);

        statusBadge = new TextView(this);
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        statusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(statusBadge);

        root.addView(header);

        // Info note
        TextView note = new TextView(this);
        note.setText("시스템 VPN(VpnService)을 사용하지 않고 YouTube Music 내부 통신만 WireGuard로 터널링합니다. "
                + "AdGuard 등 다른 VPN과 동시에 사용할 수 있습니다.");
        note.setTextColor(COLOR_SUBTEXT);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        note.setPadding(0, 0, 0, dp(14));
        root.addView(note);

        // Battery optimization warning banner (visible only when Android battery optimization is enabled)
        batteryWarningCard = new LinearLayout(this);
        batteryWarningCard.setOrientation(LinearLayout.VERTICAL);
        batteryWarningCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        batteryWarningCard.setBackground(makeRoundedBg(0xFF2B2110, COLOR_WARN, dp(14)));
        batteryWarningCard.setVisibility(View.GONE);

        TextView batTitle = new TextView(this);
        batTitle.setText("⚠ 배터리 최적화 켜짐 (화면 꺼짐 시 끊김 원인)");
        batTitle.setTextColor(COLOR_WARN);
        batTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        batTitle.setTypeface(Typeface.DEFAULT_BOLD);
        batteryWarningCard.addView(batTitle);

        TextView batDesc = new TextView(this);
        batDesc.setText("화면이 꺼지면 Android가 백그라운드 네트워크를 차단(EPERM)해 다음 곡 재생이 멈출 수 있습니다. "
                + "앱 정보 → 배터리에서 '제한 없음'으로 설정하세요.");
        batDesc.setTextColor(COLOR_TEXT);
        batDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        batDesc.setPadding(0, dp(4), 0, dp(10));
        batteryWarningCard.addView(batDesc);

        Button batBtn = makePrimaryButton("배터리 '제한 없음' 설정 열기", COLOR_WARN, Color.BLACK);
        batBtn.setOnClickListener(v -> openAppBatterySettings());
        batteryWarningCard.addView(batBtn);

        LinearLayout.LayoutParams batLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        batLp.bottomMargin = dp(12);
        root.addView(batteryWarningCard, batLp);

        // Master toggle card
        LinearLayout toggleCard = makeCard();
        enableSwitch = makeSwitchRow(toggleCard, "WireGuard 프록시 사용",
                "켜면 YouTube Music 네트워크가 아래 .conf 설정을 통해 통신합니다.", null);
        root.addView(toggleCard);
        addSpacer(root, 12);

        // Config card
        LinearLayout confCard = makeCard();
        TextView confHeader = new TextView(this);
        confHeader.setText("WireGuard 설정 (.conf)");
        confHeader.setTextColor(COLOR_TEXT);
        confHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        confHeader.setTypeface(Typeface.DEFAULT_BOLD);
        confCard.addView(confHeader);

        TextView confHint = new TextView(this);
        confHint.setText("Surfshark 등에서 발급받은 WireGuard .conf 파일을 불러오거나 아래에 직접 붙여넣으세요.");
        confHint.setTextColor(COLOR_SUBTEXT);
        confHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        confHint.setPadding(0, dp(4), 0, dp(10));
        confCard.addView(confHint);

        // Import / Paste / Clear buttons row
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, 0, 0, dp(10));

        Button importBtn = makeSecondaryButton(".conf 불러오기");
        importBtn.setOnClickListener(v -> openConfFilePicker());
        btnRow.addView(importBtn, weightParams(1f, 0, dp(6)));

        Button pasteBtn = makeSecondaryButton("붙여넣기");
        pasteBtn.setOnClickListener(v -> pasteFromClipboard());
        btnRow.addView(pasteBtn, weightParams(1f, dp(3), dp(3)));

        Button clearBtn = makeSecondaryButton("지우기");
        clearBtn.setOnClickListener(v -> configInput.setText(""));
        btnRow.addView(clearBtn, weightParams(0.7f, dp(6), 0));

        confCard.addView(btnRow);

        configInput = new EditText(this);
        configInput.setHint("[Interface]\nPrivateKey = ...\nAddress = 10.14.0.2/16\nDNS = 162.252.172.57\n\n[Peer]\nPublicKey = ...\nAllowedIPs = 0.0.0.0/0\nEndpoint = jp-tok.prod.surfshark.com:51820");
        configInput.setHintTextColor(0xFF55555E);
        configInput.setTextColor(COLOR_TEXT);
        configInput.setTypeface(Typeface.MONOSPACE);
        configInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        configInput.setGravity(Gravity.TOP | Gravity.START);
        configInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        configInput.setMinLines(8);
        configInput.setMaxLines(14);
        configInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        configInput.setBackground(makeRoundedBg(COLOR_INPUT, COLOR_BORDER, dp(10)));
        configInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateConfigSummary(s.toString());
            }
        });
        confCard.addView(configInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        summaryView = new TextView(this);
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        summaryView.setPadding(dp(2), dp(10), dp(2), 0);
        confCard.addView(summaryView);

        root.addView(confCard);
        addSpacer(root, 12);

        // Advanced options card
        LinearLayout optCard = makeCard();
        disableQuicSwitch = makeSwitchRow(optCard, "QUIC 프로토콜 비활성화 (권장)",
                "Cronet의 UDP QUIC이 프록시를 우회하거나 끊기는 문제를 방지합니다.", null);
        addDivider(optCard);
        allowFallbackSwitch = makeSwitchRow(optCard, "연결 실패 시 직접 연결 허용",
                "끄면(권장) WireGuard 오류 시 한국 IP 노출을 막기 위해 통신을 차단합니다.", null);
        addDivider(optCard);
        verboseLogSwitch = makeSwitchRow(optCard, "상세 디버그 로그",
                "WireGuard 핸드셰이크/패킷 상세 로그를 아래에 출력합니다.", null);
        addDivider(optCard);
        keepPlayingSwitch = makeSwitchRow(optCard, "최근 앱에서 지워도 백그라운드 재생 유지",
                "삼성뮤직처럼 최근 앱에서 닫아도 음악이 계속 재생됩니다. (배터리 설정 '제한 없음' 권장)",
                (buttonView, isChecked) -> WireGuardConfig.setKeepPlayingOnTaskRemoved(this, isChecked));
        root.addView(optCard);
        addSpacer(root, 14);

        // Action buttons
        testBtn = makePrimaryButton("저장 및 연결 테스트 (YouTube/Google IP 확인)", 0xFF2563EB, Color.WHITE);
        testBtn.setOnClickListener(v -> runSaveAndTest());
        root.addView(testBtn);
        addSpacer(root, 8);

        Button saveRestartBtn = makePrimaryButton("저장 후 YouTube Music 재시작", COLOR_ACCENT, Color.WHITE);
        saveRestartBtn.setOnClickListener(v -> saveAndRestartApp());
        root.addView(saveRestartBtn);

        testResultView = new TextView(this);
        testResultView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        testResultView.setPadding(dp(12), dp(10), dp(12), dp(10));
        testResultView.setVisibility(View.GONE);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        trLp.topMargin = dp(10);
        root.addView(testResultView, trLp);

        addSpacer(root, 16);

        // Logs card (fixed-height scrollable box with Copy / Clear / Refresh buttons)
        LinearLayout logCard = makeCard();
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView logTitle = new TextView(this);
        logTitle.setText("엔진 로그");
        logTitle.setTextColor(COLOR_TEXT);
        logTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logHeader.addView(logTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button copyLogBtn = makeCompactButton("복사");
        copyLogBtn.setOnClickListener(v -> copyLogsToClipboard());
        logHeader.addView(copyLogBtn, marginRightParams(dp(6)));

        Button clearLogBtn = makeCompactButton("지우기");
        clearLogBtn.setOnClickListener(v -> {
            WireGuardEngine.clearLogs();
            refreshStatusAndLogs();
            Toast.makeText(this, "로그를 지웠습니다.", Toast.LENGTH_SHORT).show();
        });
        logHeader.addView(clearLogBtn, marginRightParams(dp(6)));

        Button refreshLogBtn = makeCompactButton("새로고침");
        refreshLogBtn.setOnClickListener(v -> refreshStatusAndLogs());
        logHeader.addView(refreshLogBtn);
        logCard.addView(logHeader);

        logScrollView = new ScrollView(this) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                    if (getParent() != null && (canScrollVertically(1) || canScrollVertically(-1))) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        logScrollView.setBackground(makeRoundedBg(COLOR_INPUT, COLOR_BORDER, dp(10)));
        logScrollView.setPadding(dp(10), dp(8), dp(10), dp(8));
        logScrollView.setVerticalScrollBarEnabled(true);
        logScrollView.setScrollbarFadingEnabled(false);
        logScrollView.setNestedScrollingEnabled(true);
        logScrollView.setSmoothScrollingEnabled(true);

        logsView = new TextView(this);
        logsView.setTextColor(COLOR_SUBTEXT);
        logsView.setTypeface(Typeface.MONOSPACE);
        logsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logsView.setClickable(false);
        logsView.setFocusable(false);
        logScrollView.addView(logsView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout.LayoutParams logScrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(240)
        );
        logScrollLp.topMargin = dp(10);
        logCard.addView(logScrollView, logScrollLp);

        root.addView(logCard);

        return scroll;
    }

    private void loadSavedValues() {
        enableSwitch.setChecked(WireGuardConfig.isEnabled(this));
        disableQuicSwitch.setChecked(WireGuardConfig.isDisableQuic(this));
        allowFallbackSwitch.setChecked(WireGuardConfig.isAllowDirectFallback(this));
        verboseLogSwitch.setChecked(WireGuardConfig.isVerboseLogging(this));
        keepPlayingSwitch.setChecked(WireGuardConfig.isKeepPlayingOnTaskRemoved(this));
        String savedConf = WireGuardConfig.getConfigText(this);
        configInput.setText(savedConf);
        updateConfigSummary(savedConf);
    }

    private void updateConfigSummary(String text) {
        WireGuardConfig.ValidationResult res = WireGuardConfig.validate(text);
        if (res.valid) {
            summaryView.setTextColor(COLOR_OK);
            summaryView.setText("✓ 유효한 설정\nEndpoint: " + res.endpoint
                    + "\nAddress: " + res.address
                    + "\nDNS: " + res.dns
                    + " | MTU: " + res.mtu);
        } else {
            summaryView.setTextColor(text == null || text.trim().isEmpty() ? COLOR_SUBTEXT : COLOR_WARN);
            summaryView.setText("⚠ " + res.error);
        }
    }

    private void refreshStatusAndLogs() {
        if (WireGuardEngine.isRunning()) {
            statusBadge.setText("실행 중 :" + WireGuardEngine.getPort());
            statusBadge.setTextColor(Color.BLACK);
            statusBadge.setBackground(makeRoundedBg(COLOR_OK, COLOR_OK, dp(12)));
        } else {
            statusBadge.setText("중지됨");
            statusBadge.setTextColor(COLOR_SUBTEXT);
            statusBadge.setBackground(makeRoundedBg(COLOR_CARD, COLOR_BORDER, dp(12)));
        }
        String logs = WireGuardEngine.getLogs();
        logsView.setText(logs.isEmpty() ? "(아직 로그가 없습니다)" : logs);
        if (logScrollView != null) {
            logScrollView.post(() -> logScrollView.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void refreshBatteryBanner() {
        if (batteryWarningCard == null) {
            return;
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            batteryWarningCard.setVisibility(ignoring ? View.GONE : View.VISIBLE);
        } catch (Throwable ignored) {
            batteryWarningCard.setVisibility(View.GONE);
        }
    }

    private void openAppBatterySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.fromParts("package", getPackageName(), null));
            startActivity(intent);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                Toast.makeText(this, "설정 화면을 열 수 없습니다: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void copyLogsToClipboard() {
        String logs = WireGuardEngine.getLogs();
        if (logs == null || logs.trim().isEmpty()) {
            Toast.makeText(this, "복사할 로그가 없습니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ytmwg_logs", logs));
            Toast.makeText(this, "엔진 로그를 복사했습니다.", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean saveCurrentInputs(boolean forceEnableForTest) {
        String conf = configInput.getText().toString();
        boolean enabled = forceEnableForTest || enableSwitch.isChecked();
        if (enabled) {
            WireGuardConfig.ValidationResult res = WireGuardConfig.validate(conf);
            if (!res.valid) {
                Toast.makeText(this, res.error, Toast.LENGTH_LONG).show();
                return false;
            }
        }
        WireGuardConfig.saveAll(
                this,
                enableSwitch.isChecked(),
                conf,
                disableQuicSwitch.isChecked(),
                allowFallbackSwitch.isChecked(),
                verboseLogSwitch.isChecked()
        );
        return true;
    }

    private void runSaveAndTest() {
        String conf = configInput.getText().toString();
        WireGuardConfig.ValidationResult res = WireGuardConfig.validate(conf);
        if (!res.valid) {
            Toast.makeText(this, res.error, Toast.LENGTH_LONG).show();
            return;
        }

        // Save current settings (temporarily enabling for test if switch is off, then restoring)
        boolean originalEnabled = enableSwitch.isChecked();
        WireGuardConfig.saveAll(
                this,
                true,
                conf,
                disableQuicSwitch.isChecked(),
                allowFallbackSwitch.isChecked(),
                verboseLogSwitch.isChecked()
        );

        testBtn.setEnabled(false);
        testBtn.setText("연결 테스트 중...");
        testResultView.setVisibility(View.VISIBLE);
        testResultView.setTextColor(COLOR_SUBTEXT);
        testResultView.setBackground(makeRoundedBg(COLOR_CARD, COLOR_BORDER, dp(10)));
        testResultView.setText("WireGuard 터널을 열고 외부 IP를 조회하는 중...");

        ioExecutor.execute(() -> {
            WireGuardEngine.TestResult result = WireGuardEngine.testConnection(this);
            if (!originalEnabled) {
                WireGuardConfig.setEnabled(this, false);
                WireGuardEngine.stop();
            }
            mainHandler.post(() -> {
                testBtn.setEnabled(true);
                testBtn.setText("저장 및 연결 테스트 (YouTube/Google IP 확인)");
                testResultView.setText(result.summary);
                testResultView.setTextColor(result.success ? COLOR_OK : COLOR_ERR);
                testResultView.setBackground(makeRoundedBg(
                        COLOR_CARD,
                        result.success ? COLOR_OK : COLOR_ERR,
                        dp(10)
                ));
                refreshStatusAndLogs();
            });
        });
    }

    private void saveAndRestartApp() {
        if (!saveCurrentInputs(false)) {
            return;
        }
        if (!enableSwitch.isChecked()) {
            WireGuardEngine.stop();
        }
        Toast.makeText(this, "설정이 저장되었습니다. 앱을 재시작합니다.", Toast.LENGTH_SHORT).show();

        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(launch);
        }
        finishAffinity();
        Runtime.getRuntime().exit(0);
    }

    private void openConfFilePicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQUEST_PICK_CONF);
        } catch (Throwable t) {
            Toast.makeText(this, "파일 선택기를 열 수 없습니다: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_CONF && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) {
                readUriIntoEditor(uri);
            }
        }
    }

    private void readUriIntoEditor(Uri uri) {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) {
                Toast.makeText(this, "파일을 읽을 수 없습니다.", Toast.LENGTH_SHORT).show();
                return;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 64 * 1024) {
                        break;
                    }
                }
            }
            configInput.setText(sb.toString().trim());
            Toast.makeText(this, ".conf 파일을 불러왔습니다.", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "파일 읽기 오류: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void pasteFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            Toast.makeText(this, "클립보드가 비어 있습니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
            CharSequence text = clip.getItemAt(0).coerceToText(this);
            if (text != null) {
                configInput.setText(text.toString().trim());
                Toast.makeText(this, "클립보드에서 붙여넣었습니다.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.setBackground(makeRoundedBg(COLOR_CARD, COLOR_BORDER, dp(14)));
        return card;
    }

    private Switch makeSwitchRow(
            LinearLayout parent,
            String titleText,
            String descText,
            CompoundButton.OnCheckedChangeListener extraListener
    ) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(titleText);
        t.setTextColor(COLOR_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        textCol.addView(t);

        TextView d = new TextView(this);
        d.setText(descText);
        d.setTextColor(COLOR_SUBTEXT);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        d.setPadding(0, dp(2), dp(8), 0);
        textCol.addView(d);

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pill = new TextView(this);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setPadding(dp(7), dp(3), dp(7), dp(3));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.rightMargin = dp(8);
        row.addView(pill, pillLp);

        Switch sw = new Switch(this);
        sw.setShowText(false);
        sw.setTrackDrawable(makeSwitchTrackDrawable());
        sw.setThumbDrawable(makeSwitchThumbDrawable());
        sw.setSwitchMinWidth(dp(48));
        updateSwitchPill(pill, false);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            updateSwitchPill(pill, isChecked);
            if (extraListener != null) {
                extraListener.onCheckedChanged(buttonView, isChecked);
            }
        });
        row.addView(sw);
        parent.addView(row);
        return sw;
    }

    private void updateSwitchPill(TextView pill, boolean checked) {
        if (checked) {
            pill.setText("ON");
            pill.setTextColor(COLOR_OK);
            pill.setBackground(makeRoundedBg(0xFF143520, COLOR_OK, dp(8)));
        } else {
            pill.setText("OFF");
            pill.setTextColor(0xFF9898A2);
            pill.setBackground(makeRoundedBg(0xFF28282E, 0xFF4C4C56, dp(8)));
        }
    }

    private StateListDrawable makeSwitchTrackDrawable() {
        GradientDrawable onTrack = new GradientDrawable();
        onTrack.setShape(GradientDrawable.RECTANGLE);
        onTrack.setCornerRadius(dp(14));
        onTrack.setColor(COLOR_OK);
        onTrack.setSize(dp(48), dp(28));

        GradientDrawable offTrack = new GradientDrawable();
        offTrack.setShape(GradientDrawable.RECTANGLE);
        offTrack.setCornerRadius(dp(14));
        offTrack.setColor(0xFF4A4A54);
        offTrack.setStroke(dp(1), 0xFF70707C);
        offTrack.setSize(dp(48), dp(28));

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_checked}, onTrack);
        sld.addState(new int[]{}, offTrack);
        return sld;
    }

    private StateListDrawable makeSwitchThumbDrawable() {
        GradientDrawable onThumb = new GradientDrawable();
        onThumb.setShape(GradientDrawable.OVAL);
        onThumb.setColor(Color.WHITE);
        onThumb.setStroke(dp(2), COLOR_OK);
        onThumb.setSize(dp(24), dp(24));

        GradientDrawable offThumb = new GradientDrawable();
        offThumb.setShape(GradientDrawable.OVAL);
        offThumb.setColor(0xFFDCDCE2);
        offThumb.setStroke(dp(2), 0xFF4A4A54);
        offThumb.setSize(dp(24), dp(24));

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_checked}, onThumb);
        sld.addState(new int[]{}, offThumb);
        return sld;
    }

    private Button makePrimaryButton(String text, int bgColor, int textColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        b.setBackground(makeRoundedBg(bgColor, bgColor, dp(12)));
        return b;
    }

    private Button makeSecondaryButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(COLOR_TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setBackground(makeRoundedBg(0xFF2A2A2E, COLOR_BORDER, dp(8)));
        b.setMinHeight(dp(36));
        b.setMinimumHeight(dp(36));
        return b;
    }

    private Button makeCompactButton(String text) {
        Button b = makeSecondaryButton(text);
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(32));
        b.setMinimumHeight(dp(32));
        return b;
    }

    private LinearLayout.LayoutParams marginRightParams(int rightMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.rightMargin = rightMarginPx;
        return lp;
    }

    private GradientDrawable makeRoundedBg(int fillColor, int strokeColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setStroke(dp(1), strokeColor);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private void addDivider(LinearLayout parent) {
        View v = new View(this);
        v.setBackgroundColor(COLOR_BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(8);
        parent.addView(v, lp);
    }

    private void addSpacer(LinearLayout parent, int heightDp) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
    }

    private LinearLayout.LayoutParams weightParams(float weight, int leftMargin, int rightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.leftMargin = leftMargin;
        lp.rightMargin = rightMargin;
        return lp;
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                getResources().getDisplayMetrics()
        ));
    }
}
