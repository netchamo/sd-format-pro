package com.netchamo.sdformat;

import android.animation.ArgbEvaluator;
import android.animation.LayoutTransition;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.netchamo.sdformat.core.CancelledException;
import com.netchamo.sdformat.core.FormatOptions;
import com.netchamo.sdformat.core.Formatter;
import com.netchamo.sdformat.core.FsType;
import com.netchamo.sdformat.core.Inspector;
import com.netchamo.sdformat.core.Layout;
import com.netchamo.sdformat.core.Preset;
import com.netchamo.sdformat.core.Progress;
import com.netchamo.sdformat.core.SdSpec;
import com.netchamo.sdformat.core.SurfaceTest;
import com.netchamo.sdformat.usb.ScsiDisk;
import com.netchamo.sdformat.usb.UsbMassStorage;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.netchamo.sdformat.USB_PERMISSION";
    private static final long GB32 = 32_000_000_000L;

    private static final String[] FS_NAMES = {"FAT32", "exFAT", "FAT16"};
    private static final FsType[] FS_VALUES = {FsType.FAT32, FsType.EXFAT, FsType.FAT16};
    private static final String[] CLUSTER_NAMES = {"אוטומטי (מומלץ)", "512B", "1KB", "2KB", "4KB", "8KB", "16KB", "32KB",
            "64KB", "128KB", "256KB", "512KB", "1MB"};
    private static final int[] CLUSTER_VALUES = {0, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536, 131072, 262144,
            524288, 1048576};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private UsbManager usb;

    private UsbMassStorage storage;
    private final List<ScsiDisk> cards = new ArrayList<>();
    private ScsiDisk disk;
    private Inspector.Report report;

    private Preset preset = Preset.SD_STANDARD;
    private final List<View> presetRows = new ArrayList<>();
    private volatile boolean cancel;
    private boolean busy;
    private Layout plannedLayout;
    private FormatOptions plannedOptions;

    // views
    private StatusLamp lamp;
    private LinearLayout deviceCard, content;
    private TextView deviceState;
    private GradientDrawable deviceCardBg;
    private int cardStroke = 0xFF2A2F3A;
    private ValueAnimator strokeAnim;
    private TextView deviceTitle, deviceInfo, labelNote, plan, progStage, progDetail, log;
    private Spinner lunSpinner, spFs, spCluster, spAlign;
    private Button btnConnect, btnInternal, btnFormat, btnCancel, btnTestQuick, btnTestFull, btnInspect;
    private EditText label, maxGb;
    private Switch swLimit32, swMbr, swFull;
    private LinearLayout presetList, customBox, progressCard;
    private ProgressBar progBar;
    private ScrollView scroll;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        edgeToEdge();
        usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        bindViews();
        buildPresets();
        setupOptions();

        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_USB_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, f);
        }

        log("מוכן. חבר קורא כרטיסים USB.");
        setStatus(Status.NONE, "ממתין לחיבור");
        updatePlan();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(usbReceiver);
        } catch (Exception ignored) {
            // not registered
        }
        cancel = true;
        exec.shutdownNow();
        closeStorage();
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            UsbDevice d = deviceExtra(intent);
            if (d != null && UsbMassStorage.findInterface(d) != null && !busy) connect(d);
        }
    }

    @SuppressWarnings("deprecation")
    private static UsbDevice deviceExtra(Intent i) {
        if (Build.VERSION.SDK_INT >= 33) return i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        return i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent.getAction();
            UsbDevice d = deviceExtra(intent);
            if (ACTION_USB_PERMISSION.equals(a)) {
                if (d != null && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    openStorage(d);
                } else {
                    log("לא ניתנה הרשאה לגשת לקורא.");
                    setStatus(Status.NONE, "לא ניתנה הרשאה");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a)) {
                if (d != null && UsbMassStorage.findInterface(d) != null && !busy) {
                    log("זוהה התקן USB חדש: " + safeName(d));
                    connect(d);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                if (d != null && storage != null && d.getDeviceId() == storage.getDevice().getDeviceId()) {
                    log("הקורא נותק.");
                    cancel = true;
                    closeStorage();
                    showNoDevice();
                }
            }
        }
    };

    // ------------------------------------------------------------------ views

    private void bindViews() {
        scroll = findViewById(R.id.scroll);
        lamp = findViewById(R.id.statusLamp);
        deviceCard = findViewById(R.id.deviceCard);
        deviceState = findViewById(R.id.deviceState);
        content = findViewById(R.id.content);
        deviceCardBg = new GradientDrawable();
        deviceCardBg.setColor(getColor(R.color.card));
        deviceCardBg.setCornerRadius(dp(22));
        deviceCardBg.setStroke(dp(1.5f), cardStroke);
        deviceCard.setBackground(deviceCardBg);
        deviceTitle = findViewById(R.id.deviceTitle);
        deviceInfo = findViewById(R.id.deviceInfo);
        lunSpinner = findViewById(R.id.lunSpinner);
        btnConnect = findViewById(R.id.btnConnect);
        btnInternal = findViewById(R.id.btnInternal);
        presetList = findViewById(R.id.presetList);
        label = findViewById(R.id.label);
        labelNote = findViewById(R.id.labelNote);
        swLimit32 = findViewById(R.id.swLimit32);
        customBox = findViewById(R.id.customBox);
        spFs = findViewById(R.id.spFs);
        spCluster = findViewById(R.id.spCluster);
        spAlign = findViewById(R.id.spAlign);
        maxGb = findViewById(R.id.maxGb);
        swMbr = findViewById(R.id.swMbr);
        swFull = findViewById(R.id.swFull);
        plan = findViewById(R.id.plan);
        btnFormat = findViewById(R.id.btnFormat);
        progressCard = findViewById(R.id.progressCard);
        progStage = findViewById(R.id.progStage);
        progBar = findViewById(R.id.progBar);
        progDetail = findViewById(R.id.progDetail);
        btnCancel = findViewById(R.id.btnCancel);
        btnTestQuick = findViewById(R.id.btnTestQuick);
        btnTestFull = findViewById(R.id.btnTestFull);
        btnInspect = findViewById(R.id.btnInspect);
        log = findViewById(R.id.log);

        btnConnect.setOnClickListener(v -> onConnectClicked());
        btnInternal.setOnClickListener(v -> onInternalClicked());
        btnFormat.setOnClickListener(v -> onFormatClicked());
        btnCancel.setOnClickListener(v -> {
            cancel = true;
            btnCancel.setEnabled(false);
            progStage.setText("מבטל…");
        });
        btnTestQuick.setOnClickListener(v -> onTestClicked(SurfaceTest.Mode.QUICK));
        btnTestFull.setOnClickListener(v -> onTestClicked(SurfaceTest.Mode.FULL));
        btnInspect.setOnClickListener(v -> onInspectClicked());
        findViewById(R.id.btnCopyLog).setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("log", log.getText()));
            Toast.makeText(this, "היומן הועתק", Toast.LENGTH_SHORT).show();
        });
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void buildPresets() {
        LayoutTransition lt = presetList.getLayoutTransition();
        if (lt != null) lt.enableTransitionType(LayoutTransition.CHANGING);
        for (Preset p : Preset.values()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            row.setBackgroundResource(R.drawable.preset_bg);
            row.setPadding(dp(16), dp(14), dp(16), dp(14));
            LayoutTransition rowLt = new LayoutTransition();
            rowLt.enableTransitionType(LayoutTransition.CHANGING);
            row.setLayoutTransition(rowLt);
            LinearLayout.LayoutParams lp = matchWrap();
            lp.topMargin = dp(10);
            row.setLayoutParams(lp);

            TextView t = new TextView(this);
            t.setText(Bidi.fix(p.title));
            t.setTextColor(getColor(R.color.text));
            t.setTextSize(16);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setGravity(Gravity.CENTER);
            row.addView(t, matchWrap());

            TextView sub = new TextView(this);
            sub.setText(Bidi.fix(p.subtitle));
            sub.setTextColor(getColor(R.color.accent));
            sub.setTextSize(13);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(3), 0, 0);
            row.addView(sub, matchWrap());

            TextView d = new TextView(this);
            d.setText(Bidi.fix(p.description));
            d.setTextColor(getColor(R.color.text2));
            d.setTextSize(13);
            d.setGravity(Gravity.CENTER);
            d.setPadding(0, dp(8), 0, 0);
            d.setLineSpacing(0, 1.15f);
            d.setVisibility(View.GONE);
            row.addView(d, matchWrap());

            row.setOnClickListener(v -> selectPreset(p));
            row.setTag(p);
            presetList.addView(row);
            presetRows.add(row);
        }
        selectPreset(Preset.SD_STANDARD);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private void selectPreset(Preset p) {
        preset = p;
        for (View r : presetRows) {
            boolean on = r.getTag() == p;
            r.setSelected(on);
            ((LinearLayout) r).getChildAt(2).setVisibility(on ? View.VISIBLE : View.GONE);
        }
        customBox.setVisibility(p == Preset.CUSTOM ? View.VISIBLE : View.GONE);
        updatePlan();
    }

    /** Draw behind the status and navigation bars, and pad the content by their size so nothing hides. */
    @SuppressWarnings("deprecation")
    private void edgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        final View root = findViewById(R.id.scroll);
        final View box = findViewById(R.id.content);
        final int l0 = box.getPaddingLeft(), t0 = box.getPaddingTop(), r0 = box.getPaddingRight(), b0 = box.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((v, in) -> {
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = in.getInsets(WindowInsets.Type.ime());
                l = i.left; t = i.top; r = i.right; b = Math.max(i.bottom, ime.bottom);
            } else {
                l = in.getSystemWindowInsetLeft(); t = in.getSystemWindowInsetTop();
                r = in.getSystemWindowInsetRight(); b = in.getSystemWindowInsetBottom();
            }
            box.setPadding(l0 + l, t0 + t, r0 + r, b0 + b);
            return in;
        });
        root.requestApplyInsets();
    }

    private ArrayAdapter<String> adapter(String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    private void setupOptions() {
        spFs.setAdapter(adapter(FS_NAMES));
        spCluster.setAdapter(adapter(CLUSTER_NAMES));
        String[] al = new String[FormatOptions.Align.values().length];
        for (int i = 0; i < al.length; i++) al[i] = FormatOptions.Align.values()[i].label;
        spAlign.setAdapter(adapter(al));

        AdapterView.OnItemSelectedListener sel = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { updatePlan(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
        spFs.setOnItemSelectedListener(sel);
        spCluster.setOnItemSelectedListener(sel);
        spAlign.setOnItemSelectedListener(sel);
        lunSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position < cards.size() && cards.get(position) != disk) {
                    disk = cards.get(position);
                    report = null;
                    showDisk();
                    refreshReport();
                }
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        CompoundButton.OnCheckedChangeListener chk = (b, c) -> updatePlan();
        swLimit32.setOnCheckedChangeListener(chk);
        swMbr.setOnCheckedChangeListener(chk);
        swFull.setOnCheckedChangeListener(chk);
        TextWatcher tw = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { updatePlan(); }
        };
        label.addTextChangedListener(tw);
        maxGb.addTextChangedListener(tw);
    }

    private enum Status { NONE, WAIT, READY, ERROR }

    private void setStatus(Status s, String chip) {
        int c;
        boolean lit = true, fast = false;
        switch (s) {
            case READY: c = getColor(R.color.ok); break;
            case WAIT: c = getColor(R.color.warn); fast = true; break;
            case ERROR: c = getColor(R.color.danger); break;
            default: c = 0xFF5C6470; lit = false; break;
        }
        lamp.setState(c, lit, fast);

        deviceState.setText(Bidi.fix(chip));
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setCornerRadius(dp(999));
        chipBg.setColor(lit ? (c & 0x00FFFFFF) | 0x26000000 : 0xFF1C2028);
        deviceState.setBackground(chipBg);
        deviceState.setTextColor(lit ? c : getColor(R.color.text2));

        final int target = lit ? (c & 0x00FFFFFF) | 0xCC000000 : 0xFF2A2F3A;
        final int from = cardStroke;
        final int width = dp(lit ? 2f : 1.5f);
        if (strokeAnim != null) strokeAnim.cancel();
        strokeAnim = ValueAnimator.ofObject(new ArgbEvaluator(), from, target);
        strokeAnim.setDuration(450);
        strokeAnim.addUpdateListener(an -> {
            cardStroke = (int) an.getAnimatedValue();
            deviceCardBg.setStroke(width, cardStroke);
        });
        strokeAnim.start();
    }

    // ------------------------------------------------------------------ options & plan

    private FormatOptions currentOptions(long sectors) {
        FormatOptions base = new FormatOptions();
        base.label = label.getText().toString().trim();
        base.fullErase = swFull.isChecked();
        if (preset == Preset.MIXER_SD && swLimit32.isChecked()) base.maxPartitionBytes = GB32;
        if (preset == Preset.CUSTOM) {
            base.fs = FS_VALUES[Math.max(0, spFs.getSelectedItemPosition())];
            base.clusterBytes = CLUSTER_VALUES[Math.max(0, spCluster.getSelectedItemPosition())];
            base.align = FormatOptions.Align.values()[Math.max(0, spAlign.getSelectedItemPosition())];
            base.partitionTable = swMbr.isChecked();
            String g = maxGb.getText().toString().trim();
            if (!g.isEmpty()) {
                try {
                    base.maxPartitionBytes = Long.parseLong(g) * 1_000_000_000L;
                } catch (NumberFormatException ignored) {
                    base.maxPartitionBytes = 0;
                }
            }
        }
        return preset.options(sectors, base);
    }

    private void updatePlan() {
        plannedLayout = null;
        plannedOptions = null;
        boolean big = disk != null && disk.getBlockCount() > SdSpec.SDHC_MAX_SECTORS;
        swLimit32.setVisibility(preset == Preset.MIXER_SD && big ? View.VISIBLE : View.GONE);

        if (disk == null || !disk.present) {
            plan.setText("חבר קורא כרטיסים עם כרטיס כדי לראות בדיוק מה ייכתב.");
            labelNote.setText("עד 11 תווים. ב-FAT מותרות רק אותיות באנגלית, ספרות ורווח.");
            btnFormat.setEnabled(false);
            setToolsEnabled(false);
            return;
        }
        long sectors = disk.getBlockCount();
        FormatOptions o = currentOptions(sectors);

        String typed = label.getText().toString().trim();
        if (o.fs != FsType.EXFAT) {
            String clean = Formatter.fatLabel(typed);
            labelNote.setText(Bidi.fix(typed.equals(clean) || typed.isEmpty()
                    ? "עד 11 תווים. ב-FAT מותרות רק אותיות באנגלית, ספרות ורווח."
                    : "ב-FAT התווית תישמר כ: " + (clean.isEmpty() ? "(ללא שם)" : clean)));
        } else {
            labelNote.setText("ב-exFAT מותרים עד 11 תווים בכל שפה, כולל עברית.");
        }

        StringBuilder sb = new StringBuilder();
        try {
            Layout l = Layout.plan(sectors, o);
            plannedLayout = l;
            plannedOptions = o;
            sb.append("תוכנית: ").append(l.fs.label).append(" · cluster ").append(Layout.human(l.clusterBytes()));
            sb.append("\nנפח שמיש: ").append(Layout.human(l.usableBytes()));
            sb.append(" מתוך ").append(Layout.human(sectors * 512L));
            sb.append("\nטבלת מחיצות: ").append(l.partitionTable ? "MBR, מחיצה אחת מסוג 0x" + String.format("%02X", l.mbrType()) : "ללא");
            sb.append("\nיישור נתונים: ").append(Layout.human(l.boundaryUnit * 512L));
            if (l.partitionTable) sb.append(" · המחיצה מתחילה ב-").append(Layout.human(l.partStart * 512L));
            sb.append("\nמצב: ").append(o.fullErase ? "פירמוט מלא (איטי)" : "פירמוט מהיר");

            if (l.fs == FsType.FAT32 && sectors > SdSpec.SDHC_MAX_SECTORS && o.maxPartitionBytes == 0) {
                sb.append("\n\n⚠ FAT32 על כרטיס מעל 32GB אינו לפי התקן. רוב המיקסרים, הרכבים והנגנים קוראים אותו, אבל לא כולם.");
            }
            if (l.fs != FsType.EXFAT) sb.append("\nℹ ב-FAT מגבלת גודל קובץ בודד היא 4GB.");
            if (preset == Preset.MIXER_SD) {
                sb.append("\nℹ הקלטה ב-X-LIVE ו-WING מתחלקת אוטומטית לקבצים של עד 4GB, אז זה לא מפריע.");
            }
            if (disk.writeProtected) sb.append("\n\n⛔ הכרטיס מוגן מכתיבה – הזז את מתג הנעילה.");
            btnFormat.setEnabled(!busy && !disk.writeProtected);
        } catch (IllegalArgumentException e) {
            sb.append("⛔ ").append(e.getMessage());
            btnFormat.setEnabled(false);
        }
        plan.setText(Bidi.fix(sb.toString()));
        setToolsEnabled(!busy);
    }

    private void setToolsEnabled(boolean on) {
        boolean ok = on && disk != null && disk.present;
        btnTestQuick.setEnabled(ok && !disk.writeProtected);
        btnTestFull.setEnabled(ok && !disk.writeProtected);
        btnInspect.setEnabled(ok);
    }

    // ------------------------------------------------------------------ device handling

    private List<UsbDevice> massStorageDevices() {
        List<UsbDevice> list = new ArrayList<>();
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (UsbMassStorage.findInterface(d) != null) list.add(d);
        }
        return list;
    }

    private static String safeName(UsbDevice d) {
        String p = d.getProductName();
        return p == null ? String.format("%04X:%04X", d.getVendorId(), d.getProductId()) : p;
    }

    private void onConnectClicked() {
        if (busy) return;
        if (storage != null) {
            // refresh: re-scan the slots of the open reader
            UsbDevice d = storage.getDevice();
            closeStorage();
            connect(d);
            return;
        }
        List<UsbDevice> list = massStorageDevices();
        if (list.isEmpty()) {
            setStatus(Status.NONE, "לא נמצא קורא");
            new AlertDialog.Builder(this)
                    .setTitle("לא נמצא קורא כרטיסים")
                    .setMessage("ודא ש:\n• הקורא מחובר ישירות לשקע ה-USB-C, או דרך מתאם OTG.\n• OTG מופעל בהגדרות הטלפון (בחלק מהמכשירים, כמו שיאומי ו-OPPO, יש מתג \"OTG\" שנכבה אוטומטית).\n• הכרטיס נמצא בתוך הקורא.\n\nכשתחבר, האפליקציה תזהה את הקורא אוטומטית.")
                    .setPositiveButton("הבנתי", null)
                    .show();
            return;
        }
        if (list.size() == 1) {
            connect(list.get(0));
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = safeName(list.get(i));
        new AlertDialog.Builder(this)
                .setTitle("בחר התקן")
                .setItems(names, (dlg, which) -> connect(list.get(which)))
                .show();
    }

    private void connect(UsbDevice d) {
        if (usb.hasPermission(d)) {
            openStorage(d);
            return;
        }
        setStatus(Status.WAIT, "ממתין לאישור גישה");
        deviceTitle.setText("ממתין לאישור גישה…");
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, i, flags);
        usb.requestPermission(d, pi);
    }

    private void openStorage(UsbDevice d) {
        closeStorage();
        setStatus(Status.WAIT, "מתחבר…");
        deviceTitle.setText("מתחבר לקורא…");
        busy = true;
        exec.execute(() -> {
            UsbMassStorage ms = null;
            List<ScsiDisk> found = new ArrayList<>();
            String err = null;
            StringBuilder notes = new StringBuilder();
            try {
                ms = UsbMassStorage.open(usb, d);
                for (ScsiDisk s : ms.luns()) {
                    try {
                        s.init();
                        found.add(s);
                    } catch (Exception e) {
                        notes.append("חריץ ").append(s.getLun() + 1).append(": ").append(e.getMessage()).append('\n');
                    }
                }
            } catch (Exception e) {
                err = e.getMessage();
            }
            final UsbMassStorage fms = ms;
            final String ferr = err;
            ui.post(() -> {
                busy = false;
                if (ferr != null) {
                    if (fms != null) fms.close();
                    setStatus(Status.ERROR, "שגיאה בחיבור");
                    deviceTitle.setText("שגיאה בחיבור");
                    deviceInfo.setText(Bidi.fix(ferr));
                    log("שגיאה: " + ferr);
                    updatePlan();
                    return;
                }
                storage = fms;
                cards.clear();
                cards.addAll(found);
                if (notes.length() > 0) log(notes.toString().trim());
                btnConnect.setText("רענון");
                if (cards.isEmpty()) {
                    disk = null;
                    setStatus(Status.WAIT, "אין כרטיס בקורא");
                    deviceTitle.setText(Bidi.fix(storage.name()));
                    deviceInfo.setText("הקורא מחובר אבל לא זוהה בו כרטיס. הכנס כרטיס ולחץ \"רענון\".");
                    lunSpinner.setVisibility(View.GONE);
                    updatePlan();
                    return;
                }
                List<String> names = new ArrayList<>();
                for (ScsiDisk s : cards) {
                    names.add("חריץ " + (s.getLun() + 1) + " · " + Layout.human(s.getBlockCount() * s.getBlockSize()));
                }
                lunSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
                lunSpinner.setVisibility(cards.size() > 1 ? View.VISIBLE : View.GONE);
                disk = cards.get(0);
                log("התחבר: " + storage.name() + " (" + cards.size() + " כרטיסים)");
                showDisk();
                refreshReport();
            });
        });
    }

    private void showDisk() {
        if (disk == null) return;
        if (disk.writeProtected) setStatus(Status.ERROR, "מוגן מכתיבה");
        else if (busy) setStatus(Status.WAIT, "עובד…");
        else setStatus(Status.READY, "מחובר ומוכן");
        deviceTitle.setText(Bidi.fix(storage != null ? storage.name() : disk.describe()));
        long bytes = disk.getBlockCount() * disk.getBlockSize();
        StringBuilder sb = new StringBuilder();
        sb.append("כרטיס: ").append(Layout.human(bytes))
                .append(String.format(Locale.US, " (%,d בתים)", bytes));
        sb.append("\nסוג משוער: ").append(SdSpec.classify(disk.getBlockCount()).label);
        if (!disk.describe().isEmpty()) sb.append("\nחריץ: ").append(disk.describe());
        if (disk.getBlockSize() != 512) sb.append("\n⛔ גודל סקטור ").append(disk.getBlockSize()).append(" לא נתמך");
        if (disk.writeProtected) sb.append("\n⛔ מוגן מכתיבה");
        if (report != null) sb.append("\n\n").append(report.text());
        deviceInfo.setText(Bidi.fix(sb.toString()));
        updatePlan();
    }

    private void refreshReport() {
        final ScsiDisk d = disk;
        if (d == null) return;
        exec.execute(() -> {
            try {
                Inspector.Report r = Inspector.inspect(d);
                ui.post(() -> {
                    if (d == disk) {
                        report = r;
                        showDisk();
                    }
                });
            } catch (Exception e) {
                ui.post(() -> log("קריאת מבנה נכשלה: " + e.getMessage()));
            }
        });
    }

    private void closeStorage() {
        if (storage != null) {
            storage.close();
            storage = null;
        }
        cards.clear();
        disk = null;
        report = null;
    }

    private void showNoDevice() {
        setStatus(Status.NONE, "ממתין לחיבור");
        deviceTitle.setText("לא מחובר קורא כרטיסים");
        deviceInfo.setText("חבר קורא כרטיסים לשקע הטלפון, ישירות או דרך מתאם, עם הכרטיס בתוכו.");
        lunSpinner.setVisibility(View.GONE);
        btnConnect.setText("חיפוש קורא כרטיסים");
        updatePlan();
    }

    private void onInternalClicked() {
        new AlertDialog.Builder(this)
                .setTitle("כרטיס בחריץ הפנימי")
                .setMessage("אנדרואיד לא מאפשר לאפליקציות לכתוב ישירות לחריץ הכרטיס הפנימי (בלי root), ולכן הפירמוט המתקדם עובד דרך קורא כרטיסים USB.\n\n"
                        + "לפירמוט בסיסי של הכרטיס הפנימי אפשר להשתמש בהגדרות הטלפון: אחסון ← כרטיס SD ← פרמט (כ\"אחסון נייד\"). אנדרואיד יבחר FAT32 עד 32GB ו-exFAT מעל.\n\n"
                        + "לתוצאה מדויקת (cluster, יישור, FAT32 בכרטיס גדול, תאימות למיקסר) – השתמש בקורא כרטיסים קטן ל-USB-C.")
                .setPositiveButton("פתח הגדרות אחסון", (d, w) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS));
                    } catch (Exception e) {
                        startActivity(new Intent(Settings.ACTION_SETTINGS));
                    }
                })
                .setNegativeButton("סגור", null)
                .show();
    }

    // ------------------------------------------------------------------ operations

    private interface Op {
        String run(Progress p) throws Exception;
    }

    private void onFormatClicked() {
        if (busy || disk == null) return;
        updatePlan();
        final Layout l = plannedLayout;
        final FormatOptions o = plannedOptions;
        final ScsiDisk d = disk;
        if (l == null) return;
        String msg = "כל המידע בכרטיס " + Layout.human(disk.getBlockCount() * 512L) + " יימחק לצמיתות.\n\n"
                + "מערכת קבצים: " + l.fs.label + "\ncluster: " + Layout.human(l.clusterBytes())
                + "\nתווית: " + (o.fs == FsType.EXFAT ? (o.label.isEmpty() ? "ללא" : o.label)
                : (Formatter.fatLabel(o.label).isEmpty() ? "ללא" : Formatter.fatLabel(o.label)))
                + (o.fullErase ? "\nמצב: מלא – עלול לקחת זמן רב" : "");
        new AlertDialog.Builder(this)
                .setTitle("לפרמט את הכרטיס?")
                .setMessage(Bidi.fix(msg))
                .setPositiveButton("פרמט", (dlg, w) -> runOp("פירמוט", p -> {
                    new Formatter(d, p).format(l, o);
                    return "הכרטיס פורמט ל-" + l.fs.label + " עם cluster של " + Layout.human(l.clusterBytes())
                            + ".\nנפח שמיש: " + Layout.human(l.usableBytes())
                            + "\n\nאם תרצה להשתמש בכרטיס בטלפון עצמו, נתק וחבר מחדש את הקורא.";
                }))
                .setNegativeButton("ביטול", null)
                .show();
    }

    private void onTestClicked(SurfaceTest.Mode mode) {
        if (busy || disk == null) return;
        final ScsiDisk d = disk;
        long bytes = d.getBlockCount() * 512L;
        String time = mode == SurfaceTest.Mode.QUICK ? "בדרך כלל דקה עד שתיים"
                : "בערך " + Math.max(1, bytes / (15L * 1_000_000 * 60)) + " דקות או יותר (תלוי במהירות הכרטיס והקורא)";
        new AlertDialog.Builder(this)
                .setTitle("בדיקת כרטיס – " + mode.label)
                .setMessage(Bidi.fix("הבדיקה כותבת על הכרטיס ומוחקת את כל המידע שבו.\nמשך: " + time
                        + ".\n\nבסיום תצטרך לפרמט את הכרטיס."))
                .setPositiveButton("התחל בדיקה", (dlg, w) -> runOp("בדיקת כרטיס", p -> {
                    SurfaceTest.Result r = new SurfaceTest(d, p).run(mode);
                    return r.text();
                }))
                .setNegativeButton("ביטול", null)
                .show();
    }

    private void onInspectClicked() {
        if (busy || disk == null) return;
        final ScsiDisk d = disk;
        runOp("קריאת מבנה", p -> {
            Inspector.Report r = Inspector.inspect(d);
            ui.post(() -> {
                report = r;
                showDisk();
            });
            return r.text();
        });
    }

    private void runOp(String title, Op op) {
        busy = true;
        cancel = false;
        btnFormat.setEnabled(false);
        btnConnect.setEnabled(false);
        setToolsEnabled(false);
        progressCard.setVisibility(View.VISIBLE);
        btnCancel.setEnabled(true);
        progStage.setText(title + "…");
        progBar.setProgress(0);
        progDetail.setText("");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        scroll.post(() -> scroll.smoothScrollTo(0, progressCard.getTop()));
        log("▶ " + title);
        setStatus(Status.WAIT, title + "…");
        final long t0 = SystemClock.elapsedRealtime();
        final UiProgress p = new UiProgress();
        exec.execute(() -> {
            String result = null;
            String error = null;
            boolean cancelled = false;
            try {
                result = op.run(p);
            } catch (CancelledException e) {
                cancelled = true;
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String fr = result, fe = error;
            final boolean fc = cancelled;
            ui.post(() -> {
                busy = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                progressCard.setVisibility(View.GONE);
                btnConnect.setEnabled(true);
                long secs = (SystemClock.elapsedRealtime() - t0) / 1000;
                if (fc) {
                    log("■ " + title + " בוטל. הכרטיס עלול להיות במצב חלקי – פרמט אותו שוב.");
                    dialog(title + " בוטל", "הכרטיס עלול להיות במצב לא שמיש. מומלץ לפרמט אותו שוב.");
                } else if (fe != null) {
                    log("✖ " + title + " נכשל: " + fe);
                    dialog(title + " נכשל", fe);
                } else {
                    log("✔ " + title + " הסתיים (" + secs + " שניות)");
                    if (fr != null) log(fr);
                    dialog(title + " הסתיים", fr);
                }
                updatePlan();
                if (disk != null) showDisk();
                else showNoDevice();
                if (disk != null && !title.equals("קריאת מבנה")) refreshReport();
            });
        });
    }

    private void dialog(String title, String msg) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this).setTitle(Bidi.fix(title)).setMessage(Bidi.fix(msg)).setPositiveButton("אישור", null).show();
    }

    /** Throttled progress reporting from the worker thread to the UI. */
    private class UiProgress implements Progress {
        private String stage = "";
        private long stageStart;
        private long lastUi;

        @Override
        public void update(String s, long done, long total) {
            long now = SystemClock.elapsedRealtime();
            if (!s.equals(stage)) {
                stage = s;
                stageStart = now;
            } else if (now - lastUi < 150 && done < total) {
                return;
            }
            lastUi = now;
            final String st = s;
            final int prog = total > 0 ? (int) (done * 1000 / total) : 0;
            String detail = "";
            if (total > 0) {
                double secs = Math.max(0.001, (now - stageStart) / 1000.0);
                double mbps = done * 512.0 / 1e6 / secs;
                detail = String.format(Locale.US, "%.1f%% · %s מתוך %s", done * 100.0 / total,
                        Layout.human(done * 512), Layout.human(total * 512));
                if (secs > 1 && mbps > 0.01) {
                    long eta = (long) ((total - done) * 512.0 / 1e6 / mbps);
                    detail += String.format(Locale.US, "\n%.1f MB/s · נותרו %s", mbps, eta(eta));
                }
            }
            final String fd = detail;
            ui.post(() -> {
                progStage.setText(Bidi.fix(st));
                progBar.setIndeterminate(total <= 0);
                if (total > 0) progBar.setProgress(prog);
                progDetail.setText(Bidi.fix(fd));
            });
        }

        @Override
        public void log(String line) {
            ui.post(() -> MainActivity.this.log(line));
        }

        @Override
        public boolean isCancelled() {
            return cancel;
        }
    }

    private static String eta(long s) {
        if (s >= 3600) return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void log(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        CharSequence cur = log.getText();
        String next = (cur.length() == 0 ? "" : cur + "\n") + ts + "  " + Bidi.fix(line);
        if (next.length() > 20_000) next = next.substring(next.length() - 20_000);
        log.setText(next);
    }
}
