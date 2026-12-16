package com.autosentry.app.ui;

import android.app.AlarmManager;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.autosentry.app.BuildConfig;
import com.autosentry.app.R;
import com.autosentry.app.business.BusinessConfig;
import com.autosentry.app.business.DealsCatalog;
import com.autosentry.app.business.DealsMatcher;
import com.autosentry.app.business.PartOffer;
import com.autosentry.app.data.AppDatabase;
import com.autosentry.app.data.KoeoReport;
import com.autosentry.app.data.MaintenanceEvent;
import com.autosentry.app.data.Session;
import com.autosentry.app.data.TripPoint;
import com.autosentry.app.data.VehicleProfile;
import com.autosentry.app.diagnostics.PidToleranceEngine;
import com.autosentry.app.maintenance.MaintenanceScheduleEngine;
import com.autosentry.app.maintenance.ServiceInterval;
import com.autosentry.app.maintenance.ServiceItemType;
import com.autosentry.app.maintenance.ServiceStatus;
import com.autosentry.app.obd.DTCReader;
import com.autosentry.app.obd.DiagnosticCodes;
import com.autosentry.app.obd.DtcSeverity;
import com.autosentry.app.obd.LiveReadings;
import com.autosentry.app.obd.PidCatalog;
import com.autosentry.app.obd.PollPlan;
import com.autosentry.app.service.TrackingService;
import com.autosentry.app.settings.AppSettings;
import com.autosentry.app.util.Backup;
import com.autosentry.app.util.TabletFiles;

import java.io.IOException;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Five tabs: Dashboard (gauges for the live readings the user picks via "Edit readings"),
 * Checks (trouble codes with their meaning spelled out, key-on checks, and the
 * truck systems scan), History (oil life and the full service schedule, driven
 * by engine-on time and distance), Deals, and Account (adapter setup).
 */
public class MainActivity extends AppCompatActivity {
    private static final long REFRESH_INTERVAL_MS = 500L;
    private static final long DB_REFRESH_INTERVAL_MS = 1500L;
    private static final int TAB_DASHBOARD = 0;
    private static final int TAB_DIAGNOSTICS = 1;
    private static final int TAB_HISTORY = 2;
    private static final int TAB_DEALS = 3;
    private static final int KOEO_REPORTS_SHOWN = 5;
    private static final String[] TAB_TITLES = {"Dashboard", "Checks", "History", "Deals", "Account"};
    private static final String STOP_CONFIRM_WORD = "STOP";

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = this::refresh;

    private AppDatabase db;
    private long lastDbRefresh = 0;
    private volatile VehicleProfile lastProfile;
    private int currentTab = TAB_DASHBOARD;
    // Runs once the Bluetooth permission dialog is answered with a grant.
    private Runnable afterPermissions;

    /** One dashboard reading and the tile that shows it. */
    private static final class Tile {
        final int pidId;
        final String name;
        final GaugeTileView view;

        Tile(int pidId, String name, GaugeTileView view) {
            this.pidId = pidId;
            this.name = name;
            this.view = view;
        }
    }

    private final List<Tile> tiles = new ArrayList<>();
    private GridLayout gridTiles;
    private View[] tabViews;
    private View[] tabButtons;
    private View toolbarActions;
    private TextView textToolbarTitle;
    private int cOk, cWarn, cCrit, cText, cMuted;
    private TextView textHealth, textAlert;
    private TextView textAdapterStatus, textLiveStatus, textOilLife, textOilDetail, textOdometer,
            textKoeoReports, textMilStatus, textCodesScanInfo;
    private LinearLayout layoutServiceList, layoutCodesList, layoutDealsList;
    private String lastServiceListSignature = "";
    private String lastDealsSignature = "";
    private String lastCodesSignature = "";
    private DiagnosticCodes.Scan savedCodeScan;
    private List<DiagnosticCodes.Scan> savedBeforeClear = Collections.emptyList();
    private ImageButton buttonEditDashboard, buttonToggleTracking;
    private Button buttonResetOil,
            buttonLogMaintenance, buttonMaintenanceHistory, buttonPairAdapter, buttonAutoTrackingToggle,
            buttonSetupWizard, buttonBackgroundAccess, buttonDebugLog, buttonSetOdometer, buttonTestConnection, buttonKoeoCheck,
            buttonSaveTrips, buttonSystemsScan, buttonScanCodes, buttonClearCodes;

    private final ActivityResultLauncher<String[]> pickBackupFile =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::confirmRestore);

    private final ActivityResultLauncher<String> createBackupFile =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), uri -> {
                if (uri != null) writeBackup(uri);
            });

    private final ActivityResultLauncher<String> micPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    showSoundBalance();
                } else {
                    Toast.makeText(this, "The sound check needs the microphone", Toast.LENGTH_LONG).show();
                }
            });

    /** Set by the service-alert notification so tapping it lands on the History tab. */
    public static final String EXTRA_OPEN_SERVICE_TAB = "open_service_tab";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        db = AppDatabase.getInstance(this);

        cOk = ContextCompat.getColor(this, R.color.fs_ok);
        cWarn = ContextCompat.getColor(this, R.color.fs_warn);
        cCrit = ContextCompat.getColor(this, R.color.fs_crit);
        cText = ContextCompat.getColor(this, R.color.fs_text);
        cMuted = ContextCompat.getColor(this, R.color.fs_muted);

        gridTiles = findViewById(R.id.gridTiles);
        textHealth = findViewById(R.id.textHealth);
        textAlert = findViewById(R.id.textAlert);
        textToolbarTitle = findViewById(R.id.textToolbarTitle);
        toolbarActions = findViewById(R.id.toolbarActions);
        tabViews = new View[]{findViewById(R.id.scrollDashboard), findViewById(R.id.scrollDiagnostics),
                findViewById(R.id.scrollService), findViewById(R.id.scrollDeals), findViewById(R.id.scrollAccount)};
        // Every picked gauge stays on screen: when the rows would run past the bottom, the
        // gauges get smaller (more per row) instead of hiding below the edge.
        View.OnLayoutChangeListener refit = (v, l, t, r, b, ol, ot, or, ob) -> gridTiles.post(this::fitTiles);
        tabViews[TAB_DASHBOARD].addOnLayoutChangeListener(refit);
        gridTiles.addOnLayoutChangeListener(refit);
        tabButtons = new View[]{findViewById(R.id.buttonTabDashboard), findViewById(R.id.buttonTabDiagnostics),
                findViewById(R.id.buttonTabService), findViewById(R.id.buttonTabDeals), findViewById(R.id.buttonTabAccount)};
        textAdapterStatus = findViewById(R.id.textAdapterStatus);
        textLiveStatus = findViewById(R.id.textLiveStatus);
        textOilLife = findViewById(R.id.textOilLife);
        textOilDetail = findViewById(R.id.textOilDetail);
        textOdometer = findViewById(R.id.textOdometer);
        layoutServiceList = findViewById(R.id.layoutServiceList);
        layoutDealsList = findViewById(R.id.layoutDealsList);
        textMilStatus = findViewById(R.id.textMilStatus);
        textCodesScanInfo = findViewById(R.id.textCodesScanInfo);
        layoutCodesList = findViewById(R.id.layoutCodesList);
        buttonScanCodes = findViewById(R.id.buttonScanCodes);
        buttonClearCodes = findViewById(R.id.buttonClearCodes);
        buttonSystemsScan = findViewById(R.id.buttonSystemsScan);
        buttonEditDashboard = findViewById(R.id.buttonEditDashboard);
        buttonToggleTracking = findViewById(R.id.buttonToggleTracking);
        buttonResetOil = findViewById(R.id.buttonResetOil);
        buttonLogMaintenance = findViewById(R.id.buttonLogMaintenance);
        buttonMaintenanceHistory = findViewById(R.id.buttonMaintenanceHistory);
        buttonPairAdapter = findViewById(R.id.buttonPairAdapter);
        buttonSetupWizard = findViewById(R.id.buttonSetupWizard);
        buttonAutoTrackingToggle = findViewById(R.id.buttonAutoTrackingToggle);
        buttonBackgroundAccess = findViewById(R.id.buttonBackgroundAccess);
        buttonDebugLog = findViewById(R.id.buttonDebugLog);
        buttonSetOdometer = findViewById(R.id.buttonSetOdometer);
        buttonTestConnection = findViewById(R.id.buttonTestConnection);
        buttonKoeoCheck = findViewById(R.id.buttonKoeoCheck);
        textKoeoReports = findViewById(R.id.textKoeoReports);
        buttonSaveTrips = findViewById(R.id.buttonSaveTrips);
        if (getSupportActionBar() != null) {
            getSupportActionBar().hide(); // the screen has its own toolbar
        }


        if (savedInstanceState == null) {
            // A fresh install gets the wizard, which asks for permissions itself, step by step.
            if (AppSettings.getSetupPhaseDone(this) == 0 && !AppSettings.hasObdAdapterConfigured(this)) {
                startActivity(new Intent(this, SetupWizardActivity.class));
            } else {
                PermissionFlow.requestMissingPermissions(this);
            }
        }

        for (int i = 0; i < tabButtons.length; i++) {
            final int tab = i;
            tabButtons[i].setOnClickListener(v -> showTab(tab));
        }
        buttonEditDashboard.setOnClickListener(v -> showEditDashboard());
        findViewById(R.id.buttonLiveGraph).setOnClickListener(v -> startActivity(new Intent(this, LiveGraphActivity.class)));
        findViewById(R.id.buttonZoomIn).setOnClickListener(v -> changeTileColumns(-1));
        findViewById(R.id.buttonZoomOut).setOnClickListener(v -> changeTileColumns(1));
        findViewById(R.id.buttonInfo).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("AutoSentry")
                .setMessage("Version " + BuildConfig.VERSION_NAME + " (build " + BuildConfig.VERSION_CODE + ")\n\n"
                        + (BuildConfig.DEBUG
                        ? "This is AutoSentry Debug, a test build that installs next to the real AutoSentry and keeps "
                        + "its own data. To try it with your real history: Back up everything in the real app, then "
                        + "Restore from a backup here.\n\n" : "")
                        + (BuildConfig.PERSISTENT_KEY
                        ? "Signed with AutoSentry's persistent key. Newer builds of this app install over it and keep its data."
                        : "Signed with a throwaway key. A later build can't update it: Android will ask to uninstall "
                        + "first, which erases this app's data. Back up first (Account tab).")
                        + "\n\nDatabase version " + AppDatabase.VERSION + ".")
                .setPositiveButton("OK", null)
                .show());
        buttonToggleTracking.setOnClickListener(v -> toggleTracking());
        buttonResetOil.setOnClickListener(v -> resetOilLife());
        buttonLogMaintenance.setOnClickListener(v -> startActivity(new Intent(this, LogMaintenanceActivity.class)));
        buttonMaintenanceHistory.setOnClickListener(v -> startActivity(new Intent(this, MaintenanceHistoryActivity.class)));
        buttonPairAdapter.setOnClickListener(v -> pickObdAdapter());
        buttonSetupWizard.setOnClickListener(v -> startActivity(new Intent(this, SetupWizardActivity.class)));
        buttonAutoTrackingToggle.setOnClickListener(v -> toggleAutoTracking());
        buttonBackgroundAccess.setOnClickListener(v -> requestBackgroundAccess());
        buttonDebugLog.setOnClickListener(v -> startActivity(new Intent(this, DebugLogActivity.class)));
        buttonSetOdometer.setOnClickListener(v -> promptSetOdometer());
        buttonTestConnection.setOnClickListener(v -> withRequiredPermissions(this::showConnectionTest));
        buttonKoeoCheck.setOnClickListener(v -> withRequiredPermissions(this::showKoeoCheck));
        findViewById(R.id.buttonPressureCheck).setOnClickListener(v -> withRequiredPermissions(this::showPressureCheck));
        findViewById(R.id.buttonSoundBalance).setOnClickListener(v -> withRequiredPermissions(() -> {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                showSoundBalance();
            } else {
                micPermission.launch(android.Manifest.permission.RECORD_AUDIO);
            }
        }));
        buttonSaveTrips.setOnClickListener(v -> saveTripsToTablet());
        findViewById(R.id.buttonBackup).setOnClickListener(v -> backUpEverything());
        findViewById(R.id.buttonRestore).setOnClickListener(v -> pickBackupFile.launch(new String[]{"application/zip", "application/octet-stream"}));
        buttonScanCodes.setOnClickListener(v -> requestCodeScan());
        buttonClearCodes.setOnClickListener(v -> confirmClearCodes());
        buttonSystemsScan.setOnClickListener(v -> startActivity(new Intent(this, SystemsScanActivity.class)));

        rebuildTiles();
        savedCodeScan = AppSettings.getLastCodeScan(this);
        savedBeforeClear = AppSettings.getCodesBeforeClear(this);
        showTab(getIntent().getBooleanExtra(EXTRA_OPEN_SERVICE_TAB, false) ? TAB_HISTORY : TAB_DASHBOARD);

        ioExecutor.execute(() -> {
            if (db.vehicleProfileDao().getSync() == null) {
                db.vehicleProfileDao().insert(VehicleProfile.newDefault());
            }
        });

        refreshAdapterStatusUi();
        maybeAutoStartTracking();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        Runnable action = afterPermissions;
        afterPermissions = null;
        if (action != null) {
            if (PermissionFlow.hasRequiredPermissions(this)) {
                action.run();
            } else {
                PermissionFlow.explainBluetoothDenied(this);
            }
            return;
        }
        maybeAutoStartTracking();
    }

    private void withRequiredPermissions(Runnable action) {
        if (PermissionFlow.hasRequiredPermissions(this)) {
            action.run();
            return;
        }
        afterPermissions = action;
        PermissionFlow.requestMissingPermissions(this);
    }

    /**
     * With the app open we're allowed to start the tracking service ourselves,
     * so opening the app is enough — no need to also tap Start. The service
     * itself waits for the truck to be running before it records anything.
     */
    private void maybeAutoStartTracking() {
        TrackingService.startIfEnabled(this, "app opened");
    }

    private void startTrackingService() {
        try {
            ContextCompat.startForegroundService(this, new Intent(this, TrackingService.class));
        } catch (RuntimeException e) {
            Toast.makeText(this, "Couldn't start tracking: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showTab(int tab) {
        currentTab = tab;
        for (int i = 0; i < tabViews.length; i++) {
            tabViews[i].setVisibility(i == tab ? View.VISIBLE : View.GONE);
            tabButtons[i].setSelected(i == tab);
        }
        textToolbarTitle.setText(TAB_TITLES[tab]);
        toolbarActions.setVisibility(tab == TAB_DASHBOARD ? View.VISIBLE : View.GONE);
        lastDbRefresh = 0; // refresh the history tab right away
        lastCodesSignature = ""; // and the trouble codes
    }

    /** Start/stop by hand. Without a paired adapter this opens pairing instead. */
    private void toggleTracking() {
        if (TrackingService.isRunning) {
            confirmStopTracking();
            return;
        }
        if (!AppSettings.hasObdAdapterConfigured(this)) {
            Toast.makeText(this, "Pair your OBD adapter first", Toast.LENGTH_SHORT).show();
            pickObdAdapter();
            return;
        }
        AppSettings.setTrackingPaused(this, false);
        withRequiredPermissions(this::startTrackingService);
    }

    /** Stopping by hand needs the confirm word typed, so a stray tap can't end the session. */
    private void confirmStopTracking() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        input.setHint(STOP_CONFIRM_WORD);
        FrameLayout container = new FrameLayout(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, 0, pad, 0);
        container.addView(input);

        new AlertDialog.Builder(this)
                .setTitle("Stop tracking the truck?")
                .setMessage("Tracking stays off — even at key-on — until you tap Start Tracking. "
                        + "Type " + STOP_CONFIRM_WORD + " to confirm.")
                .setView(container)
                .setPositiveButton("Stop Tracking", (dialog, which) -> {
                    if (!STOP_CONFIRM_WORD.equalsIgnoreCase(input.getText().toString().trim())) {
                        Toast.makeText(this, "Still tracking — type " + STOP_CONFIRM_WORD + " to stop", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    AppSettings.setTrackingPaused(this, true);
                    stopService(new Intent(this, TrackingService.class));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * One-time setup: lists already-paired Bluetooth devices and lets the
     * user tap which one is the ELM327/OBDLink adapter. After this, turning
     * the key is the only "action" needed — TrackingService keeps retrying the
     * adapter and picks the trip up automatically.
     */
    private void pickObdAdapter() {
        if (!PermissionFlow.hasRequiredPermissions(this)) {
            withRequiredPermissions(this::pickObdAdapter);
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            Toast.makeText(this, "This device has no Bluetooth adapter", Toast.LENGTH_LONG).show();
            return;
        }

        Set<BluetoothDevice> bonded;
        try {
            if (!adapter.isEnabled()) {
                Toast.makeText(this, "Turn on Bluetooth, then pair your OBD adapter in phone Settings > Bluetooth", Toast.LENGTH_LONG).show();
                return;
            }
            bonded = adapter.getBondedDevices();
        } catch (SecurityException e) {
            Toast.makeText(this, "Bluetooth permission required", Toast.LENGTH_LONG).show();
            return;
        }

        if (bonded.isEmpty()) {
            Toast.makeText(this, "No paired Bluetooth devices — pair your OBD adapter in phone Settings > Bluetooth first", Toast.LENGTH_LONG).show();
            return;
        }

        BluetoothDevice[] devices = bonded.toArray(new BluetoothDevice[0]);
        String[] labels = new String[devices.length];
        for (int i = 0; i < devices.length; i++) {
            String name;
            try {
                name = devices[i].getName();
            } catch (SecurityException e) {
                name = null;
            }
            labels[i] = (name != null ? name : "Unknown device") + "  (" + devices[i].getAddress() + ")";
        }

        new AlertDialog.Builder(this)
                .setTitle("Which device is your OBD adapter?")
                .setItems(labels, (dialog, which) -> {
                    BluetoothDevice chosen = devices[which];
                    String name;
                    try {
                        name = chosen.getName();
                    } catch (SecurityException e) {
                        name = "OBD Adapter";
                    }
                    AppSettings.setObdAdapter(this, chosen.getAddress(), name);
                    AppSettings.setAutoTrackingEnabled(this, true);
                    AppSettings.setTrackingPaused(this, false);
                    Toast.makeText(this, "Paired: " + name + ". Tracking will now start automatically when it connects.", Toast.LENGTH_LONG).show();
                    refreshAdapterStatusUi();
                    // Restart so a running session switches over to the newly chosen adapter.
                    if (TrackingService.isRunning) stopService(new Intent(this, TrackingService.class));
                    uiHandler.postDelayed(this::maybeAutoStartTracking, 800L);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void toggleAutoTracking() {
        boolean newState = !AppSettings.isAutoTrackingEnabled(this);
        AppSettings.setAutoTrackingEnabled(this, newState);
        refreshAdapterStatusUi();
        if (newState) maybeAutoStartTracking();
    }

    /**
     * Step-by-step check of everything a tracked trip depends on. The service runs it
     * (it owns the adapter link), and this dialog shows the report as it fills in.
     */
    private void showConnectionTest() {
        showServiceReport("OBD connection test", TrackingService.ACTION_RUN_TEST,
                "Testing… (up to 30 s if the adapter is asleep)");
    }

    /** Key on, engine off: battery, readings and trouble codes now; the next crank gets timed. */
    private void showKoeoCheck() {
        showServiceReport("Key-on engine-off check", TrackingService.ACTION_RUN_KOEO,
                "Reading the truck… keep the key ON, engine off");
        lastDbRefresh = 0;
    }

    private static final long PRESSURE_SAMPLE_MS = 500L;
    private static final int PRESSURE_SECONDS = 40;

    /**
     * Engine running, in park: samples RPM, ICP and IPR from the live readings while the
     * driver revs slowly, then reads the pattern (engine.InjectionPressureCheck). Sends
     * nothing new to the truck: ICP and IPR are added to the polled readings if missing.
     */
    private void showPressureCheck() {
        if (!AppSettings.hasObdAdapterConfigured(this)) {
            Toast.makeText(this, "Pair your OBD adapter first", Toast.LENGTH_SHORT).show();
            pickObdAdapter();
            return;
        }
        List<Integer> pids = new ArrayList<>(AppSettings.getDashboardPids(this));
        boolean changed = false;
        for (int id : new int[]{PidCatalog.RPM, PidCatalog.FORD_ICP, PidCatalog.FORD_IPR}) {
            if (!pids.contains(id)) {
                pids.add(id);
                changed = true;
            }
        }
        if (changed) AppSettings.setDashboardPids(this, pids);
        if (!TrackingService.isRunning) {
            AppSettings.setTrackingPaused(this, false);
            startTrackingService();
        }

        TextView report = new TextView(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        report.setPadding(pad, pad / 2, pad, 0);
        report.setTextSize(15);
        report.setTextIsSelectable(true);
        report.setText("Engine running, transmission in PARK, parking brake set.\n\n"
                + "Tap Start, then over about 40 seconds rev slowly from idle up to about 2,000 RPM, "
                + "hold a few seconds, and come back down slowly. Stay out from in front of the engine.");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(report);

        final List<com.autosentry.app.engine.InjectionPressureCheck.Sample> samples = new ArrayList<>();
        final long[] startedAt = {0};
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Injection pressure check")
                .setView(scroll)
                .setNeutralButton("Start", null)
                .setPositiveButton("Close", null)
                .create();
        Runnable sampler = new Runnable() {
            @Override
            public void run() {
                double rpm = live(PidCatalog.RPM), icp = live(PidCatalog.FORD_ICP), ipr = live(PidCatalog.FORD_IPR);
                samples.add(new com.autosentry.app.engine.InjectionPressureCheck.Sample(rpm, icp, ipr));
                long left = PRESSURE_SECONDS - (System.currentTimeMillis() - startedAt[0]) / 1000;
                if (left > 0) {
                    report.setText(String.format(Locale.US,
                            "Rev slowly… %d s left%n%nRPM %s   ICP %s psi   IPR %s%%",
                            left, fmt0(rpm), fmt0(icp), fmt0(ipr)));
                    uiHandler.postDelayed(this, PRESSURE_SAMPLE_MS);
                } else {
                    report.setText(com.autosentry.app.engine.InjectionPressureCheck.analyze(samples).report());
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setText("Run Again");
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                }
            }
        };
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            samples.clear();
            startedAt[0] = System.currentTimeMillis();
            v.setEnabled(false);
            uiHandler.removeCallbacks(sampler);
            uiHandler.post(sampler);
        }));
        dialog.setOnDismissListener(d -> uiHandler.removeCallbacks(sampler));
        dialog.show();
    }

    private static final int SOUND_RATE = 16000;
    private static final int SOUND_SECONDS = 12;

    /**
     * Experimental: records 12 s of engine sound at a steady idle and checks how evenly the 8
     * firings sound (engine.CylinderBalanceSound). Uses live RPM from the truck to find the
     * engine cycle. The recording stays in memory and is thrown away after the check.
     */
    private void showSoundBalance() {
        TextView report = new TextView(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        report.setPadding(pad, pad / 2, pad, 0);
        report.setTextSize(15);
        report.setTextIsSelectable(true);
        report.setText("Experimental. Engine warm and idling, in PARK, adapter connected.\n\n"
                + "Hold the phone about a foot from the engine, away from the fan and belts, and keep "
                + "it still. Tap Record and stay quiet for 12 seconds. The recording isn't saved.");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(report);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Cylinder balance (sound)")
                .setView(scroll)
                .setNeutralButton("Record", null)
                .setPositiveButton("Close", null)
                .create();
        final boolean[] stop = {false};
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            v.setEnabled(false);
            report.setText("Recording… keep the phone still");
            stop[0] = false;
            new Thread(() -> {
                String text = recordAndCheck(stop);
                uiHandler.post(() -> {
                    report.setText(text);
                    Button again = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
                    if (again != null) {
                        again.setText("Record Again");
                        again.setEnabled(true);
                    }
                });
            }, "sound-balance").start();
        }));
        dialog.setOnDismissListener(d -> stop[0] = true);
        dialog.show();
    }

    @android.annotation.SuppressLint("MissingPermission") // checked before the dialog opens
    private String recordAndCheck(boolean[] stop) {
        int min = android.media.AudioRecord.getMinBufferSize(SOUND_RATE,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) return "This phone can't record at 16 kHz.";
        android.media.AudioRecord rec;
        try {
            rec = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.UNPROCESSED,
                    SOUND_RATE, android.media.AudioFormat.CHANNEL_IN_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SOUND_RATE));
            if (rec.getState() != android.media.AudioRecord.STATE_INITIALIZED) {
                rec.release();
                // Not every phone offers the unprocessed source; the plain mic still works.
                rec = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC,
                        SOUND_RATE, android.media.AudioFormat.CHANNEL_IN_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SOUND_RATE));
            }
        } catch (RuntimeException e) {
            return "Couldn't open the microphone: " + e.getMessage();
        }
        if (rec.getState() != android.media.AudioRecord.STATE_INITIALIZED) {
            rec.release();
            return "Couldn't open the microphone.";
        }
        short[] pcm = new short[SOUND_RATE * SOUND_SECONDS];
        List<Double> rpms = new ArrayList<>();
        int got = 0;
        try {
            rec.startRecording();
            while (got < pcm.length && !stop[0]) {
                int n = rec.read(pcm, got, Math.min(SOUND_RATE / 4, pcm.length - got));
                if (n <= 0) break;
                got += n;
                double rpm = live(PidCatalog.RPM);
                if (!Double.isNaN(rpm)) rpms.add(rpm);
            }
        } finally {
            try {
                rec.stop();
            } catch (RuntimeException ignored) {
                // already stopped
            }
            rec.release();
        }
        if (stop[0]) return "Stopped.";
        if (got < pcm.length) return "The recording stopped early. Try again.";
        if (rpms.size() < 10) {
            return "No engine speed from the truck. Connect the adapter (Dashboard should show RPM), then record again.";
        }
        Collections.sort(rpms);
        double low = rpms.get(rpms.size() / 10), high = rpms.get(rpms.size() * 9 / 10);
        double median = rpms.get(rpms.size() / 2);
        if (high - low > median * 0.06) {
            return String.format(Locale.US, "Idle wasn't steady (%.0f-%.0f RPM). Let it settle and record again.", low, high);
        }
        return com.autosentry.app.engine.CylinderBalanceSound.analyze(pcm, SOUND_RATE, median).report();
    }

    /** The latest live value, or NaN when the reading isn't answering right now. */
    private static double live(int pid) {
        PollPlan.State state = LiveReadings.states.get(pid);
        if (state != null && state.unavailable()) return Double.NaN;
        Double v = LiveReadings.values.get(pid);
        return v == null ? Double.NaN : v;
    }

    private static String fmt0(double v) {
        return Double.isNaN(v) ? "—" : String.format(Locale.US, "%.0f", v);
    }

    /** Runs {@code action} in the service and shows its LiveReadings.testReport as it fills in. */
    private void showServiceReport(String title, String action, String waitingText) {
        if (!AppSettings.hasObdAdapterConfigured(this)) {
            Toast.makeText(this, "Pair your OBD adapter first", Toast.LENGTH_SHORT).show();
            pickObdAdapter();
            return;
        }
        TextView report = new TextView(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        report.setPadding(pad, pad / 2, pad, 0);
        report.setTextSize(15);
        report.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(report);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(scroll)
                .setNeutralButton("Run Again", null)
                .setPositiveButton("Close", null)
                .create();
        Runnable update = new Runnable() {
            @Override
            public void run() {
                report.setText(LiveReadings.testReport);
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(!LiveReadings.testRunning);
                uiHandler.postDelayed(this, REFRESH_INTERVAL_MS);
            }
        };
        dialog.setOnShowListener(d -> {
            // Set here so tapping it doesn't close the dialog.
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> startServiceReport(action, waitingText));
            uiHandler.post(update);
        });
        dialog.setOnDismissListener(d -> {
            uiHandler.removeCallbacks(update);
            lastDbRefresh = 0; // show a new KOEO report on the Diagnostics tab right away
        });
        startServiceReport(action, waitingText);
        dialog.show();
    }

    private void startServiceReport(String action, String waitingText) {
        LiveReadings.testRunning = true;
        LiveReadings.testReport = waitingText;
        AppSettings.setTrackingPaused(this, false);
        try {
            ContextCompat.startForegroundService(this, new Intent(this, TrackingService.class)
                    .setAction(action));
        } catch (RuntimeException e) {
            LiveReadings.testRunning = false;
            LiveReadings.testReport = "✗ Couldn't start tracking: " + e.getMessage();
        }
    }

    private void refreshAdapterStatusUi() {
        String adapterName = AppSettings.getObdAdapterName(this);
        boolean autoEnabled = AppSettings.isAutoTrackingEnabled(this);
        buttonAutoTrackingToggle.setText(autoEnabled ? "Auto-Tracking: On" : "Auto-Tracking: Off");
        if (adapterName == null) {
            textAdapterStatus.setText("Scanner not connected — pair your OBD adapter in the Account tab");
        } else if (autoEnabled) {
            textAdapterStatus.setText("Auto-tracking with: " + adapterName);
        } else {
            textAdapterStatus.setText("Paired with " + adapterName + " (auto-tracking off)");
        }
        PowerManager pm = getSystemService(PowerManager.class);
        boolean allowed = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        buttonBackgroundAccess.setText(!allowed ? "Allow background start (needed for auto-start)"
                : !exactAlarmsAllowed() ? "Allow low-power waiting (alarms)"
                : "Background start: Allowed");
    }

    /** Exact alarms let tracking sleep while the truck is off and still check for key-on every 15 s. */
    private boolean exactAlarmsAllowed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
        AlarmManager alarms = getSystemService(AlarmManager.class);
        return alarms != null && alarms.canScheduleExactAlarms();
    }

    /** Android only lets an app start tracking from a closed state if the user exempts it from battery optimization. */
    private void requestBackgroundAccess() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            if (exactAlarmsAllowed()) {
                Toast.makeText(this, "Already allowed", Toast.LENGTH_SHORT).show();
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + getPackageName())));
            }
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void resetOilLife() {
        ioExecutor.execute(() -> {
            VehicleProfile profile = db.vehicleProfileDao().getSync();
            if (profile == null) return;
            long now = System.currentTimeMillis();
            db.vehicleProfileDao().resetOil(100.0, 0, now);

            MaintenanceEvent event = new MaintenanceEvent();
            event.type = ServiceItemType.OIL_FILTER.name();
            event.notes = "Logged from dashboard";
            event.timestamp = now;
            event.odometerAtEvent = profile.odometerMiles;
            db.maintenanceDao().insert(event);
            lastDbRefresh = 0;
            uiHandler.post(() -> Toast.makeText(this, String.format(Locale.US,
                    "Oil change logged at %,.0f mi", profile.odometerMiles), Toast.LENGTH_SHORT).show());
        });
    }

    /** Every trip, and every once-a-second point in it, as two CSV files on the tablet. No internet needed. */
    private void backUpEverything() {
        if (Backup.needsChosenDestination()) {
            // Android 7 to 9: the app can't write to a folder that survives an uninstall on
            // its own, so the owner picks where the backup goes.
            createBackupFile.launch(Backup.suggestedName());
            return;
        }
        writeBackup(null);
    }

    /** Writes the backup to {@code chosen}, or to Downloads/AutoSentry when null. */
    private void writeBackup(Uri chosen) {
        Toast.makeText(this, "Backing up…", Toast.LENGTH_SHORT).show();
        ioExecutor.execute(() -> {
            String message;
            try {
                String where;
                if (chosen == null) {
                    where = Backup.export(this);
                } else {
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(chosen)) {
                        if (out == null) throw new IOException("Couldn't open the place you chose.");
                        Backup.exportTo(this, out);
                    }
                    where = "the place you chose";
                }
                message = "Backup saved to " + where + ". Copy it off the tablet to keep it safe.";
            } catch (IOException | RuntimeException e) {
                message = "Couldn't back up: " + e.getMessage();
            }
            String text = message;
            uiHandler.post(() -> showNotice("Backup", text, null));
        });
    }

    private void showNotice(String title, String text, Runnable afterOk) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setTitle(title).setMessage(text).setCancelable(false)
                .setPositiveButton("OK", (d, w) -> {
                    if (afterOk != null) afterOk.run();
                })
                .show();
    }

    private void confirmRestore(Uri file) {
        if (file == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Replace everything with this backup?")
                .setMessage("The trips, maintenance records, photos and settings on this tablet now will be replaced by "
                        + "the ones in the backup. What is here now is saved to Downloads/AutoSentry first, so you can "
                        + "go back. Tracking stops, and AutoSentry closes when it's done.")
                .setPositiveButton("Restore", (d, w) -> restoreBackup(file))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * Stops tracking, saves what's here now, then swaps in the backup. The app closes
     * afterwards because every open screen still holds the old data.
     */
    private void restoreBackup(Uri file) {
        Backup.restoring = true;
        stopService(new Intent(this, TrackingService.class));
        Toast.makeText(this, "Restoring…", Toast.LENGTH_LONG).show();
        ioExecutor.execute(() -> {
            String message;
            boolean done = false;
            try {
                // The service writes its last trip numbers on its own thread as it stops, behind
                // whatever request to the adapter is still in flight. Wait for it to say it's done.
                for (int i = 0; i < 600 && (TrackingService.isRunning || TrackingService.cleanupPending); i++) {
                    Thread.sleep(100);
                }
                if (TrackingService.isRunning || TrackingService.cleanupPending) {
                    throw new IOException("Tracking didn't finish shutting down, so nothing was replaced. "
                            + "Close AutoSentry, open it again, and try the restore once more.");
                }
                String safety = Backup.export(this);
                try (java.io.InputStream in = getContentResolver().openInputStream(file)) {
                    if (in == null) throw new IOException("Couldn't open that file.");
                    message = Backup.restore(this, in) + "\n\nWhat was here before is in " + safety
                            + ".\n\nAutoSentry will close now. Open it again to carry on.";
                    done = true;
                }
            } catch (IOException | RuntimeException e) {
                message = e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                message = "The restore was interrupted before anything was replaced.";
            }
            String text = message;
            boolean restart = done;
            uiHandler.post(() -> {
                if (!restart) {
                    Backup.restoring = false; // even if this screen is gone and can't show the notice
                    maybeAutoStartTracking();
                } else if (isFinishing() || isDestroyed()) {
                    android.os.Process.killProcess(android.os.Process.myPid()); // nothing left to show it on
                }
                showNotice(restart ? "Restored" : "Not restored", text, () -> {
                    if (restart) {
                        finishAffinity();
                        android.os.Process.killProcess(android.os.Process.myPid());
                    }
                });
            });
        });
    }

    private void saveTripsToTablet() {
        ioExecutor.execute(() -> {
            String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
            SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            String message;
            try {
                List<Session> sessions = db.sessionDao().getAllSync();
                String where = TabletFiles.save(this, "trips_" + stamp + ".csv", out -> {
                    out.write("Trip,Start,End,Start odometer mi,Distance mi,Fuel gal,Avg MPG,Max speed mph\n");
                    for (Session s : sessions) {
                        out.write(String.format(Locale.US, "%d,%s,%s,%.1f,%.2f,%.3f,%.1f,%.0f\n",
                                s.id, time.format(new Date(s.startTimestamp)),
                                s.endTimestamp > 0 ? time.format(new Date(s.endTimestamp)) : "",
                                s.startOdometerMiles, s.distanceMiles, s.fuelGallonsUsed, s.avgMpg, s.maxSpeedMph));
                    }
                });
                TabletFiles.save(this, "trip_points_" + stamp + ".csv", out -> {
                    out.write("Trip,Time,Latitude,Longitude,Speed mph,RPM,MAF g/s,Instant MPG,Miles since last point\n");
                    for (Session s : sessions) {
                        for (TripPoint p : db.tripPointDao().getForSession(s.id)) {
                            out.write(String.format(Locale.US, "%d,%s,%.6f,%.6f,%.1f,%d,%.2f,%.1f,%.4f\n",
                                    p.sessionId, time.format(new Date(p.timestamp)), p.latitude, p.longitude,
                                    p.speedMph, p.rpm, p.mafGramsPerSec, p.instantMpg, p.distanceDeltaMiles));
                        }
                    }
                });
                message = sessions.size() + " trips saved to " + where.substring(0, where.lastIndexOf('/'));
            } catch (IOException | RuntimeException e) {
                message = "Couldn't save trips: " + e.getMessage();
            }
            String toast = message;
            uiHandler.post(() -> Toast.makeText(this, toast, Toast.LENGTH_LONG).show());
        });
    }

    /** Tracking adds driven miles; this sets the starting point to what the instrument cluster reads. */
    private void promptSetOdometer() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        VehicleProfile profile = lastProfile;
        if (profile != null && profile.odometerMiles > 0) {
            input.setText(String.format(Locale.US, "%.0f", profile.odometerMiles));
        }
        FrameLayout container = new FrameLayout(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, 0, pad, 0);
        container.addView(input);

        new AlertDialog.Builder(this)
                .setTitle("Current odometer (mi)")
                .setMessage("Enter the instrument-cluster reading. Tracked driving is added automatically.")
                .setView(container)
                .setPositiveButton("Save", (dialog, which) -> {
                    double miles;
                    try {
                        miles = Double.parseDouble(input.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        miles = -1;
                    }
                    if (!(miles >= 0) || Double.isInfinite(miles)) {
                        Toast.makeText(this, "Enter the odometer as a number of miles", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    final double value = miles;
                    ioExecutor.execute(() -> {
                        db.vehicleProfileDao().setOdometer(value);
                        lastDbRefresh = 0;
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_OPEN_SERVICE_TAB, false)) showTab(TAB_HISTORY);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAdapterStatusUi(); // the battery exemption may have just changed
        uiHandler.post(refreshTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(refreshTask);
    }

    private void refresh() {
        updateLiveStatus();
        updateTiles();
        if (currentTab == TAB_DIAGNOSTICS) updateCodesTab();
        long now = System.currentTimeMillis();
        if (now - lastDbRefresh >= DB_REFRESH_INTERVAL_MS) {
            lastDbRefresh = now;
            refreshFromDb();
        }
        uiHandler.postDelayed(refreshTask, REFRESH_INTERVAL_MS);
    }

    private void updateLiveStatus() {
        boolean running = TrackingService.isRunning;
        buttonToggleTracking.setImageResource(running ? R.drawable.ic_tb_stop : R.drawable.ic_tb_play);
        buttonToggleTracking.setContentDescription(running ? "Stop tracking"
                : AppSettings.hasObdAdapterConfigured(this) ? "Start tracking" : "Pair adapter");
        textLiveStatus.setText(LiveReadings.status);
    }

    private void updateTiles() {
        Set<Integer> supported = LiveReadings.supported;
        VehicleProfile profile = lastProfile;
        int readings = 0, watch = 0, critical = 0;
        PidCatalog.Pid worstDef = null;
        double worstValue = 0;
        GaugeScale.Level worstLevel = GaugeScale.Level.OK;
        for (Tile tile : tiles) {
            PidCatalog.Pid def = PidCatalog.get(tile.pidId);
            Double value = LiveReadings.values.get(tile.pidId);
            if (value == null && tile.pidId == PidCatalog.COMPUTED_ODOMETER && profile != null) {
                value = profile.odometerMiles;
            }
            // A reading the truck doesn't give says so on its tile, instead of sitting blank.
            String why = value == null && def != null ? unavailableReason(def, supported) : null;
            boolean noAnswer = why != null;

            GaugeScale.Level level = GaugeScale.Level.OK;
            if (value != null) {
                readings++;
                level = GaugeScale.level(tile.pidId, value);
                if (level == GaugeScale.Level.CRITICAL) critical++;
                if (level == GaugeScale.Level.WATCH) watch++;
                if (level.ordinal() > worstLevel.ordinal()) {
                    worstLevel = level;
                    worstDef = def;
                    worstValue = value;
                }
            }
            String text = value != null && def != null ? def.formatValue(value) : (noAnswer ? "no answer" : "--");
            tile.view.setReading(value == null ? Double.NaN : value, text, level, noAnswer);
            tile.view.setContentDescription(tile.name + " " + text + (def == null ? "" : " " + def.unit)
                    + (noAnswer ? ", " + why : ""));
        }
        updateHealthChip(readings, watch, critical);
        updateAlert(worstDef, worstValue, worstLevel);
    }

    /**
     * Why a reading has no value, in the words shown to the owner; null when it simply hasn't
     * been read yet (or is calculated). Comes from the service's poll plan while the truck is
     * connected, and from the truck's own list of standard readings otherwise.
     */
    private static String unavailableReason(PidCatalog.Pid def, Set<Integer> supported) {
        if (def.computed) return null;
        PollPlan.State state = LiveReadings.states.get(def.id);
        if (state != null) return state.unavailable() ? state.label : null;
        // A reading with a Ford fallback is still asked of the PCM, so it isn't written off yet.
        if (!supported.isEmpty() && !supported.contains(def.id) && def.pcmFallbackCode == null) {
            return PollPlan.State.NOT_OFFERED.label;
        }
        return null;
    }

    /** Everything known about one reading: what is asked, how it's worked out, and how far to trust it. */
    private void showReadingDetails(PidCatalog.Pid def) {
        Set<Integer> supported = !LiveReadings.supported.isEmpty()
                ? LiveReadings.supported : AppSettings.getSupportedPids(this);
        StringBuilder sb = new StringBuilder();
        Double value = LiveReadings.values.get(def.id);
        String why = unavailableReason(def, supported);
        sb.append("Now: ").append(value != null ? def.formatValue(value) + " " + def.unit
                : why != null ? "unavailable, " + why : "no reading yet").append("\n\n");
        sb.append(def.computed ? "Calculated" : "Measured by the truck").append(". ").append(def.trust.explanation).append(".\n\n");
        if (def.id == 0x42 && !supported.isEmpty() && !supported.contains(0x42)) {
            // TrackingService fills this tile from the PCM's VPWR (22 1172), or the adapter (ATRV),
            // when the truck doesn't offer 01 42.
            sb.append("This truck doesn't report the standard reading (01 42). AutoSentry asks the truck's computer "
                    + "for its battery reading (Ford PID 22 11 72) and uses the OBD adapter's reading at the port (ATRV) "
                    + "when the computer doesn't answer.\n");
            String from = LiveReadings.batteryVoltsSource;
            if (from != null) sb.append("Reading now from: ").append(from).append(".\n");
        } else if (def.request() != null) {
            sb.append("Asked of the truck: ").append(def.request()).append("\n");
        }
        sb.append("Formula: ").append(def.formula.isEmpty() ? "the SAE J1979 formula for this reading" : def.formula).append("\n");
        sb.append("Source: ").append(def.source).append("\n\n");
        sb.append("A reading is marked confirmed only after its raw replies were captured on this truck and compared "
                + "with a known-good value (docs/PROVENANCE.md).");
        new AlertDialog.Builder(this).setTitle(def.label()).setMessage(sb.toString()).setPositiveButton("OK", null).show();
    }

    /** One line under the toolbar naming the reading that is furthest out of range. */
    private void updateAlert(PidCatalog.Pid def, double value, GaugeScale.Level level) {
        if (def == null || level == GaugeScale.Level.OK) {
            textAlert.setVisibility(View.GONE);
            return;
        }
        int color = level == GaugeScale.Level.CRITICAL ? cCrit : cWarn;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(8));
        bg.setColor((color & 0x00FFFFFF) | 0x26000000);
        bg.setStroke(Math.max(1, dp(1)), (color & 0x00FFFFFF) | 0x80000000);
        textAlert.setBackground(bg);
        textAlert.setTextColor(color);
        textAlert.setText((level == GaugeScale.Level.CRITICAL ? "CRITICAL  " : "WATCH  ")
                + def.name + ": " + PidToleranceEngine.explainAnomaly(def.id, value));
        textAlert.setVisibility(View.VISIBLE);
    }

    /** The summary chip: worst state across the readings on screen. */
    private void updateHealthChip(int readings, int watch, int critical) {
        String text;
        int color;
        if (critical > 0) {
            text = critical + " critical";
            color = cCrit;
        } else if (watch > 0) {
            text = watch + " to watch";
            color = cWarn;
        } else if (readings > 0) {
            text = "Running normal";
            color = cOk;
        } else {
            text = TrackingService.isRunning ? "Waiting for data" : "Idle";
            color = cMuted;
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(100));
        bg.setColor((color & 0x00FFFFFF) | 0x33000000);
        textHealth.setBackground(bg);
        textHealth.setText(text);
        textHealth.setTextColor(color);
    }

    /** Rebuilds the tiles from the user's saved selection, all the same size. */
    private void rebuildTiles() {
        gridTiles.removeAllViews();
        tiles.clear();
        gridTiles.setColumnCount(AppSettings.getTileColumns(this));

        for (int id : AppSettings.getDashboardPids(this)) {
            PidCatalog.Pid def = PidCatalog.get(id);
            if (def == null) continue;
            GaugeTileView view = new GaugeTileView(this);
            view.configure(def.name, def.unit, GaugeScale.forPid(id), id);
            view.setOnLongClickListener(v -> {
                showTileMenu(id);
                return true;
            });
            gridTiles.addView(view, gridParams());
            tiles.add(new Tile(id, def.name, view));
        }

        if (tiles.isEmpty()) {
            TextView hint = new TextView(this);
            hint.setText("No readings selected — tap the list button in the toolbar to pick some.");
            hint.setTextColor(cMuted);
            gridTiles.addView(hint);
        }
        updateTiles();
    }

    /** Sets gauges per row so they all fit under the header (TileFit); the zoom setting is the fewest. */
    private void fitTiles() {
        int height = tabViews[TAB_DASHBOARD].getHeight() - gridTiles.getTop() - dp(4);
        int columns = TileFit.columnsToFit(tiles.size(), AppSettings.getTileColumns(this),
                gridTiles.getWidth(), height);
        if (columns != gridTiles.getColumnCount()) gridTiles.setColumnCount(columns);
    }

    /** Zoom buttons: fewer columns mean larger gauges. */
    private void changeTileColumns(int delta) {
        int now = AppSettings.getTileColumns(this);
        AppSettings.setTileColumns(this, now + delta);
        if (AppSettings.getTileColumns(this) != now) rebuildTiles();
    }

    /** Hold a gauge: move it to the front, move it, or take it off the dashboard. */
    private void showTileMenu(int pidId) {
        PidCatalog.Pid def = PidCatalog.get(pidId);
        if (def == null) return;
        String[] items = {"Move to front", "Move earlier", "Move later", "Remove from dashboard", "About this reading"};
        new AlertDialog.Builder(this)
                .setTitle(def.name)
                .setItems(items, (dialog, which) -> {
                    if (which == 4) {
                        showReadingDetails(def);
                        return;
                    }
                    List<Integer> ids = new ArrayList<>(AppSettings.getDashboardPids(this));
                    int i = ids.indexOf(pidId);
                    if (i < 0) return;
                    if (which == 0) {
                        ids.remove(i);
                        ids.add(0, pidId);
                    } else if (which == 1 && i > 0) {
                        Collections.swap(ids, i, i - 1);
                    } else if (which == 2 && i < ids.size() - 1) {
                        Collections.swap(ids, i, i + 1);
                    } else if (which == 3) {
                        ids.remove(i);
                    }
                    AppSettings.setDashboardPids(this, ids);
                    rebuildTiles();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private GridLayout.LayoutParams gridParams() {
        return tileParams(dp(3));
    }

    /** How each gauge sits in the dashboard grid: an equal share of the row's width. */
    static GridLayout.LayoutParams tileParams(int margin) {
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f));
        lp.width = 0;
        lp.setMargins(margin, margin, margin, margin);
        return lp;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /**
     * Lets the user pick which readings (PIDs) are read and shown. Every reading is
     * offered; ones the truck hasn't confirmed are labeled so, and their tile says
     * "Not supported" if the truck never answers them.
     */
    private void showEditDashboard() {
        Set<Integer> supported = !LiveReadings.supported.isEmpty()
                ? LiveReadings.supported : AppSettings.getSupportedPids(this);
        List<PidCatalog.Pid> options = new ArrayList<>(PidCatalog.all());
        List<Integer> current = AppSettings.getDashboardPids(this);

        String[] labels = new String[options.size()];
        boolean[] checked = new boolean[options.size()];
        for (int i = 0; i < options.size(); i++) {
            PidCatalog.Pid pid = options.get(i);
            // Each line carries its trust label, and what the truck did when asked.
            String why = unavailableReason(pid, supported);
            String note = "  — " + pid.trust.shortLabel;
            if (why != null) note += ", " + why;
            else if (LiveReadings.states.get(pid.id) == PollPlan.State.LIVE) note += ", live";
            else if (!pid.computed && supported.isEmpty()) note += ", not checked on the truck yet";
            labels[i] = pid.label() + note;
            checked[i] = current.contains(pid.id);
        }

        new AlertDialog.Builder(this)
                .setTitle("Choose readings (PIDs) to track")
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Save", (dialog, which) -> {
                    List<Integer> chosen = new ArrayList<>();
                    // Keep the existing order for what was already shown, then add new picks.
                    for (int id : current) {
                        for (int i = 0; i < options.size(); i++) {
                            if (options.get(i).id == id && checked[i]) chosen.add(id);
                        }
                    }
                    for (int i = 0; i < options.size(); i++) {
                        if (checked[i] && !chosen.contains(options.get(i).id)) chosen.add(options.get(i).id);
                    }
                    AppSettings.setDashboardPids(this, chosen);
                    rebuildTiles();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** History tab: oil life plus every scheduled item, from engine-on distance and time. */
    private void refreshFromDb() {
        final boolean needServiceList = currentTab == TAB_HISTORY;
        final boolean needDeals = currentTab == TAB_DEALS;
        final boolean needKoeo = currentTab == TAB_DIAGNOSTICS;
        final long trackingStart = AppSettings.getMaintenanceTrackingStart(this);
        final Set<String> hidden = AppSettings.getHiddenServiceItems(this);
        ioExecutor.execute(() -> {
            VehicleProfile profile = db.vehicleProfileDao().getSync();
            if (profile == null) return;
            lastProfile = profile;

            List<ServiceStatus> statuses = needServiceList || needDeals
                    ? MaintenanceScheduleEngine.computeAll(profile, db.maintenanceDao(), trackingStart,
                            db.sessionDao().milesSince(trackingStart))
                    : null;

            StringBuilder koeoSb = new StringBuilder();
            if (needKoeo) {
                for (KoeoReport report : db.koeoReportDao().latest(KOEO_REPORTS_SHOWN)) {
                    if (koeoSb.length() > 0) koeoSb.append("\n\n");
                    koeoSb.append(report.summary());
                }
                if (koeoSb.length() == 0) {
                    koeoSb.append("No key-on checks yet. One is taken automatically each time the key is "
                            + "turned ON before cranking, or tap Run Key-On Check with the key ON, engine off.");
                }
            }
            final String koeoText = koeoSb.toString();

            uiHandler.post(() -> {
                textOilLife.setText(String.format(Locale.US, "Oil life: %.0f%%", profile.oilLifePercent));
                textOdometer.setText(profile.odometerMiles > 0
                        ? String.format(Locale.US, "Odometer: %,.1f mi", profile.odometerMiles)
                        : "Odometer: not set — tap Set Odometer");
                textOilDetail.setText(String.format(Locale.US,
                        "Since last oil change: %,.1f mi, %.1f engine hrs",
                        profile.milesSinceOilChange, profile.engineHoursSinceOilChange));
                if (statuses != null && needServiceList) renderServiceList(statuses, hidden);
                if (statuses != null && needDeals) renderDeals(statuses, hidden);
                if (needKoeo) textKoeoReports.setText(koeoText);
            });
        });
    }

    /**
     * One tappable row per service: tap to record it, long-press to hide it.
     * Anything due floats to a "Needs attention" group on top; the rest sit
     * under their category. Only rebuilt when something visible changed, so
     * the 1.5 s refresh doesn't eat taps.
     */
    private void renderServiceList(List<ServiceStatus> statuses, Set<String> hidden) {
        List<ServiceStatus> visible = new ArrayList<>();
        List<ServiceStatus> attention = new ArrayList<>();
        StringBuilder signature = new StringBuilder(hidden.toString());
        for (ServiceStatus s : statuses) {
            if (hidden.contains(s.type.name())) continue;
            visible.add(s);
            if (s.dueSoon) attention.add(s);
            signature.append('|').append(serviceSubtitle(s));
        }
        if (signature.toString().equals(lastServiceListSignature)) return;
        lastServiceListSignature = signature.toString();

        Collections.sort(attention, (a, b) -> Double.compare(b.percentOfLifeUsed, a.percentOfLifeUsed));
        layoutServiceList.removeAllViews();

        if (!attention.isEmpty()) {
            addSectionHeader("Needs attention");
            for (ServiceStatus s : attention) addServiceRow(s);
        }
        for (ServiceInterval.Category category : ServiceInterval.Category.values()) {
            boolean headerAdded = false;
            for (ServiceStatus s : visible) {
                if (s.interval.category != category || s.dueSoon) continue;
                if (!headerAdded) {
                    addSectionHeader(category.label);
                    headerAdded = true;
                }
                addServiceRow(s);
            }
        }

        addSectionHeader("Other");
        addRow(cMuted, "Upgrade or other work",
                "Mods, repairs, anything not on the schedule", cMuted,
                v -> openServiceRecord("OTHER"), null);
        if (!hidden.isEmpty()) {
            addRow(Color.TRANSPARENT, "Show " + hidden.size() + " hidden item" + (hidden.size() == 1 ? "" : "s"),
                    "Brings back services you hid", cMuted,
                    v -> {
                        AppSettings.clearHiddenServiceItems(this);
                        lastDbRefresh = 0;
                    }, null);
        }
    }

    private void addServiceRow(ServiceStatus s) {
        int color = s.overdue ? cCrit
                : s.dueSoon ? cWarn
                : cOk;
        int subtitleColor = s.overdue || s.dueSoon ? color : cMuted;
        addRow(color, s.displayName, serviceSubtitle(s), subtitleColor,
                v -> openServiceRecord(s.type.name()),
                v -> {
                    confirmHide(s);
                    return true;
                });
    }

    private static String serviceSubtitle(ServiceStatus s) {
        String state = s.overdue ? "OVERDUE" : (s.dueSoon ? "Due soon" : String.format(Locale.US, "%.0f%% used", s.percentOfLifeUsed));
        String line = s.interval.action.verb + " · " + state;
        String remaining = s.remainingText();
        if (!remaining.isEmpty()) line += " · " + remaining;
        if (!s.hasRecord) line += " · not logged yet";
        return line;
    }

    private void addSectionHeader(String label) {
        addSectionHeader(layoutServiceList, label);
    }

    private void addSectionHeader(LinearLayout target, String label) {
        float density = getResources().getDisplayMetrics().density;
        TextView header = new TextView(this);
        header.setText(label.toUpperCase(Locale.US));
        header.setTextSize(12);
        header.setTypeface(null, Typeface.BOLD);
        header.setTextColor(cMuted);
        header.setLetterSpacing(0.06f);
        header.setPadding(0, Math.round(18 * density), 0, Math.round(4 * density));
        target.addView(header);
    }

    private void addRow(int stripColor, String title, String subtitle, int subtitleColor,
                        View.OnClickListener onClick, View.OnLongClickListener onLongClick) {
        addRow(layoutServiceList, stripColor, title, subtitle, subtitleColor, onClick, onLongClick);
    }

    private void addRow(LinearLayout target, int stripColor, String title, String subtitle, int subtitleColor,
                        View.OnClickListener onClick, View.OnLongClickListener onLongClick) {
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(12 * density);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Math.round(56 * density));
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        row.setClickable(true);
        row.setOnClickListener(onClick);
        if (onLongClick != null) row.setOnLongClickListener(onLongClick);

        View strip = new View(this);
        GradientDrawable stripShape = new GradientDrawable();
        stripShape.setColor(stripColor);
        stripShape.setCornerRadius(2 * density);
        strip.setBackground(stripShape);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(Math.round(4 * density), Math.round(36 * density));
        stripLp.setMarginEnd(pad);
        row.addView(strip, stripLp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(0, pad / 2, 0, pad / 2);
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(16);
        titleView.setTypeface(null, Typeface.BOLD);
        TextView subtitleView = new TextView(this);
        subtitleView.setText(subtitle);
        subtitleView.setTextSize(13);
        subtitleView.setTextColor(subtitleColor);
        texts.addView(titleView);
        texts.addView(subtitleView);
        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView chevron = new TextView(this);
        chevron.setText("›");
        chevron.setTextSize(22);
        chevron.setTextColor(cMuted);
        chevron.setPadding(pad, 0, Math.round(4 * density), 0);
        row.addView(chevron);

        target.addView(row);

        View divider = new View(this);
        divider.setBackgroundColor(ContextCompat.getColor(this, R.color.fs_divider));
        target.addView(divider, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
    }

    // ---------------------------------------------------------------- Deals tab

    /**
     * Parts for every job at 80% of its interval or past it, most urgent first,
     * then the supported adapters. Links open in the browser; the app itself
     * stays offline. Trouble codes never feed this list (see DealsMatcher).
     */
    private void renderDeals(List<ServiceStatus> statuses, Set<String> hidden) {
        List<DealsMatcher.DealGroup> groups = DealsMatcher.match(statuses, hidden);
        StringBuilder signature = new StringBuilder();
        for (DealsMatcher.DealGroup g : groups) signature.append('|').append(serviceSubtitle(g.status));
        if (signature.toString().equals(lastDealsSignature) && layoutDealsList.getChildCount() > 0) return;
        lastDealsSignature = signature.toString();
        layoutDealsList.removeAllViews();

        addDealsNote(BusinessConfig.dealsIntro());
        if (BusinessConfig.anyPaidLinks()) addDealsNote(BusinessConfig.disclosure());

        if (groups.isEmpty()) {
            addSectionHeader(layoutDealsList, "Coming due");
            addDealsNote("Nothing is due soon. Parts for a service show up here once it reaches 80% of its "
                    + "interval, early enough to order them and have them arrive before it's due.");
        }
        for (DealsMatcher.DealGroup g : groups) {
            int color = g.status.overdue ? cCrit : cWarn;
            addSectionHeader(layoutDealsList, g.status.displayName + " · " + (g.status.overdue ? "overdue" : "due soon")
                    + (g.status.remainingText().isEmpty() ? "" : " · " + g.status.remainingText()));
            for (PartOffer offer : g.offers) addOfferRow(offer, color);
        }

        addSectionHeader(layoutDealsList, "Supported OBD adapters");
        for (PartOffer offer : DealsCatalog.adapters()) addOfferRow(offer, cMuted);
    }

    private void addOfferRow(PartOffer offer, int stripColor) {
        StringBuilder subtitle = new StringBuilder(offer.vendor);
        if (!offer.label().isEmpty()) subtitle.append(" · ").append(offer.label());
        if (!offer.note.isEmpty()) subtitle.append(" · ").append(offer.note);
        addRow(layoutDealsList, stripColor, offer.title, subtitle.toString(), cMuted, v -> openLink(offer.url), null);
    }

    private void addDealsNote(String text) {
        TextView note = new TextView(this);
        note.setText(text);
        note.setTextSize(13);
        note.setTextColor(cMuted);
        note.setPadding(0, Math.round(8 * getResources().getDisplayMetrics().density), 0, 0);
        layoutDealsList.addView(note);
    }

    private void openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "No browser found to open the link", Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------- Trouble codes (Checks tab)

    private void requestCodeScan() {
        if (!AppSettings.hasObdAdapterConfigured(this)) {
            Toast.makeText(this, "Pair your OBD adapter on the Account tab first", Toast.LENGTH_LONG).show();
            return;
        }
        DiagnosticCodes.request(DiagnosticCodes.Request.SCAN);
        if (!TrackingService.isRunning) startTrackingService();
        lastCodesSignature = "";
    }

    private void confirmClearCodes() {
        DiagnosticCodes.Scan scan = DiagnosticCodes.lastScan != null ? DiagnosticCodes.lastScan : savedCodeScan;
        if (!TrackingService.isRunning || scan == null || !scan.succeeded()) {
            Toast.makeText(this, "Turn the key on and tap Scan for Codes first", Toast.LENGTH_LONG).show();
            return;
        }
        if (LiveReadings.engineRunning) {
            new AlertDialog.Builder(this)
                    .setTitle("Shut the engine off first")
                    .setMessage("Ford's procedure is key on, engine off. Turn the engine off, leave the key on, then clear.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Clear trouble codes?")
                .setMessage("This erases the codes, the freeze-frame data saved with them, and resets the readiness "
                        + "monitors (P1000 shows until the truck has been driven enough). If the problem isn't fixed, "
                        + "the codes come back. AutoSentry reads the codes once more right before clearing and keeps "
                        + "that list on this tab; the freeze-frame data is not saved.")
                .setPositiveButton("Clear Codes", (d, w) -> {
                    DiagnosticCodes.request(DiagnosticCodes.Request.CLEAR);
                    lastCodesSignature = "";
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Rebuilt only when something on it changed, like the service list. */
    private void updateCodesTab() {
        DiagnosticCodes.Scan scan = DiagnosticCodes.lastScan != null ? DiagnosticCodes.lastScan : savedCodeScan;
        List<DiagnosticCodes.Scan> beforeClear = DiagnosticCodes.beforeClear != null
                ? DiagnosticCodes.beforeClear : savedBeforeClear;
        boolean busy = DiagnosticCodes.busy;
        String message = DiagnosticCodes.message;
        boolean running = TrackingService.isRunning;
        boolean paired = AppSettings.hasObdAdapterConfigured(this);
        StringBuilder signature = new StringBuilder(scan == null ? "-" : scan.serialize())
                .append('|').append(busy).append('|').append(message).append('|').append(running).append('|').append(paired);
        for (DiagnosticCodes.Scan s : beforeClear) signature.append('|').append(s.serialize());
        if (signature.toString().equals(lastCodesSignature)) return;
        lastCodesSignature = signature.toString();

        if (scan == null) {
            textMilStatus.setText("Not scanned yet");
            textMilStatus.setTextColor(getColor(R.color.cyan_display));
        } else {
            String count = scan.countText();
            if (scan.milOn == null) {
                textMilStatus.setText("Not reported · " + count);
                textMilStatus.setTextColor(getColor(R.color.cyan_display));
            } else {
                textMilStatus.setText((scan.milOn ? "ON" : "OFF") + " · " + count);
                // Light off is only good news when the codes were read too.
                textMilStatus.setTextColor(scan.milOn ? cCrit : (scan.complete() ? cOk : cWarn));
            }
        }

        String info;
        if (busy) {
            info = "Reading the truck…";
        } else if (!paired) {
            info = "Pair your OBD adapter on the Account tab to read codes.";
        } else if (scan == null) {
            info = running ? "Codes are read automatically when the truck connects." : "Tracking is off. Scan for Codes turns it on.";
        } else {
            info = "Last scan " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(new Date(scan.timestamp)) + (running ? "" : " · tracking is off");
        }
        if (message != null && !busy) info = message + "\n" + info;
        textCodesScanInfo.setText(info);

        buttonScanCodes.setEnabled(!busy);
        // Clearing needs a read that worked: the codes about to be erased must be known first.
        buttonClearCodes.setEnabled(!busy && scan != null && scan.succeeded()
                && (!scan.codes.isEmpty() || Boolean.TRUE.equals(scan.milOn)));

        layoutCodesList.removeAllViews();
        if (scan != null) {
            String problem = scan.problemHeadline();
            boolean failed = scan.stored.outcome == DTCReader.Outcome.FAILED
                    || scan.pending.outcome == DTCReader.Outcome.FAILED
                    || (scan.memory != null && scan.memory.outcome == DTCReader.Outcome.FAILED);
            if (problem != null) addReadProblem(problem, scan.problemDetail(), failed, busy);
            if (scan.complete() && scan.codes.isEmpty()) {
                addCodesNote(scan.memory == null ? "No stored or pending codes."
                        : "No stored, pending or Ford memory codes.");
            } else {
                if (scan.stored.outcome == DTCReader.Outcome.NONE) addCodesNote("No stored codes.");
                if (scan.pending.outcome == DTCReader.Outcome.NONE) addCodesNote("No pending codes.");
                if (scan.memory != null && scan.memory.outcome == DTCReader.Outcome.NONE) {
                    addCodesNote("No Ford memory codes.");
                }
            }
            for (DTCReader.DtcRecord record : scan.codes) addCodeRow(record);
        }
        for (DiagnosticCodes.Scan before : beforeClear) addCodesBeforeClear(before);
    }

    /** A read that fell short says so plainly, with why and a way to try again. Never "no codes". */
    private void addReadProblem(String headline, String detail, boolean failed, boolean busy) {
        float density = getResources().getDisplayMetrics().density;
        TextView title = new TextView(this);
        title.setText(headline);
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(cWarn);
        title.setPadding(0, Math.round(8 * density), 0, 0);
        layoutCodesList.addView(title);
        if (detail != null) addCodeDetail(layoutCodesList, detail);
        if (failed) addCodeDetail(layoutCodesList, "This doesn't mean the truck has no codes. Leave the key on and try again.");

        Button retry = new Button(this);
        retry.setText("Try Again");
        retry.setEnabled(!busy);
        retry.setOnClickListener(v -> requestCodeScan());
        layoutCodesList.addView(retry, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addCodesNote(String text) {
        TextView note = new TextView(this);
        note.setText(text);
        note.setTextSize(16);
        note.setPadding(0, Math.round(8 * getResources().getDisplayMetrics().density), 0, 0);
        layoutCodesList.addView(note);
    }

    /** What the truck had just before a clear, kept so the clear never loses it. */
    private void addCodesBeforeClear(DiagnosticCodes.Scan before) {
        float density = getResources().getDisplayMetrics().density;
        TextView title = new TextView(this);
        title.setText("Before clearing " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(new Date(before.timestamp)));
        title.setTextSize(14);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(0, Math.round(16 * density), 0, 0);
        layoutCodesList.addView(title);
        StringBuilder sb = new StringBuilder("Check engine light ")
                .append(before.milOn == null ? "not reported" : (before.milOn ? "ON" : "OFF"));
        if (before.codes.isEmpty()) sb.append(" · no codes");
        for (DTCReader.DtcRecord record : before.codes) {
            sb.append("\n").append(record.code).append("  ").append(record.title).append(" (").append(record.mode.label).append(')');
        }
        if (before.pending.outcome == DTCReader.Outcome.REFUSED) sb.append("\nPending codes: not available from this truck");
        addCodeDetail(layoutCodesList, sb.toString());
    }

    /** One code with everything it means written out underneath; nothing to tap through. */
    private void addCodeRow(DTCReader.DtcRecord record) {
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(12 * density);
        int color = severityColor(record.severity);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        View strip = new View(this);
        GradientDrawable stripShape = new GradientDrawable();
        stripShape.setColor(color);
        stripShape.setCornerRadius(2 * density);
        strip.setBackground(stripShape);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(Math.round(4 * density),
                LinearLayout.LayoutParams.MATCH_PARENT);
        stripLp.setMarginEnd(pad);
        row.addView(strip, stripLp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(0, pad, 0, pad);

        TextView title = new TextView(this);
        title.setText(record.code + "  " + record.title);
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        texts.addView(title);

        TextView severity = new TextView(this);
        severity.setText(record.severity.label + " · " + record.mode.label);
        severity.setTextSize(14);
        severity.setTypeface(null, Typeface.BOLD);
        severity.setTextColor(color);
        severity.setPadding(0, Math.round(2 * density), 0, 0);
        texts.addView(severity);

        addCodeDetail(texts, record.severity.explanation);
        addCodeDetail(texts, record.mode.label + ": " + record.mode.explanation);
        if (record.hint != null) addCodeDetail(texts, "What to check: " + record.hint);

        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        layoutCodesList.addView(row);

        View divider = new View(this);
        divider.setBackgroundColor(ContextCompat.getColor(this, R.color.fs_divider));
        layoutCodesList.addView(divider, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
    }

    private void addCodeDetail(LinearLayout parent, String text) {
        TextView detail = new TextView(this);
        detail.setText(text);
        detail.setTextSize(14);
        detail.setTextColor(cMuted);
        detail.setPadding(0, Math.round(4 * getResources().getDisplayMetrics().density), 0, 0);
        parent.addView(detail);
    }

    private int severityColor(DtcSeverity severity) {
        switch (severity) {
            case HIGH: return cCrit;
            case MEDIUM: return cWarn;
            case LOW: return ContextCompat.getColor(this, R.color.fs_val_yellow);
            case INFO: return cMuted;
            default: return Color.parseColor("#78909C");
        }
    }

    private void openServiceRecord(String type) {
        startActivity(new Intent(this, LogMaintenanceActivity.class)
                .putExtra(LogMaintenanceActivity.EXTRA_SERVICE_TYPE, type));
    }

    private void confirmHide(ServiceStatus s) {
        new AlertDialog.Builder(this)
                .setTitle("Hide " + s.displayName + "?")
                .setMessage("Use this for services that don't apply to your truck (for example, transfer case on a 2WD). "
                        + "Hidden items never send alerts. You can bring them back at the bottom of this list.")
                .setPositiveButton("Hide", (d, w) -> {
                    AppSettings.setServiceItemHidden(this, s.type.name(), true);
                    lastDbRefresh = 0;
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
