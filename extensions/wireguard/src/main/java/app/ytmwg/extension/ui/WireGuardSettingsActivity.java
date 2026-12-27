package app.ytmwg.extension.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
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
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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
 * Built-in adaptive light/dark WireGuard settings screen embedded in YouTube Music.
 * Uses pure Android Framework views so it never depends on external layout resources or AndroidX.
 */
@SuppressWarnings("unused")
public final class WireGuardSettingsActivity extends Activity {
    private static final int REQUEST_PICK_CONF = 4091;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private SettingsUiKit ui;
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
        boolean isDark = SettingsUiKit.isDarkMode(this);
        setTheme(isDark
                ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        WireGuardEngine.setContext(this);
        ui = new SettingsUiKit(this, isDark);

        applySystemBarColors();

        View content = buildContentView();
        disableForceDark(content);
        setContentView(content);
        clearMorpheWindowFilter();
        loadSavedValues();
        refreshBatteryBanner();
        refreshStatusAndLogs();
    }

    private void disableForceDark(View view) {
        if (Build.VERSION.SDK_INT >= 29 && view != null) {
            view.setForceDarkAllowed(false);
        }
    }

    private boolean preDrawFilterGuardInstalled;

    /**
     * Morphe's Light Theme for YouTube Music ({@code ThemeFilterPatch}) attaches an inversion
     * {@code ColorMatrixColorFilter} (or {@code RenderEffect}) to every Activity window's DecorView
     * asynchronously via WindowManager listeners. Because this screen renders its own native
     * light/dark palette matching {@code ThemeColorPatch.isInverted()}, strip any window filter
     * both immediately and in an {@code OnPreDrawListener} so our light UI is never double-inverted
     * back into dark mode.
     */
    private void clearMorpheWindowFilter() {
        if (getWindow() == null) {
            return;
        }
        View decor = getWindow().getDecorView();
        if (decor == null) {
            return;
        }
        stripWindowFilters(decor);
        if (!preDrawFilterGuardInstalled) {
            preDrawFilterGuardInstalled = true;
            decor.getViewTreeObserver().addOnPreDrawListener(() -> {
                stripWindowFilters(decor);
                return true;
            });
        }
    }

    private static void stripWindowFilters(View decor) {
        clearLayerFilter(decor);
        if (decor instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) decor;
            if (vg.getChildCount() > 0) {
                clearLayerFilter(vg.getChildAt(0));
            }
        }
        clearLayerFilter(decor.findViewById(android.R.id.content));
    }

    private static void clearLayerFilter(View view) {
        if (view == null) {
            return;
        }
        if (view.getLayerType() != View.LAYER_TYPE_NONE) {
            view.setLayerType(View.LAYER_TYPE_NONE, null);
            view.setLayerPaint(null);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            view.setRenderEffect(null);
        }
    }

    @SuppressWarnings("deprecation")
    private void applySystemBarColors() {
        if (getWindow() == null) {
            return;
        }
        getWindow().setStatusBarColor(ui.colorBg);
        getWindow().setNavigationBarColor(ui.colorBg);
        View decor = getWindow().getDecorView();
        if (decor != null) {
            disableForceDark(decor);
            int flags = decor.getSystemUiVisibility();
            int lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (ui.isDark) {
                flags &= ~lightFlags;
            } else {
                flags |= lightFlags;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        clearMorpheWindowFilter();
    }

    @Override
    protected void onResume() {
        super.onResume();
        clearMorpheWindowFilter();
        refreshBatteryBanner();
        refreshStatusAndLogs();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            clearMorpheWindowFilter();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdownNow();
    }

    private View buildContentView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(ui.colorBg);
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(32));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, ui.dp(16));

        TextView backBtn = new TextView(this);
        backBtn.setText("←");
        backBtn.setTextColor(ui.colorText);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        backBtn.setPadding(ui.dp(4), ui.dp(4), ui.dp(14), ui.dp(4));
        backBtn.setOnClickListener(v -> finish());
        header.addView(backBtn);

        TextView title = new TextView(this);
        title.setText("WireGuard 내장 프록시");
        title.setTextColor(ui.colorText);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusBadge = new TextView(this);
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusBadge.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        statusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(statusBadge);

        root.addView(header);

        // Info note
        TextView note = new TextView(this);
        note.setText("시스템 VPN(VpnService)을 사용하지 않고 YouTube Music 내부 통신만 WireGuard로 터널링합니다. "
                + "AdGuard 등 다른 VPN과 동시에 사용할 수 있습니다.");
        note.setTextColor(ui.colorSubtext);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        note.setPadding(0, 0, 0, ui.dp(14));
        root.addView(note);

        // Battery optimization warning banner (visible only when Android battery optimization is enabled)
        batteryWarningCard = new LinearLayout(this);
        batteryWarningCard.setOrientation(LinearLayout.VERTICAL);
        batteryWarningCard.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        batteryWarningCard.setBackground(ui.makeRoundedBg(ui.colorWarnBg, ui.colorWarn, ui.dp(14)));
        batteryWarningCard.setVisibility(View.GONE);

        TextView batTitle = new TextView(this);
        batTitle.setText("⚠ 배터리 최적화 켜짐 (화면 꺼짐 시 끊김 원인)");
        batTitle.setTextColor(ui.colorWarn);
        batTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        batTitle.setTypeface(Typeface.DEFAULT_BOLD);
        batteryWarningCard.addView(batTitle);

        TextView batDesc = new TextView(this);
        batDesc.setText("화면이 꺼지면 Android가 백그라운드 네트워크를 차단(EPERM)해 다음 곡 재생이 멈출 수 있습니다. "
                + "앱 정보 → 배터리에서 '제한 없음'으로 설정하세요.");
        batDesc.setTextColor(ui.colorText);
        batDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        batDesc.setPadding(0, ui.dp(4), 0, ui.dp(10));
        batteryWarningCard.addView(batDesc);

        Button batBtn = ui.makePrimaryButton("배터리 '제한 없음' 설정 열기", ui.colorWarnBtnBg, ui.colorWarnBtnText);
        batBtn.setOnClickListener(v -> openAppBatterySettings());
        batteryWarningCard.addView(batBtn);

        LinearLayout.LayoutParams batLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        batLp.bottomMargin = ui.dp(12);
        root.addView(batteryWarningCard, batLp);

        // Master toggle card
        LinearLayout toggleCard = ui.makeCard();
        enableSwitch = ui.makeSwitchRow(toggleCard, "WireGuard 프록시 사용",
                "켜면 YouTube Music 네트워크가 아래 .conf 설정을 통해 통신합니다.", null);
        root.addView(toggleCard);
        ui.addSpacer(root, 12);

        // Config card
        LinearLayout confCard = ui.makeCard();
        TextView confHeader = new TextView(this);
        confHeader.setText("WireGuard 설정 (.conf)");
        confHeader.setTextColor(ui.colorText);
        confHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        confHeader.setTypeface(Typeface.DEFAULT_BOLD);
        confCard.addView(confHeader);

        TextView confHint = new TextView(this);
        confHint.setText("Surfshark 등에서 발급받은 WireGuard .conf 파일을 불러오거나 아래에 직접 붙여넣으세요.");
        confHint.setTextColor(ui.colorSubtext);
        confHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        confHint.setPadding(0, ui.dp(4), 0, ui.dp(10));
        confCard.addView(confHint);

        // Import / Paste / Clear buttons row
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, 0, 0, ui.dp(10));

        Button importBtn = ui.makeSecondaryButton(".conf 불러오기");
        importBtn.setOnClickListener(v -> openConfFilePicker());
        btnRow.addView(importBtn, ui.weightParams(1f, 0, ui.dp(6)));

        Button pasteBtn = ui.makeSecondaryButton("붙여넣기");
        pasteBtn.setOnClickListener(v -> pasteFromClipboard());
        btnRow.addView(pasteBtn, ui.weightParams(1f, ui.dp(3), ui.dp(3)));

        Button clearBtn = ui.makeSecondaryButton("지우기");
        clearBtn.setOnClickListener(v -> configInput.setText(""));
        btnRow.addView(clearBtn, ui.weightParams(0.7f, ui.dp(6), 0));

        confCard.addView(btnRow);

        configInput = new EditText(this);
        configInput.setHint("[Interface]\nPrivateKey = ...\nAddress = 10.14.0.2/16\nDNS = 162.252.172.57\n\n[Peer]\nPublicKey = ...\nAllowedIPs = 0.0.0.0/0\nEndpoint = jp-tok.prod.surfshark.com:51820");
        configInput.setHintTextColor(ui.colorHint);
        configInput.setTextColor(ui.colorText);
        configInput.setTypeface(Typeface.MONOSPACE);
        configInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        configInput.setGravity(Gravity.TOP | Gravity.START);
        configInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        configInput.setMinLines(8);
        configInput.setMaxLines(14);
        configInput.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        configInput.setBackground(ui.makeRoundedBg(ui.colorInput, ui.colorBorder, ui.dp(10)));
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
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        summaryView.setTypeface(Typeface.DEFAULT_BOLD);
        summaryView.setPadding(ui.dp(2), ui.dp(10), ui.dp(2), 0);
        confCard.addView(summaryView);

        root.addView(confCard);
        ui.addSpacer(root, 12);

        // Advanced options card
        LinearLayout optCard = ui.makeCard();
        disableQuicSwitch = ui.makeSwitchRow(optCard, "QUIC 프로토콜 비활성화 (권장)",
                "Cronet의 UDP QUIC이 프록시를 우회하거나 끊기는 문제를 방지합니다.", null);
        ui.addDivider(optCard);
        allowFallbackSwitch = ui.makeSwitchRow(optCard, "연결 실패 시 직접 연결 허용",
                "끄면(권장) WireGuard 오류 시 한국 IP 노출을 막기 위해 통신을 차단합니다.", null);
        ui.addDivider(optCard);
        verboseLogSwitch = ui.makeSwitchRow(optCard, "상세 디버그 로그",
                "WireGuard 핸드셰이크/패킷 상세 로그를 아래에 출력합니다.", null);
        ui.addDivider(optCard);
        keepPlayingSwitch = ui.makeSwitchRow(optCard, "최근 앱에서 지워도 백그라운드 재생 유지",
                "삼성뮤직처럼 최근 앱에서 닫아도 음악이 계속 재생됩니다. (배터리 설정 '제한 없음' 권장)",
                (buttonView, isChecked) -> WireGuardConfig.setKeepPlayingOnTaskRemoved(this, isChecked));
        root.addView(optCard);
        ui.addSpacer(root, 14);

        // Action buttons
        testBtn = ui.makePrimaryButton("저장 및 연결 테스트 (YouTube/Google IP 확인)", ui.colorPrimaryAction, Color.WHITE);
        testBtn.setOnClickListener(v -> runSaveAndTest());
        root.addView(testBtn);
        ui.addSpacer(root, 8);

        Button saveRestartBtn = ui.makePrimaryButton("저장 후 YouTube Music 재시작", ui.colorAccent, Color.WHITE);
        saveRestartBtn.setOnClickListener(v -> saveAndRestartApp());
        root.addView(saveRestartBtn);

        testResultView = new TextView(this);
        testResultView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        testResultView.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        testResultView.setVisibility(View.GONE);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        trLp.topMargin = ui.dp(10);
        root.addView(testResultView, trLp);

        ui.addSpacer(root, 16);

        // Logs card (fixed-height scrollable box with Copy / Clear / Refresh buttons)
        LinearLayout logCard = ui.makeCard();
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView logTitle = new TextView(this);
        logTitle.setText("엔진 로그");
        logTitle.setTextColor(ui.colorText);
        logTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logHeader.addView(logTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button copyLogBtn = ui.makeCompactButton("복사");
        copyLogBtn.setOnClickListener(v -> copyLogsToClipboard());
        logHeader.addView(copyLogBtn, ui.marginRightParams(ui.dp(6)));

        Button clearLogBtn = ui.makeCompactButton("지우기");
        clearLogBtn.setOnClickListener(v -> {
            WireGuardEngine.clearLogs();
            refreshStatusAndLogs();
            Toast.makeText(this, "로그를 지웠습니다.", Toast.LENGTH_SHORT).show();
        });
        logHeader.addView(clearLogBtn, ui.marginRightParams(ui.dp(6)));

        Button refreshLogBtn = ui.makeCompactButton("새로고침");
        refreshLogBtn.setOnClickListener(v -> refreshStatusAndLogs());
        logHeader.addView(refreshLogBtn);
        logCard.addView(logHeader);

        logScrollView = ui.createNestedScrollView();

        logsView = new TextView(this);
        logsView.setTextColor(ui.colorSubtext);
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
                ui.dp(240)
        );
        logScrollLp.topMargin = ui.dp(10);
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
            summaryView.setTextColor(ui.colorOk);
            summaryView.setText("✓ 유효한 설정\nEndpoint: " + res.endpoint
                    + "\nAddress: " + res.address
                    + "\nDNS: " + res.dns
                    + " | MTU: " + res.mtu);
        } else {
            summaryView.setTextColor(
                    text == null || text.trim().isEmpty() ? ui.colorSubtext : ui.colorWarn);
            summaryView.setText("⚠ " + res.error);
        }
    }

    private void refreshStatusAndLogs() {
        if (WireGuardEngine.isRunning()) {
            statusBadge.setText("실행 중 :" + WireGuardEngine.getPort());
            statusBadge.setTextColor(ui.colorOkBadgeText);
            statusBadge.setBackground(ui.makeRoundedBg(ui.colorOk, ui.colorOk, ui.dp(12)));
        } else {
            statusBadge.setText("중지됨");
            statusBadge.setTextColor(ui.colorSubtext);
            statusBadge.setBackground(ui.makeRoundedBg(ui.colorCard, ui.colorBorder, ui.dp(12)));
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
        testResultView.setTextColor(ui.colorSubtext);
        testResultView.setBackground(ui.makeRoundedBg(ui.colorCard, ui.colorBorder, ui.dp(10)));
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
                testResultView.setTextColor(result.success ? ui.colorOk : ui.colorErr);
                testResultView.setBackground(ui.makeRoundedBg(
                        ui.colorCard,
                        result.success ? ui.colorOk : ui.colorErr,
                        ui.dp(10)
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
}
