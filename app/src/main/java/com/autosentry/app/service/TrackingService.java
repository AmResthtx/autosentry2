package com.autosentry.app.service;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.autosentry.app.data.AppDatabase;
import com.autosentry.app.data.KoeoReport;
import com.autosentry.app.data.Session;
import com.autosentry.app.data.TripPoint;
import com.autosentry.app.data.VehicleProfile;
import com.autosentry.app.engine.CrankLog;
import com.autosentry.app.engine.EngineWatch;
import com.autosentry.app.engine.KeyOnKnock;
import com.autosentry.app.engine.OilLifeEngine;
import com.autosentry.app.engine.StallLog;
import com.autosentry.app.engine.VoltageWatch;
import com.autosentry.app.fuel.MpgCalculator;
import com.autosentry.app.gps.GpsTracker;
import com.autosentry.app.maintenance.ServiceAlertPolicy;
import com.autosentry.app.notifications.NotificationUtils;
import com.autosentry.app.obd.BatteryVolts;
import com.autosentry.app.obd.DTCReader;
import com.autosentry.app.obd.DiagnosticCodes;
import com.autosentry.app.obd.ELM327Adapter;
import com.autosentry.app.obd.LiveReadings;
import com.autosentry.app.obd.PidCatalog;
import com.autosentry.app.obd.PollPlan;
import com.autosentry.app.obd.SystemsScan;
import com.autosentry.app.obd.TruckProbe;
import com.autosentry.app.settings.AppSettings;
import com.autosentry.app.util.AppLog;
import com.autosentry.app.util.TabletFiles;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * Foreground service that runs while the app is tracking: keeps the OBD
 * adapter connected (retrying if the truck or adapter isn't up yet), reads
 * every PID the dashboard wants plus the ones tracking needs, and while the
 * engine is actually running:
 *   1. adds engine-on time and distance (speed x time) to the trip totals
 *   2. advances the vehicle profile's odometer, engine hours and oil life
 *   3. saves a TripPoint about once a second
 *
 * Distance comes from the truck's own speed reading when it reports one, and
 * from GPS otherwise (and from GPS across any gap in OBD data mid-drive).
 * Requires a paired adapter; one that fails to connect is retried, never faked.
 *
 * An OBD adapter never opens the Bluetooth link itself — the tablet has to — so
 * something must stay around to notice key-on. Two modes:
 *   - Truck on (engine turning, trip open): full power. CPU kept awake, 4 polls
 *     a second, GPS on, a dropped link retried every second.
 *   - Truck off: low power. No wake lock, no GPS, adapter link closed so it can
 *     sleep; an exact alarm wakes the tablet for one quick knock — every 15 s for
 *     2 minutes after the engine last turned (a restart or second crank), then
 *     every 5 minutes (see KeyOnKnock). Unlocking the screen, power coming in
 *     (a key-switched charger) or the tablet starting to move (the truck pulling
 *     out; the low-power significant-motion sensor) knocks at once. With no power
 *     coming in (key-switched outlet off, or unplugged) and a motion sensor to
 *     rely on, there are no timed knocks at all: only those events wake it.
 *   - Truck off, tablet on outside power, adapter still linked: voltage watch.
 *     The link stays open and the adapter's own battery reading (ATRV) is read
 *     once a second; no reset and no protocol search. A key-on drop (glow plugs)
 *     or charging voltage asks the truck at once (see VoltageWatch); otherwise it
 *     is asked on the KeyOnKnock schedule.
 * It is restarted on boot, app update and by a 15-minute watchdog, and only a
 * typed STOP or turning auto-tracking off keeps it down.
 */
public class TrackingService extends Service {
    private static final String TAG = "TrackingService";

    /** True from start until destroy; the dashboard uses it for the Start/Stop button. */
    public static volatile boolean isRunning = false;
    /**
     * True from start until the service's last database writes (trip totals, key-on report)
     * have finished after it was stopped. A backup restore waits for this, so the database is
     * never replaced while the old service still has something to write.
     */
    public static volatile boolean cleanupPending = false;

    /** Runs the step-by-step adapter check (see runConnectionTest) on the poll thread. */
    public static final String ACTION_RUN_TEST = "com.autosentry.app.RUN_CONNECTION_TEST";
    /** Takes a key-on-engine-off snapshot now (key ON, engine off); report goes to LiveReadings.testReport. */
    public static final String ACTION_RUN_KOEO = "com.autosentry.app.RUN_KOEO_CHECK";
    private static final String ACTION_IDLE_CHECK = "com.autosentry.app.IDLE_CHECK";

    private static final long POLL_INTERVAL_MS = 250L;
    // Mid-trip link loss: retry as fast as the adapter allows (a failed connect already takes ~5 s).
    private static final long RETRY_INTERVAL_MS = 1000L;
    private static final long PERSIST_INTERVAL_MS = 1000L;
    private static final long END_TRIP_AFTER_ENGINE_OFF_MS = 120_000L;
    // A longer gap than this (reconnect, stall) is not driving time; don't bill it to the trip.
    private static final double MAX_TICK_SECONDS = 5.0;
    // Renewed on every poll tick so it never outlives the service, but survives any one gap.
    private static final long WAKE_LOCK_TIMEOUT_MS = 60_000L;
    // A full systems scan on a truck that doesn't answer is ~2,000 requests at up to 1.5 s each.
    private static final long SCAN_WAKE_LOCK_TIMEOUT_MS = 90 * 60_000L;
    // GPS movement this recent means the truck is driving, whatever the last OBD speed said.
    private static final long SCAN_GPS_MOVING_MS = 10_000L;
    // A missed first answer (bus still waking up) must not hide oil temp for the whole drive.
    private static final long OIL_PROBE_RETRY_MS = 30_000L;
    // Oil temp moves slowly; reading it less often keeps the header switches off every poll.
    private static final long OIL_READ_INTERVAL_MS = 2_000L;
    // Standard battery/module voltage (01 42). The 7.3L's PCM doesn't offer it, so the tile
    // asks the PCM for Ford's VPWR (22 1172) and falls back to the adapter's own reading of
    // the same battery at the OBD port (ATRV) when the PCM doesn't answer.
    private static final int MODULE_VOLTS_PID = 0x42;
    private static final long VOLTS_READ_INTERVAL_MS = 1_000L;
    // Voltage watch: one ATRV a second, and a check that outside power is still there.
    private static final long WATCH_TICK_MS = 1_000L;
    private static final long WATCH_POWER_CHECK_MS = 60_000L;
    // This many voltage reads in a row with no number means the adapter has gone quiet.
    private static final int WATCH_MAX_BLANK_READS = 10;
    // GPS below this is parked jitter, not driving.
    private static final double GPS_MOVING_MPH = 3.0;
    private static final double STARTED_RPM = EngineWatch.RUNNING_RPM;
    private static final int STALL_ALERT_ID = 3000;
    private static final int CRANK_ALERT_ID = 3001;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wakeLock;

    private AppDatabase db;
    private GpsTracker gpsTracker;
    private ELM327Adapter realAdapter;
    private boolean started = false;
    private volatile boolean stopped = false;

    private Session activeSession;
    private VehicleProfile profile;
    private Set<Integer> supportedPids = Collections.emptySet();
    // True when the truck answers Ford's enhanced oil-temp PID (7.3L) instead of the standard one.
    private boolean fordOilTemp = false;
    private boolean pwmBus = false;
    private boolean canBus = false;
    // This key cycle's KOEO report: captured before cranking, saved again when the crank ends.
    private KoeoReport koeo;
    private boolean koeoDue = false;
    private long crankStart = 0;
    // When a code read saw the starter turn and stopped; 0 when it didn't.
    private long crankSeenAt = 0;
    private long lastOilProbe = 0;
    private long lastOilRead = 0;
    private long lastVoltsRead = 0;
    // Voltage watch state (poll thread only, except probeSoon).
    private enum WatchStep { CONTINUE, STAY, LEAVE }
    private boolean watching = false;
    private VoltageWatch voltageWatch;
    private long lastWatchProbe, lastWatchPowerCheck;
    private int watchBlankReads;
    // Screen on, power in or movement during a voltage watch: ask the truck on the next tick.
    private volatile boolean probeSoon = false;
    // Which readings to ask for on each pass; engine and road speed are never dropped.
    private final PollPlan pollPlan = new PollPlan(PidCatalog.RPM, PidCatalog.SPEED);
    private final BatteryVolts batteryVolts = new BatteryVolts();
    // Manifold pressure with the engine stopped this key cycle: outside air pressure, for boost.
    private double engineOffMapPsi = Double.NaN;
    private com.autosentry.app.obd.LiveRecorder recorder;
    private java.io.File recordingFile;
    private static final long MAX_RECORDING_MS = 6 * 60 * 60_000L;
    // Stall alert while running; second-by-second RPM swings only while cranking.
    private final EngineWatch engineWatch = new EngineWatch();
    private final StallLog stallLog = new StallLog();
    private CrankLog crankLog; // non-null while the starter is turning
    // Read trouble codes once every time the truck starts answering, so the Checks tab is never stale.
    private boolean autoScanPending = false;

    // Adapter traffic for the debug log: connection setup, code reads and scans, never the
    // 4-a-second poll. A repeat (key-off "NO DATA" every 5 s) is counted, not written again.
    private String lastTraceLine = null;
    private int traceRepeats = 0;
    private final ELM327Adapter.Trace adapterTrace = (command, reply) -> {
        String line = "> " + command + "   < " + TruckProbe.oneLine(reply);
        if (line.equals(lastTraceLine)) {
            traceRepeats++;
            return;
        }
        if (traceRepeats > 0) AppLog.i(this, "Adapter", "(same exchange repeated " + traceRepeats + " more times)");
        lastTraceLine = line;
        traceRepeats = 0;
        AppLog.i(this, "Adapter", line);
    };

    private volatile double lastSpeedMph = 0;
    private volatile double lastLat = 0, lastLon = 0;
    private long lastTickTimestamp;
    private long lastPersistTimestamp;
    // Last moment the truck answered (or the service started); ends a trip once the link stays down.
    private long lastConnectedTimestamp;
    private String lastConnectError;
    private boolean gpsOn = false;
    // GPS miles since the last OBD tick; billed only when a gap in OBD data hides the driving.
    private final DoubleAdder gpsGapMiles = new DoubleAdder();
    private volatile long lastGpsMovingTimestamp = 0;
    private long engineOffSince = 0;
    // Last moment RPM was above 0 (or tracking started); sets how often a truck-off knock comes.
    private long lastEngineTurning;
    private int connectFailures = 0;
    private double distanceSincePoint = 0;
    private double lastInstantMpg = 0;
    // Driving not yet written to the profile row; flushed as deltas once a second.
    private double pendingMiles, pendingHours, pendingGallons, pendingOilPercent;
    // Shown on the dashboard after the service stops, instead of the plain "off" status.
    private volatile String stopReason;

    private final Runnable pollTask = this::pollTick;
    // True while the poll loop is parked on the idle alarm; whoever flips it back owns restarting the loop.
    private final AtomicBoolean idleWaiting = new AtomicBoolean(false);
    private PendingIntent idleCheckIntent;

    // The tablet rides in the truck: when it starts moving, the truck is driving. Knock now.
    private SensorManager sensors;
    private Sensor motionSensor; // null on tablets without a significant-motion sensor
    private final TriggerEventListener motionListener = new TriggerEventListener() {
        @Override
        public void onTrigger(TriggerEvent event) {
            AppLog.i(TrackingService.this, TAG, "Tablet started moving; checking for the truck");
            probeSoon = true;
            wakeFromIdle();
        }
    };

    // Screen unlocked or power plugged in (truck-powered chargers switch on at key-on): knock now.
    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            probeSoon = true;
            wakeFromIdle();
        }
    };

    /**
     * Starts tracking unless the user turned it off (auto-tracking off or typed STOP).
     * Used by app launch, boot, the Bluetooth receiver and the watchdog.
     */
    public static void startIfEnabled(Context context, String why) {
        if (isRunning || com.autosentry.app.util.Backup.restoring) return;
        if (!AppSettings.isAutoTrackingEnabled(context) || AppSettings.isTrackingPaused(context)) return;
        if (!AppSettings.hasObdAdapterConfigured(context)) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            ContextCompat.startForegroundService(context, new Intent(context, TrackingService.class));
            AppLog.i(context, TAG, "Tracking started (" + why + ")");
        } catch (RuntimeException e) {
            // Android 12+ blocks background starts unless the app is exempt from battery optimization.
            AppLog.e(context, TAG, "Android blocked tracking start (" + why
                    + "); allow background start in the Account tab", e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        db = AppDatabase.getInstance(this);
        gpsTracker = new GpsTracker(this);
        NotificationUtils.ensureChannels(this);

        // Without this, the tablet suspends its CPU when the screen turns off and the
        // whole poll loop just stops — the service stays "running" but does nothing.
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoSentry:tracking");
            wakeLock.setReferenceCounted(false);
        }

        idleCheckIntent = PendingIntent.getService(this, 0,
                new Intent(this, TrackingService.class).setAction(ACTION_IDLE_CHECK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        IntentFilter wakeEvents = new IntentFilter(Intent.ACTION_USER_PRESENT);
        wakeEvents.addAction(Intent.ACTION_SCREEN_ON);
        wakeEvents.addAction(Intent.ACTION_POWER_CONNECTED);
        ContextCompat.registerReceiver(this, wakeReceiver, wakeEvents, ContextCompat.RECEIVER_NOT_EXPORTED);

        sensors = getSystemService(SensorManager.class);
        motionSensor = sensors != null ? sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) : null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        boolean runTest = intent != null && ACTION_RUN_TEST.equals(intent.getAction());
        boolean runKoeo = intent != null && ACTION_RUN_KOEO.equals(intent.getAction());
        if (started) {
            // Already running; a second start must not spawn a second poll loop.
            if (runTest) queueConnectionTest();
            if (runKoeo) queueKoeoCheck();
            if (runTest || runKoeo || (intent != null && ACTION_IDLE_CHECK.equals(intent.getAction()))) wakeFromIdle();
            return START_STICKY;
        }
        started = true;

        // The adapter comes from saved settings, not the intent, so a system
        // restart (which delivers a null intent) still talks to the real adapter.
        String adapterAddress = AppSettings.getObdAdapterAddress(this);

        try {
            startInForeground();
        } catch (RuntimeException e) {
            // Android refused the foreground service (missing permission or background start).
            AppLog.e(this, TAG, "Could not start foreground service", e);
            stopReason = "Couldn't start tracking: " + e.getMessage();
            if (runTest || runKoeo) endTestEarly("✗ " + stopReason);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (adapterAddress == null || adapterAddress.isEmpty()) {
            stopReason = "No OBD adapter paired — tap Pair OBD Adapter in Account";
            if (runTest || runKoeo) endTestEarly("✗ No OBD adapter paired — tap Pair OBD Adapter first.");
            stopSelf();
            return START_NOT_STICKY;
        }
        realAdapter = new ELM327Adapter(adapterAddress);
        cleanupPending = true;
        isRunning = true;
        LiveReadings.status = "Connecting to OBD adapter…";

        ioExecutor.execute(this::initState);
        if (runTest) queueConnectionTest();
        if (runKoeo) queueKoeoCheck();
        return START_STICKY;
    }

    /**
     * Android 14+ checks each declared foreground type: location needs a location
     * grant and is refused when started from the background (the Bluetooth
     * receiver), connectedDevice needs BLUETOOTH_CONNECT. Ask only for what is
     * granted, and fall back to OBD-only tracking when location is refused.
     */
    private void startInForeground() {
        int connected = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        int location = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        boolean btGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
        int types = (btGranted ? connected : 0) | (gpsTracker.hasPermission() ? location : 0);
        if (types == 0) types = connected; // fails below with Android's own permission message
        android.app.Notification notification = buildNotification("Starting...");
        try {
            ServiceCompat.startForeground(this, NotificationUtils.TRACKING_NOTIFICATION_ID, notification, types);
        } catch (RuntimeException e) {
            if (types == (connected | location)) {
                AppLog.i(this, TAG, "Location foreground refused, tracking without GPS: " + e.getMessage());
                ServiceCompat.startForeground(this, NotificationUtils.TRACKING_NOTIFICATION_ID, notification, connected);
            } else {
                throw e;
            }
        }
    }

    private void initState() {
        profile = db.vehicleProfileDao().getSync();
        if (profile == null) {
            profile = VehicleProfile.newDefault();
            db.vehicleProfileDao().insert(profile);
        }

        // A session still open from a crash or kill is a finished trip, not this one.
        Session stale = db.sessionDao().getActive();
        if (stale != null) {
            TripPoint last = db.tripPointDao().getLastForSession(stale.id);
            stale.endTimestamp = last != null ? last.timestamp : System.currentTimeMillis();
            db.sessionDao().update(stale);
        }

        long now = System.currentTimeMillis();
        lastTickTimestamp = now;
        lastPersistTimestamp = now;
        lastConnectedTimestamp = now;
        lastEngineTurning = now;

        mainHandler.post(pollTask);
    }

    /** Main thread only. GPS runs from truck contact until the trip ends, not all night in the driveway. */
    private void startGps() {
        if (gpsOn) return;
        gpsOn = true;
        gpsGapMiles.reset();
        try {
            gpsTracker.start((lat, lon, speedMph, distanceDeltaMiles) -> {
                lastLat = lat;
                lastLon = lon;
                lastSpeedMph = speedMph;
                if (speedMph >= GPS_MOVING_MPH) {
                    lastGpsMovingTimestamp = System.currentTimeMillis();
                    gpsGapMiles.add(distanceDeltaMiles);
                }
            });
        } catch (SecurityException e) {
            // No location while in the background; speed comes from the truck instead.
        }
    }

    private void stopGps() {
        if (!gpsOn) return;
        gpsOn = false;
        gpsTracker.stop();
        lastSpeedMph = 0;
    }

    private void pollTick() {
        if (stopped) return;
        if (wakeLock != null) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
        try {
            ioExecutor.execute(() -> {
                long delay = POLL_INTERVAL_MS;
                boolean truckOff;
                WatchStep step = WatchStep.CONTINUE;
                try {
                    if (stopped) return;
                    realAdapter.setTrace(adapterTrace);
                    if (watching) step = watchTick();
                    if (step == WatchStep.STAY) {
                        delay = WATCH_TICK_MS; // link held: next voltage reading in a second
                        truckOff = false;
                    } else if (step == WatchStep.LEAVE) {
                        truckOff = true;
                    } else if (!ensureConnected() || !ensureTruckAnswering()) {
                        dropRequests();
                        delay = RETRY_INTERVAL_MS;
                        truckOff = activeSession == null; // mid-trip: keep retrying at full speed
                    } else {
                        handleCodeRequest();
                        if (handleSystemsScan()) {
                            delay = RETRY_INTERVAL_MS; // reconnects first
                            truckOff = false;
                        } else {
                            realAdapter.setTrace(null);
                            pollOnce();
                            truckOff = parkedLongEnough(System.currentTimeMillis());
                        }
                    }
                } catch (Exception e) {
                    AppLog.e(this, TAG, "Poll failed, will reconnect", e);
                    watching = false;
                    handleLinkLoss();
                    delay = RETRY_INTERVAL_MS;
                    truckOff = activeSession == null;
                }
                if (stopped) return;
                if (truckOff) {
                    if (step != WatchStep.LEAVE && realAdapter.isConnected() && onOutsidePower()) {
                        startWatching();
                        mainHandler.postDelayed(pollTask, WATCH_TICK_MS);
                    } else {
                        waitForKeyOn();
                    }
                } else {
                    mainHandler.postDelayed(pollTask, delay);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Service is shutting down.
        }
    }

    /** Connected but no trip and the engine has been off as long as it takes to close one. */
    private boolean parkedLongEnough(long now) {
        return activeSession == null && engineOffSince != 0
                && now - engineOffSince > END_TRIP_AFTER_ENGINE_OFF_MS;
    }

    /**
     * Low-power mode until the next knock: drop the adapter link so it can sleep, stop GPS,
     * release the wake lock, and let an exact alarm wake the tablet for the next check.
     */
    private void waitForKeyOn() {
        truckWentOff();
        long now = System.currentTimeMillis();
        if (realAdapter.isConnected()) realAdapter.disconnect();
        LiveReadings.status = "Truck off — waiting for key-on";
        updateNotification("Waiting for key-on");

        long knockDelay = KeyOnKnock.delayMs(now - lastEngineTurning);
        // One-shot: fires once when the tablet starts moving, so arm it again on every wait.
        boolean motionArmed = motionSensor != null && sensors.requestTriggerSensor(motionListener, motionSensor);
        if (motionArmed && !onOutsidePower()) {
            // No power coming in: a key-switched outlet went dead (key off) or the tablet is
            // unplugged. Timed knocks would only drain the battery; key-on brings power back,
            // and driving moves the tablet. Either one, or the screen coming on, wakes us.
            LiveReadings.status = "Truck off — waiting for key-on (no timed checks on battery)";
            idleWaiting.set(true);
            AlarmManager idleAlarms = getSystemService(AlarmManager.class);
            if (idleAlarms != null) idleAlarms.cancel(idleCheckIntent);
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            return;
        }
        AlarmManager alarms = getSystemService(AlarmManager.class);
        boolean exactAllowed = alarms != null
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms());
        if (!exactAllowed) {
            // Without exact alarms nothing wakes a sleeping tablet on time, so stay awake
            // and knock on a timer rather than miss key-on.
            mainHandler.postDelayed(pollTask, knockDelay);
            return;
        }
        idleWaiting.set(true);
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + knockDelay, idleCheckIntent);
        } catch (SecurityException e) {
            // Permission pulled since the check; stay awake instead (unless a wake event already took over).
            if (idleWaiting.compareAndSet(true, false)) mainHandler.postDelayed(pollTask, knockDelay);
            return;
        }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    /** True when the tablet is getting power, whether or not the cable is the thing that changed. */
    private boolean onOutsidePower() {
        Intent battery = ContextCompat.registerReceiver(this, null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED);
        // Unknown counts as powered, so the timed knocks keep going rather than miss key-on.
        return battery == null || battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    /** Truck off: close out the key cycle, the recording and GPS. Shared by both ways of waiting. */
    private void truckWentOff() {
        finishKoeo(); // key cycle over: keep whatever the crank showed (or that it never cranked)
        stopRecording("The truck was switched off");
        long now = System.currentTimeMillis();
        onEngineEvents(engineWatch.update(now, null), now, null); // truck off: a crank still open ends as no start
        supportedPids = Collections.emptySet();
        engineOffSince = 0;
        LiveReadings.clearValues();
        mainHandler.post(this::stopGps);
    }

    /**
     * Truck off with the adapter still linked and outside power in: keep the link and watch
     * the battery voltage instead of dropping it and reconnecting (reset + protocol search).
     */
    private void startWatching() {
        truckWentOff();
        watching = true;
        voltageWatch = new VoltageWatch();
        lastWatchProbe = lastWatchPowerCheck = System.currentTimeMillis();
        watchBlankReads = 0;
        probeSoon = false;
        if (motionSensor != null) sensors.requestTriggerSensor(motionListener, motionSensor);
        LiveReadings.status = "Truck off — watching battery voltage for key-on";
        updateNotification("Waiting for key-on");
        AppLog.i(this, TAG, "Truck off; keeping the adapter link and watching battery voltage instead of reconnecting");
    }

    /** One voltage-watch tick: read the battery, and ask the truck when it looks switched on or a check is due. */
    private WatchStep watchTick() throws IOException {
        long now = System.currentTimeMillis();
        if (now - lastWatchPowerCheck >= WATCH_POWER_CHECK_MS) {
            lastWatchPowerCheck = now;
            if (!onOutsidePower()) {
                AppLog.i(this, TAG, "Tablet lost outside power; dropping the adapter link to save battery");
                watching = false;
                return WatchStep.LEAVE;
            }
        }
        realAdapter.setTrace(null); // once a second is too often for the debug log; changes are logged below
        double volts = realAdapter.readVolts();
        if (volts > 0) {
            watchBlankReads = 0;
            LiveReadings.values.put(MODULE_VOLTS_PID, volts);
        } else if (++watchBlankReads >= WATCH_MAX_BLANK_READS) {
            throw new IOException("Adapter stopped answering voltage reads");
        }
        boolean ask = probeSoon;
        switch (voltageWatch.add(volts)) {
            case CHANGED:
                AppLog.i(this, TAG, String.format(Locale.US, "Parked battery: %.1f V", volts));
                break;
            case KEY_ON_LIKELY:
                AppLog.i(this, TAG, String.format(Locale.US,
                        "Voltage dropped to %.1f V from about %.1f V (key-on?); asking the truck. Last readings: %s",
                        volts, voltageWatch.baseline(), voltageWatch.recent()));
                ask = true;
                break;
            case CHARGING:
                AppLog.i(this, TAG, String.format(Locale.US,
                        "Voltage up to %.1f V (engine running or a charger); asking the truck", volts));
                ask = true;
                break;
            default:
                break;
        }
        if (!ask && now - lastWatchProbe < KeyOnKnock.delayMs(now - lastEngineTurning)) return WatchStep.STAY;
        probeSoon = false;
        lastWatchProbe = now;
        realAdapter.setTrace(adapterTrace);
        if (!ensureTruckAnswering()) {
            LiveReadings.status = "Truck off — watching battery voltage for key-on";
            updateNotification("Waiting for key-on");
            return WatchStep.STAY;
        }
        AppLog.i(this, TAG, "Truck answered; battery readings just before: " + voltageWatch.recent());
        watching = false;
        return WatchStep.CONTINUE;
    }

    /** Ends the low-power wait early (alarm fired, screen on, power in, test asked) and polls now. */
    private void wakeFromIdle() {
        if (!idleWaiting.compareAndSet(true, false)) return; // loop already running
        if (wakeLock != null) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
        AlarmManager alarms = getSystemService(AlarmManager.class);
        if (alarms != null) alarms.cancel(idleCheckIntent);
        mainHandler.post(pollTask);
    }

    private boolean ensureConnected() {
        if (realAdapter.isConnected()) return true;

        LiveReadings.clearValues();
        LiveReadings.status = "Connecting to OBD adapter…";
        supportedPids = Collections.emptySet();
        try {
            realAdapter.connect();
            AppLog.i(this, TAG, "OBD adapter connected"
                    + (connectFailures > 0 ? " after " + connectFailures + " attempts" : ""));
            connectFailures = 0;
            lastConnectError = null;
            return true;
        } catch (IOException | InterruptedException | RuntimeException e) {
            realAdapter.disconnect();
            connectFailures++;
            lastConnectError = e.getMessage();
            // Normal while the truck is off (adapter asleep), so log the outage once, not every retry.
            if (connectFailures == 1) {
                AppLog.e(this, TAG, "OBD adapter not reachable, retrying until it is", e);
            }
            LiveReadings.status = "Waiting for OBD adapter (truck off?) — retrying";
            updateNotification("Waiting for the truck — connects automatically at key-on");
            endTripIfOffline(System.currentTimeMillis());
            return false;
        }
    }

    /**
     * Truck off means the adapter sleeps and the link drops; close the trip once that has
     * lasted as long as an engine-off would, unless GPS shows we are still driving.
     */
    private void endTripIfOffline(long now) {
        if (now - lastConnectedTimestamp <= END_TRIP_AFTER_ENGINE_OFF_MS) return;
        if (now - lastGpsMovingTimestamp <= END_TRIP_AFTER_ENGINE_OFF_MS) return;
        if (activeSession != null) {
            endSession(now);
        } else {
            mainHandler.post(this::stopGps); // key-on without a drive still started GPS
        }
    }

    /** Adapter is linked, but the truck's computer may not be awake yet (key off). */
    private boolean ensureTruckAnswering() throws IOException {
        if (!supportedPids.isEmpty()) return true;

        Set<Integer> found = realAdapter.readSupportedPids();
        if (found.isEmpty()) {
            LiveReadings.status = "Adapter connected — truck not responding (turn key on)";
            LiveReadings.clearValues();
            updateNotification("Adapter connected, truck not responding");
            endTripIfOffline(System.currentTimeMillis());
            return false;
        }
        supportedPids = found;
        pollPlan.reset();
        batteryVolts.reset();
        engineOffMapPsi = Double.NaN;
        lastConnectedTimestamp = System.currentTimeMillis();
        mainHandler.post(this::startGps);
        String protocol = realAdapter.describeProtocol();
        String upper = protocol.toUpperCase(java.util.Locale.US);
        pwmBus = upper.contains("PWM");
        canBus = upper.contains("CAN") || upper.contains("15765");
        if (koeo == null) koeoDue = true; // fresh truck contact: snapshot it if the engine isn't running yet
        autoScanPending = true;
        probeFordOilTemp();
        AppLog.i(this, TAG, "Truck answered on " + protocol
                + "; supported PIDs: " + describePids(found)
                + "; Ford oil temp (22 1310): " + describeOilTempSource());
        return true;
    }

    /**
     * Standard Mode 01 oil temp when the truck has it; otherwise Ford's enhanced PID,
     * which only exists on the J1850 PWM bus. Also offers "Engine Oil Temp" in the
     * dashboard editor when either source works.
     */
    private void probeFordOilTemp() throws IOException {
        lastOilProbe = System.currentTimeMillis();
        fordOilTemp = pwmBus && !supportedPids.contains(PidCatalog.ENGINE_OIL_TEMP)
                && !Double.isNaN(realAdapter.readFordEngineOilTempC());
        Set<Integer> offered = new LinkedHashSet<>(supportedPids);
        if (fordOilTemp) offered.add(PidCatalog.ENGINE_OIL_TEMP);
        if (pwmBus) {
            offered.add(PidCatalog.FORD_ICP);
            offered.add(PidCatalog.FORD_IPR);
            for (PidCatalog.Pid pid : PidCatalog.all()) {
                if (pid.fordCode != null) offered.add(pid.id);
            }
        }
        LiveReadings.supported = offered;
        AppSettings.setSupportedPids(this, offered);
    }

    private String describeOilTempSource() {
        if (supportedPids.contains(PidCatalog.ENGINE_OIL_TEMP)) return "not needed, standard PID 5C answers";
        if (!pwmBus) return "not tried, bus is not J1850 PWM";
        if (fordOilTemp) return "yes";
        return "no answer, reply '" + realAdapter.lastEnhancedReply() + "' (retrying every 30 s)";
    }

    private static void endTestEarly(String report) {
        LiveReadings.testReport = report;
        LiveReadings.testRunning = false;
    }

    private void queueConnectionTest() {
        LiveReadings.testRunning = true;
        LiveReadings.testReport = "Starting test…";
        try {
            ioExecutor.execute(this::runConnectionTest);
        } catch (RejectedExecutionException e) {
            endTestEarly("✗ Tracking is shutting down — try again.");
        }
    }

    /**
     * Walks the whole chain the trip depends on — phone settings, Bluetooth link,
     * adapter, truck computer, live readings — and says which link is broken.
     * Runs on the poll thread, so it never fights the poll loop for the adapter.
     */
    private void runConnectionTest() {
        StringBuilder r = new StringBuilder();
        boolean ok = true;
        try {
            PowerManager pm = getSystemService(PowerManager.class);
            boolean exempt = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            ok &= testLine(r, exempt, "Background start allowed",
                    "Background start NOT allowed — Android can block key-on auto-start. Fix: Account > Allow background start");
            AlarmManager alarms = getSystemService(AlarmManager.class);
            testLine(r, Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                            || (alarms != null && alarms.canScheduleExactAlarms()),
                    "Alarms allowed (low-power waiting while the truck is off)",
                    "Alarms not allowed — the tablet stays awake while the truck is off. Fix: Account > Allow low-power waiting");
            testLine(r, gpsTracker.hasPermission(), "Location allowed (GPS fills OBD gaps)",
                    "Location not allowed — distance relies on the truck's speed only");

            BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
            boolean btOn = bt != null && bt.isEnabled();
            ok &= testLine(r, btOn, "Bluetooth on", "Bluetooth is off — turn it on");
            if (!btOn) return;
            String name = AppSettings.getObdAdapterName(this);
            r.append("• Adapter: ").append(name != null ? name : "?")
                    .append(" (").append(AppSettings.getObdAdapterAddress(this)).append(")\n");
            publishTest(r, true);

            long t0 = System.currentTimeMillis();
            boolean wasConnected = realAdapter.isConnected();
            boolean linked = ensureConnected();
            ok &= testLine(r, linked,
                    wasConnected ? "Bluetooth link up" : "Bluetooth link up (connected in "
                            + (System.currentTimeMillis() - t0) / 100 / 10.0 + " s)",
                    "Can't reach the adapter: " + lastConnectError
                            + ". Is it plugged in and awake? Most adapters sleep until the key is turned on.");
            if (!linked) return;

            r.append("• Adapter ID: ").append(realAdapter.identify()).append('\n');
            r.append("• Voltage at OBD port: ").append(realAdapter.readVoltage())
                    .append(" (about 12.6 V key off, 13.5–14.5 V engine running)\n");
            publishTest(r, true);

            boolean truck = ensureTruckAnswering();
            ok &= testLine(r, truck, "Truck computer answering on " + realAdapter.describeProtocol()
                            + " — " + supportedPids.size() + " standard readings available",
                    "Truck computer not answering — turn the key to ON and run the test again");
            if (!truck) return;

            for (int id : new int[]{PidCatalog.RPM, PidCatalog.SPEED, PidCatalog.ENGINE_OIL_TEMP}) {
                PidCatalog.Pid def = PidCatalog.get(id);
                double value = Double.NaN;
                if (id == PidCatalog.ENGINE_OIL_TEMP && fordOilTemp) {
                    double c = realAdapter.readFordEngineOilTempC();
                    if (!Double.isNaN(c)) value = c * 9.0 / 5.0 + 32.0;
                } else if (supportedPids.contains(id)) {
                    value = def.decode(realAdapter.readPid(id));
                }
                r.append("• ").append(def.label()).append(": ")
                        .append(Double.isNaN(value) ? "no answer" : def.formatValue(value)).append('\n');
                publishTest(r, true);
            }
        } catch (IOException | RuntimeException e) {
            ok = false;
            r.append("✗ Adapter stopped answering mid-test: ").append(e.getMessage()).append('\n');
            handleLinkLoss();
        } finally {
            r.append(ok ? "\nPASS — the truck will be tracked from key-on."
                    : "\nFix the ✗ items above, then run the test again.");
            publishTest(r, false);
            AppLog.i(this, TAG, "Connection test:\n" + r);
        }
    }

    private static boolean testLine(StringBuilder r, boolean pass, String passText, String failText) {
        r.append(pass ? "✓ " : "✗ ").append(pass ? passText : failText).append('\n');
        LiveReadings.testReport = r.toString();
        return pass;
    }

    private static void publishTest(StringBuilder r, boolean running) {
        LiveReadings.testReport = r.toString();
        LiveReadings.testRunning = running;
    }

    /**
     * KOEO: the first look at the truck in a key cycle, before the engine turns, gets a
     * snapshot. After that, RPM between 0 and STARTED_RPM is cranking: time it and track
     * the lowest battery voltage until the engine starts or the crank gives up.
     */
    private void trackKeyOnAndCrank(long now, Double rpm, boolean engineRunning) throws IOException {
        if (koeoDue) {
            koeoDue = false;
            if (!engineRunning) { // already running = joined mid-drive, nothing to capture
                captureKoeo(now);
                return; // this tick's RPM is older than the snapshot; the next tick picks up any crank
            }
        }
        if (koeo == null || koeo.started || rpm == null) return; // no RPM answer this tick: no information
        if (rpm > 0 && rpm < STARTED_RPM) {
            if (crankStart == 0) {
                crankStart = now;
                koeo.crankAttempts++;
            }
            double v = realAdapter.readVolts();
            if (v > 0 && (koeo.minCrankVolts == 0 || v < koeo.minCrankVolts)) koeo.minCrankVolts = v;
        } else if (rpm >= STARTED_RPM) {
            koeo.started = true;
            if (crankStart != 0) {
                koeo.crankSeconds = (now - crankStart) / 1000.0;
            } else if (koeo.crankAttempts == 0) {
                koeo.crankAttempts = 1; // cranked and caught between two readings
            }
            finishKoeo();
        } else if (crankStart != 0) {
            koeo.crankSeconds = (now - crankStart) / 1000.0; // RPM fell back to 0: that try didn't start
            crankStart = 0;
            db.koeoReportDao().update(koeo);
        }
    }

    private void captureKoeo(long now) throws IOException {
        finishKoeo();
        KoeoReport r = new KoeoReport();
        r.timestamp = now;
        r.keyOnVolts = realAdapter.readVolts();
        StringBuilder text = new StringBuilder();
        for (PidCatalog.Pid def : PidCatalog.all()) {
            if (def.computed || !supportedPids.contains(def.id)) continue;
            double value = def.decode(realAdapter.readPid(def.id));
            if (!Double.isNaN(value)) text.append(def.label()).append(": ").append(def.formatValue(value)).append('\n');
        }
        if (fordOilTemp) {
            double c = realAdapter.readFordEngineOilTempC();
            PidCatalog.Pid oil = PidCatalog.get(PidCatalog.ENGINE_OIL_TEMP);
            if (!Double.isNaN(c)) text.append(oil.label()).append(": ").append(oil.formatValue(c * 9.0 / 5.0 + 32.0)).append('\n');
        }
        r.readings = text.toString().trim();
        DTCReader.CodeRead codes = readTroubleCodes(true);
        r.setCodes(codes.stored);
        r.setCodes(codes.pending);
        crankStart = 0;
        if (codes.stoppedBecause != null) {
            // The starter turned mid-read: this crank is timed from when it was seen, and the
            // codes wait for the read after the engine starts.
            r.crankAttempts = 1;
            crankStart = crankSeenAt;
            autoScanPending = true;
        }
        r.id = db.koeoReportDao().insert(r);
        koeo = r;
        // The same read is the Checks tab's scan for this key cycle, so the truck is asked once.
        if (codes.stoppedBecause == null) publishScan(DiagnosticCodes.Scan.of(System.currentTimeMillis(), codes));
        AppLog.i(this, TAG, "Key-on check:\n" + r.summary());
    }

    /** Saves the open KOEO report as it stands and closes it. */
    private void finishKoeo() {
        if (koeo == null) return;
        db.koeoReportDao().update(koeo);
        String summary = koeo.summary();
        AppLog.i(this, TAG, "Key cycle result: " + summary.substring(summary.lastIndexOf("Crank:")));
        koeo = null;
        crankStart = 0;
    }

    private void queueKoeoCheck() {
        LiveReadings.testRunning = true;
        LiveReadings.testReport = "Checking…";
        try {
            ioExecutor.execute(this::runKoeoCheck);
        } catch (RejectedExecutionException e) {
            endTestEarly("✗ Tracking is shutting down — try again.");
        }
    }

    /** On-demand KOEO snapshot from the Diagnostics tab. Needs key ON, engine off. */
    private void runKoeoCheck() {
        StringBuilder r = new StringBuilder();
        try {
            if (!ensureConnected()) {
                r.append("✗ Can't reach the adapter (").append(lastConnectError)
                        .append("). Turn the key to ON and try again.");
                return;
            }
            if (!ensureTruckAnswering()) {
                r.append("✗ Truck computer not answering. Turn the key to ON (engine off) and try again.");
                return;
            }
            PidCatalog.Pid rpmDef = PidCatalog.get(PidCatalog.RPM);
            double rpm = supportedPids.contains(PidCatalog.RPM)
                    ? rpmDef.decode(realAdapter.readPid(PidCatalog.RPM)) : Double.NaN;
            if (rpm > 0) {
                r.append("✗ Engine is running. Shut it off, leave the key ON, and run the check again.");
                return;
            }
            koeoDue = false;
            captureKoeo(System.currentTimeMillis());
            r.append(koeo.summary()).append("\n\nCrank whenever you're ready — the start is timed and saved.");
        } catch (IOException | RuntimeException e) {
            r.append("✗ Adapter stopped answering: ").append(e.getMessage());
            handleLinkLoss();
        } finally {
            publishTest(r, false);
        }
    }

    /** A Scan or Clear tap while the truck isn't answering gets told so instead of waiting silently. */
    private void dropRequests() {
        if (DiagnosticCodes.take() != DiagnosticCodes.Request.NONE) {
            DiagnosticCodes.message = "Can't reach the truck. Turn the key on and try again.";
        }
        if (SystemsScan.take()) {
            SystemsScan.message = "Can't reach the truck. Turn the key on and try again.";
        }
    }

    /**
     * Runs the systems scan when the Truck Systems screen asked for one.
     * Returns true when it ran, since the adapter is reset afterwards and the
     * truck has to be found again before polling.
     */
    private boolean handleSystemsScan() throws IOException {
        if (!SystemsScan.take()) return false;
        // Ask the truck now: right after a reconnect the live readings are empty, and a scan
        // started while driving would leave a hole in the trip.
        double speed = supportedPids.contains(PidCatalog.SPEED)
                ? PidCatalog.get(PidCatalog.SPEED).decode(realAdapter.readPid(PidCatalog.SPEED)) : Double.NaN;
        boolean gpsMoving = System.currentTimeMillis() - lastGpsMovingTimestamp < SCAN_GPS_MOVING_MS;
        if (gpsMoving || speed > 1) {
            SystemsScan.message = "Park the truck first. Trip recording pauses while the scan runs.";
            return false;
        }
        if (Double.isNaN(speed)) {
            SystemsScan.message = "The truck didn't report its speed, so the scan can't confirm it's parked. "
                    + "Park, leave the key on, and try again.";
            return false;
        }

        SystemsScan.busy = true;
        AppLog.i(this, TAG, "Systems scan started");
        // The scan holds the poll thread, so pollTick can't renew the lock while it runs.
        if (wakeLock != null) wakeLock.acquire(SCAN_WAKE_LOCK_TIMEOUT_MS);
        try {
            String phone = android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                    + ", Android " + android.os.Build.VERSION.RELEASE;
            TruckProbe.Options options = new TruckProbe.Options();
            options.active = SystemsScan.active;
            options.includeVin = SystemsScan.includeVin;
            options.deepSweep = SystemsScan.deepSweep;
            TruckProbe.Result result = TruckProbe.run(realAdapter, phone, options,
                    step -> SystemsScan.progress = step, () -> SystemsScan.cancel || stopped);
            SystemsScan.lastReport = result.report;
            saveSystemsReport(result, options.active);
            AppLog.i(this, TAG, "Systems scan finished" + (result.linkLost ? " early: the adapter dropped" : ""));
        } finally {
            if (wakeLock != null) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS); // back to the normal per-tick hold
            SystemsScan.busy = false;
            SystemsScan.progress = null;
            supportedPids = Collections.emptySet();
            LiveReadings.clearValues();
            LiveReadings.status = "Resetting the adapter after the systems scan…";
        }
        // ATZ puts the adapter back exactly as tracking expects it; if the link died
        // mid-scan this throws and the normal reconnect takes over.
        realAdapter.reinitialize();
        return true;
    }

    /**
     * Keeps the latest report in the app's files (for the screen and Share) and
     * saves a timestamped copy of both the text and JSON to Downloads/AutoSentry.
     */
    private void saveSystemsReport(TruckProbe.Result result, boolean active) {
        try {
            java.io.File dir = new java.io.File(getFilesDir(), SystemsScan.REPORT_DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Couldn't create " + dir);
            com.autosentry.app.util.FileIo.writeText(new java.io.File(dir, SystemsScan.REPORT_FILE), result.report);
            com.autosentry.app.util.FileIo.writeText(new java.io.File(dir, SystemsScan.REPORT_JSON), result.json);
        } catch (IOException e) {
            AppLog.e(this, TAG, "Couldn't save the systems report", e);
        }
        String name = "truck-systems-" + (active ? "active" : "listen-only") + "-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(new java.util.Date());
        try {
            String where = TabletFiles.save(this, name + ".txt", result.report);
            TabletFiles.save(this, name + ".json", result.json);
            SystemsScan.message = "Saved to " + where + " (and .json)";
        } catch (IOException e) {
            AppLog.e(this, TAG, "Couldn't save the systems report to Downloads", e);
            SystemsScan.message = "Scan done, but saving to Downloads failed: " + e.getMessage();
        }
    }

    /** Runs a scan or clear the Checks tab asked for, or the automatic scan after connecting. */
    private void handleCodeRequest() throws IOException {
        // The key-on check reads codes itself, and a crank is timed before anything else;
        // whatever was asked stays queued for a later poll.
        if (codeReadWouldDelayCrank()) return;
        DiagnosticCodes.Request request = DiagnosticCodes.take();
        if (request == DiagnosticCodes.Request.NONE && autoScanPending) request = DiagnosticCodes.Request.SCAN;
        autoScanPending = false;
        if (request == DiagnosticCodes.Request.NONE) return;

        DiagnosticCodes.busy = true;
        try {
            if (request == DiagnosticCodes.Request.CLEAR) {
                clearCodes();
            } else {
                scanCodes();
            }
        } catch (IOException e) {
            DiagnosticCodes.message = "Lost the adapter while reading codes. It will try again when it reconnects.";
            throw e;
        } finally {
            DiagnosticCodes.busy = false;
        }
    }

    /** True while reading codes would hold up the key-on check or the timing of a crank. */
    private boolean codeReadWouldDelayCrank() {
        Double rpm = LiveReadings.values.get(PidCatalog.RPM);
        return koeoDue || crankLog != null || crankStart != 0 || (rpm != null && rpm > 0 && rpm < STARTED_RPM);
    }

    private void scanCodes() throws IOException {
        DTCReader.CodeRead read = readTroubleCodes(!LiveReadings.engineRunning);
        if (read.stoppedBecause != null) {
            DiagnosticCodes.message = "The engine started before the codes could be read. They'll be read once it's running.";
            autoScanPending = true;
            return;
        }
        publishScan(DiagnosticCodes.Scan.of(System.currentTimeMillis(), read));
        logFordCodeCounts();
    }

    /**
     * Evidence for the debug log only, never used for a decision: Ford's two code-count PIDs
     * (22 0200 and 22 0202, see docs/PROVENANCE.md). If the memory read and another scan tool
     * ever disagree, these raw replies help work out why.
     */
    private void logFordCodeCounts() throws IOException {
        if (!pwmBus) return;
        realAdapter.readFordRaw("0200", "0202");
        AppLog.i(this, TAG, "Ford code-count PIDs 22 0200 | 22 0202 (not confirmed, logged as evidence only): "
                + realAdapter.lastEnhancedReply());
    }

    /**
     * Mode 04, but only from a fresh read that worked: the codes and light state as
     * they are right now are saved first, so clearing never destroys the evidence.
     */
    private void clearCodes() throws IOException {
        // Ford's procedure is key on, engine off; the PCM may ignore a clear while running.
        if (LiveReadings.engineRunning) {
            DiagnosticCodes.message = "Shut the engine off and leave the key on, then clear the codes.";
            return;
        }
        DTCReader.CodeRead read = readTroubleCodes(true);
        if (read.stoppedBecause != null) {
            DiagnosticCodes.message = "The engine started, so nothing was cleared.";
            autoScanPending = true;
            return;
        }
        DiagnosticCodes.Scan before = DiagnosticCodes.Scan.of(System.currentTimeMillis(), read);
        publishScan(before);
        if (!before.succeeded()) {
            DiagnosticCodes.message = "Couldn't read the codes first, so nothing was cleared. "
                    + "Try again with the key on and the engine off.";
            return;
        }
        if (before.codes.isEmpty() && !Boolean.TRUE.equals(before.milOn)) {
            DiagnosticCodes.message = "The truck has no codes to clear.";
            return;
        }
        DiagnosticCodes.beforeClear = AppSettings.addCodesBeforeClear(this, before);
        AppLog.i(this, TAG, "Codes before clearing (saved): stored " + before.stored.logText()
                + ", pending " + before.pending.logText() + memoryLog(before) + ", check engine light "
                + (before.milOn == null ? "unknown" : (before.milOn ? "on" : "off")));

        boolean cleared = realAdapter.clearTroubleCodes();
        AppLog.i(this, TAG, cleared ? "Trouble codes cleared" : "Clear codes: truck didn't confirm");
        scanCodes();
        DiagnosticCodes.Scan after = DiagnosticCodes.lastScan;
        if (after == before) return; // the engine started mid re-read; scanCodes already said so
        int left = after == null ? 0 : after.codes.size();
        if (!cleared) {
            DiagnosticCodes.message = "The truck didn't confirm the clear. Check that the key is on and the engine is off.";
        } else if (left > 0) {
            // Said plainly: a clear that leaves codes behind hasn't fixed anything.
            DiagnosticCodes.message = "The truck confirmed the clear, but " + left + (left == 1 ? " code is" : " codes are")
                    + " still there. A fault that is still present sets its code again at once. "
                    + "The codes from before are saved below.";
        } else {
            DiagnosticCodes.message = "Codes cleared. The codes from before are saved below.";
        }
    }

    /** Shows a finished read on the Checks tab and saves it, so a failed read stays failed across restarts. */
    private void publishScan(DiagnosticCodes.Scan scan) {
        DiagnosticCodes.lastScan = scan;
        DiagnosticCodes.message = null;
        AppSettings.setLastCodeScan(this, scan);
        autoScanPending = false;
        AppLog.i(this, TAG, "Trouble codes: stored " + scan.stored.logText() + ", pending " + scan.pending.logText()
                + memoryLog(scan)
                + ", check engine light " + (scan.milOn == null ? "unknown" : (scan.milOn ? "on" : "off")));
    }

    private static String memoryLog(DiagnosticCodes.Scan scan) {
        return scan.memory == null ? "" : ", Ford memory " + scan.memory.logText();
    }

    /**
     * Light state, stored and pending codes, and on J1850 PWM Ford's memory codes,
     * each retried (see DTCReader.readAll).
     * {@code watchCrank} checks RPM between tries and stops if the starter turns,
     * so a retry never holds up timing a crank. Every exchange goes in the debug log.
     */
    private DTCReader.CodeRead readTroubleCodes(boolean watchCrank) throws IOException {
        crankSeenAt = 0;
        ELM327Adapter.Trace previous = realAdapter.getTrace();
        realAdapter.setTrace(adapterTrace);
        try {
            return DTCReader.readAll(new DTCReader.Link() {
                @Override
                public String requestCodes(DTCReader.Mode mode) throws IOException {
                    return realAdapter.requestTroubleCodes(mode);
                }

                @Override
                public int[] readPid01() throws IOException {
                    return realAdapter.readPid(0x01);
                }

                @Override
                public String pauseBeforeRetry() throws IOException {
                    return pauseBetweenCodeReads(watchCrank);
                }

                @Override
                public String requestFordMemoryPatiently() throws IOException {
                    return realAdapter.requestFordMemoryPatiently();
                }
            }, supportedPids.contains(0x01), pwmBus);
        } finally {
            realAdapter.setTrace(previous);
        }
    }

    /** Waits out the gap before another try; returns ENGINE_STARTED instead when the engine turned meanwhile. */
    private String pauseBetweenCodeReads(boolean watchCrank) throws IOException {
        try {
            Thread.sleep(DTCReader.RETRY_GAP_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted between code reads");
        }
        if (!watchCrank || !supportedPids.contains(PidCatalog.RPM)) return null;
        double rpm = PidCatalog.get(PidCatalog.RPM).decode(realAdapter.readPid(PidCatalog.RPM));
        if (!(rpm > 0)) return null;
        crankSeenAt = System.currentTimeMillis();
        LiveReadings.values.put(PidCatalog.RPM, rpm); // holds off the next automatic read until the crank is over
        return DTCReader.ENGINE_STARTED;
    }

    private void handleLinkLoss() {
        if (realAdapter != null) realAdapter.disconnect();
        supportedPids = Collections.emptySet();
        LiveReadings.clearValues();
        LiveReadings.status = "Lost connection to OBD adapter — retrying";
    }

    private void pollOnce() throws IOException {
        if (crankLog != null) {
            pollCranking();
            return;
        }
        Set<Integer> want = new LinkedHashSet<>(AppSettings.getDashboardPids(this));
        want.add(PidCatalog.RPM);
        want.add(PidCatalog.SPEED);
        want.add(PidCatalog.MAF);
        want.add(PidCatalog.FUEL_RATE);
        want.add(PidCatalog.ENGINE_OIL_TEMP);

        // A reading that is no longer asked for has no current value. Left in place it would
        // be graphed and recorded as a flat line that was never measured.
        LiveReadings.values.keySet().removeIf(id -> {
            PidCatalog.Pid def = PidCatalog.get(id);
            return def != null && !def.computed && !want.contains(id)
                    && !(id == 0x0B && want.contains(PidCatalog.COMPUTED_BOOST));
        });
        if (want.contains(PidCatalog.COMPUTED_BOOST)) {
            want.add(0x0B); // manifold pressure, and Ford's outside-air pressure when the bus has it
            if (pwmBus) want.add(PidCatalog.FORD_BARO);
        }

        // Sort what's wanted into standard readings and Ford ones; the plan then picks which
        // are due this pass, so slow or silent readings don't hold up the fast ones.
        long now = System.currentTimeMillis();
        List<Integer> standard = new ArrayList<>();
        List<Integer> ford = new ArrayList<>();
        boolean adapterVolts = false;
        for (int id : want) {
            PidCatalog.Pid def = PidCatalog.get(id);
            if (def == null || def.computed) continue;
            if (def.fordCode != null && pwmBus) {
                ford.add(id);
            } else if (def.fordCode == null && supportedPids.contains(id)) {
                standard.add(id);
            } else if (def.pcmFallbackCode != null && pwmBus) {
                ford.add(id); // not offered as standard: asked of the PCM in Ford's terms, below
            } else if (id == MODULE_VOLTS_PID) {
                adapterVolts = true; // the truck doesn't offer it; the adapter measures it below
            } else if (id != PidCatalog.ENGINE_OIL_TEMP || !pwmBus) { // oil temp on a PWM truck: Ford's PID, below
                pollPlan.notOffered(id);
                LiveReadings.states.put(id, PollPlan.State.NOT_OFFERED);
            }
        }
        for (int id : pollPlan.due(standard, now)) {
            PidCatalog.Pid def = PidCatalog.get(id);
            double value = def.decode(realAdapter.readPid(id));
            noteReading(def, value, now, false);
        }
        if (!fordOilTemp && pwmBus && !supportedPids.contains(PidCatalog.ENGINE_OIL_TEMP)
                && now - lastOilProbe >= OIL_PROBE_RETRY_MS) {
            probeFordOilTemp();
            if (fordOilTemp) AppLog.i(this, TAG, "Ford oil temp (22 1310) is answering now");
        }
        if (pwmBus && !supportedPids.contains(PidCatalog.ENGINE_OIL_TEMP)) {
            if (!fordOilTemp) {
                LiveReadings.states.put(PidCatalog.ENGINE_OIL_TEMP, realAdapter.fordRefused("1310")
                        ? PollPlan.State.REFUSED : PollPlan.State.NO_ANSWER);
            } else if (now - lastOilRead >= OIL_READ_INTERVAL_MS) {
                lastOilRead = now;
                double oilC = realAdapter.readFordEngineOilTempC();
                putOrRemove(PidCatalog.ENGINE_OIL_TEMP, Double.isNaN(oilC) ? Double.NaN : oilC * 9.0 / 5.0 + 32.0);
                LiveReadings.states.put(PidCatalog.ENGINE_OIL_TEMP,
                        Double.isNaN(oilC) ? PollPlan.State.NO_ANSWER : PollPlan.State.LIVE);
            }
        }

        // Every Ford reading that is due shares one switch to the PCM's address and back,
        // and so does the PCM's battery voltage (VPWR) when the battery tile is due.
        List<Integer> fordDue = pollPlan.due(ford, now);
        boolean voltsDue = adapterVolts && now - lastVoltsRead >= VOLTS_READ_INTERVAL_MS;
        boolean askPcmVolts = voltsDue && batteryVolts.askPcm(pwmBus, now);
        int fordCount = fordDue.size() + (askPcmVolts ? 1 : 0);
        int[][] raw = new int[fordCount][];
        if (fordCount > 0) {
            String[] codes = new String[fordCount];
            for (int i = 0; i < fordDue.size(); i++) codes[i] = pcmCode(PidCatalog.get(fordDue.get(i)));
            if (askPcmVolts) codes[fordCount - 1] = BatteryVolts.FORD_CODE;
            raw = realAdapter.readFordRaw(codes);
            for (int i = 0; i < fordDue.size(); i++) {
                PidCatalog.Pid def = PidCatalog.get(fordDue.get(i));
                double value = def.fordCode != null ? def.decode(raw[i]) : def.decodePcmFallback(raw[i]);
                noteReading(def, value, now, realAdapter.fordRefused(codes[i]));
            }
        }
        if (voltsDue) {
            lastVoltsRead = now;
            double pcmVolts = askPcmVolts ? BatteryVolts.decodePcm(raw[fordCount - 1]) : Double.NaN;
            if (askPcmVolts && batteryVolts.pcmResult(pcmVolts, now)) {
                AppLog.i(this, TAG, batteryVolts.pcmAnswers()
                        ? String.format(Locale.US, "Battery voltage from the PCM (22 1172): %.2f V", pcmVolts)
                        : "PCM stopped answering battery voltage (22 1172), reply '"
                                + realAdapter.lastReplyTo("22" + BatteryVolts.FORD_CODE)
                                + "'; using the adapter's reading (ATRV), asking the PCM again in 30 s");
            }
            double volts = batteryVolts.pick(pcmVolts, realAdapter::readVolts);
            putOrRemove(MODULE_VOLTS_PID, volts);
            LiveReadings.batteryVoltsSource = batteryVolts.source().label;
            LiveReadings.states.put(MODULE_VOLTS_PID,
                    Double.isNaN(volts) ? PollPlan.State.NO_ANSWER : PollPlan.State.LIVE);
        }
        updateBoost(want);
        recordAndRemember(now, LiveReadings.values);

        lastConnectedTimestamp = now;
        Double rpm = LiveReadings.values.get(PidCatalog.RPM);
        Double obdSpeed = LiveReadings.values.get(PidCatalog.SPEED);
        // One dropped RPM answer must not pause the trip while the truck is plainly moving.
        boolean engineRunning = (rpm != null && rpm > 0) || (obdSpeed != null && obdSpeed > 0);
        if (engineRunning) lastEngineTurning = now;
        trackKeyOnAndCrank(now, rpm, engineRunning);
        stallLog.add(now, LiveReadings.values);
        onEngineEvents(engineWatch.update(now, rpm), now, rpm);
        if (crankLog != null) return; // cranking: the next ticks read only what the crank check needs

        if (!engineRunning) {
            LiveReadings.engineRunning = false;
            LiveReadings.status = "Truck connected — engine off";
            lastTickTimestamp = now;
            gpsGapMiles.reset();
            if (engineOffSince == 0) engineOffSince = now;
            if (activeSession != null && now - engineOffSince > END_TRIP_AFTER_ENGINE_OFF_MS) {
                endSession(now);
            }
            updateNotification("Connected — engine off");
            return;
        }
        engineOffSince = 0;
        LiveReadings.engineRunning = true;
        LiveReadings.status = "Engine running";

        double rawDtSeconds = (now - lastTickTimestamp) / 1000.0;
        lastTickTimestamp = now;
        boolean gap = rawDtSeconds > MAX_TICK_SECONDS;
        double dtSeconds = (rawDtSeconds <= 0 || gap) ? 0 : rawDtSeconds;
        double gapGpsMiles = gpsGapMiles.sumThenReset();

        // Distance = speed x engine-on time, the same integration MPG uses.
        double speedMph = obdSpeed != null ? obdSpeed : lastSpeedMph;
        double distanceDeltaMiles = speedMph * (dtSeconds / 3600.0);
        double engineHoursDelta = dtSeconds / 3600.0;
        if (gap && gapGpsMiles > 0) {
            // The OBD link dropped mid-drive (reconnect, stall); GPS saw the miles driven meanwhile.
            distanceDeltaMiles = gapGpsMiles;
            engineHoursDelta = rawDtSeconds / 3600.0;
            AppLog.i(this, TAG, String.format(java.util.Locale.US,
                    "Filled a %.0f s OBD gap with %.2f GPS miles", rawDtSeconds, gapGpsMiles));
        }

        Double maf = LiveReadings.values.get(PidCatalog.MAF);
        Double fuelRate = LiveReadings.values.get(PidCatalog.FUEL_RATE);
        boolean fuelKnown = maf != null || fuelRate != null;
        double gallonsPerHour = maf != null
                ? MpgCalculator.fuelGallonsPerHour(maf.floatValue())
                : (fuelRate != null ? fuelRate : 0);
        double gallonsDelta = gallonsPerHour * (dtSeconds / 3600.0);
        lastInstantMpg = (gallonsPerHour > 0.01 && speedMph > 0.5) ? speedMph / gallonsPerHour : 0;

        // Oil life runs on engine oil temp, the 7.3L's real thermal signal; no reading adds no heat penalty.
        Double oilTempF = LiveReadings.values.get(PidCatalog.ENGINE_OIL_TEMP);

        if (activeSession == null) startSession(now);

        pendingMiles += distanceDeltaMiles;
        pendingHours += engineHoursDelta;
        pendingGallons += gallonsDelta;
        pendingOilPercent += OilLifeEngine.percentUsed(distanceDeltaMiles, profile.severeDuty,
                rpm != null ? rpm : 0, oilTempF != null ? oilTempF : 0);

        activeSession.distanceMiles += distanceDeltaMiles;
        activeSession.fuelGallonsUsed += gallonsDelta;
        activeSession.maxSpeedMph = Math.max(activeSession.maxSpeedMph, speedMph);
        if (activeSession.fuelGallonsUsed > 0) {
            activeSession.avgMpg = activeSession.distanceMiles / activeSession.fuelGallonsUsed;
        }
        distanceSincePoint += distanceDeltaMiles;

        // Computed dashboard tiles
        if (fuelKnown) {
            LiveReadings.values.put(PidCatalog.COMPUTED_INSTANT_MPG, lastInstantMpg);
        } else {
            LiveReadings.values.remove(PidCatalog.COMPUTED_INSTANT_MPG);
        }
        if (activeSession.avgMpg > 0) {
            LiveReadings.values.put(PidCatalog.COMPUTED_TRIP_MPG, activeSession.avgMpg);
        } else {
            LiveReadings.values.remove(PidCatalog.COMPUTED_TRIP_MPG);
        }
        LiveReadings.values.put(PidCatalog.COMPUTED_TRIP_MILES, activeSession.distanceMiles);
        LiveReadings.values.put(PidCatalog.COMPUTED_TRIP_TIME, (now - activeSession.startTimestamp) / 1000.0);
        LiveReadings.values.put(PidCatalog.COMPUTED_ODOMETER, profile.odometerMiles + pendingMiles);

        if (now - lastPersistTimestamp >= PERSIST_INTERVAL_MS) {
            lastPersistTimestamp = now;
            persist(now, speedMph, rpm != null ? rpm : 0, maf != null ? maf : 0);
        }
    }

    /**
     * Files one reading's result: the value (or its absence) for the dashboard, and the
     * outcome for the poll plan. The first time a reading is given up on, the truck's raw
     * reply goes in the debug log, which is what's needed to fix a wrong request.
     */
    /**
     * The Ford PID this reading is asked as on this truck: its own Ford code, or its PCM
     * fallback when the truck doesn't offer the standard one; null for a plain Mode 01 read.
     */
    private String pcmCode(PidCatalog.Pid def) {
        if (def.fordCode != null) return def.fordCode;
        if (pwmBus && def.pcmFallbackCode != null && !supportedPids.contains(def.id)) return def.pcmFallbackCode;
        return null;
    }

    private void noteReading(PidCatalog.Pid def, double value, long now, boolean refused) {
        PollPlan.State before = pollPlan.state(def.id);
        putOrRemove(def.id, value);
        if (!Double.isNaN(value)) {
            pollPlan.answered(def.id, now);
        } else if (refused) {
            pollPlan.refused(def.id, now);
        } else {
            pollPlan.missed(def.id, now);
        }
        PollPlan.State after = pollPlan.state(def.id);
        LiveReadings.states.put(def.id, after);
        if (after != before && after.unavailable()) {
            String code = pcmCode(def);
            String request = code != null ? "22" + code : String.format(Locale.US, "01%02X", def.id);
            AppLog.i(this, TAG, def.name + " (" + (code != null ? "22 " + code + " to the PCM" : def.request()) + "): " + after.label + ". The truck's reply: "
                    + realAdapter.lastReplyTo(request) + ". Asked again every "
                    + (after == PollPlan.State.REFUSED ? "5 minutes" : "30 seconds") + ".");
        } else if (after == PollPlan.State.LIVE && before.unavailable()) {
            AppLog.i(this, TAG, def.name + " is answering now");
        }
    }

    /**
     * Boost is manifold pressure minus outside air pressure. Outside air pressure is Ford's
     * BARO reading when the truck answers it; otherwise the manifold pressure seen with the
     * engine stopped this key cycle (with no airflow the two are the same). With neither,
     * there is no boost value: it is never guessed from a standard sea-level number.
     */
    private void updateBoost(Set<Integer> want) {
        Double map = LiveReadings.values.get(0x0B);
        Double rpm = LiveReadings.values.get(PidCatalog.RPM);
        if (map != null && rpm != null && rpm == 0) engineOffMapPsi = map;
        if (!want.contains(PidCatalog.COMPUTED_BOOST)) {
            LiveReadings.values.remove(PidCatalog.COMPUTED_BOOST);
            return;
        }
        Double baro = LiveReadings.values.get(PidCatalog.FORD_BARO);
        double outside = baro != null ? baro : engineOffMapPsi;
        putOrRemove(PidCatalog.COMPUTED_BOOST, map == null || Double.isNaN(outside) ? Double.NaN : map - outside);
    }

    /** Feeds the graphs, and the CSV file while recording. A file problem never stops tracking. */
    private void recordAndRemember(long now, java.util.Map<Integer, Double> values) {
        for (java.util.Map.Entry<Integer, Double> e : values.entrySet()) {
            LiveReadings.history.add(e.getKey(), now, e.getValue());
        }
        try {
            if (LiveReadings.recordRequested && recorder == null) startRecording(now);
            if (recorder != null && (!LiveReadings.recordRequested || now - recorder.startedAt() > MAX_RECORDING_MS)) {
                stopRecording(LiveReadings.recordRequested ? "Stopped after 6 hours" : null);
            }
            if (recorder != null) recorder.tick(now, values);
        } catch (IOException | RuntimeException e) {
            AppLog.e(this, TAG, "Recording failed", e);
            recorder = null;
            LiveReadings.recording = false;
            LiveReadings.recordRequested = false;
            LiveReadings.recordStatus = "Recording stopped: " + e.getMessage();
        }
    }

    private void startRecording(long now) throws IOException {
        java.io.File dir = new java.io.File(getFilesDir(), "livelogs");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Couldn't create " + dir);
        recordingFile = new java.io.File(dir, "live-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date(now)) + ".csv");
        recorder = new com.autosentry.app.obd.LiveRecorder(new java.io.OutputStreamWriter(
                new java.io.FileOutputStream(recordingFile), java.nio.charset.StandardCharsets.UTF_8),
                AppSettings.getDashboardPids(this), now);
        LiveReadings.recording = true;
        LiveReadings.recordStatus = "Recording the dashboard's readings once a second…";
        AppLog.i(this, TAG, "Recording live data to " + recordingFile.getName());
    }

    /** Closes the file and copies it to Downloads/AutoSentry, where the Files app and USB can reach it. */
    private void stopRecording(String why) {
        if (recorder == null) return;
        com.autosentry.app.obd.LiveRecorder done = recorder;
        java.io.File file = recordingFile;
        recorder = null;
        LiveReadings.recording = false;
        LiveReadings.recordRequested = false;
        String prefix = why == null ? "" : why + ". ";
        try {
            done.close();
            String where = TabletFiles.saveBinary(this, file.getName(), "text/csv",
                    out -> com.autosentry.app.util.FileIo.copy(file, out));
            file.delete();
            LiveReadings.recordStatus = prefix + "Saved " + done.rows() + " rows to " + where;
        } catch (IOException | RuntimeException e) {
            AppLog.e(this, TAG, "Couldn't save the recording to Downloads", e);
            LiveReadings.recordStatus = prefix + "Recorded " + done.rows() + " rows, but saving to Downloads failed ("
                    + e.getMessage() + "). The file is kept inside the app and goes into the next backup.";
        }
        AppLog.i(this, TAG, "Recording: " + LiveReadings.recordStatus);
    }

    private static void putOrRemove(int id, double value) {
        if (Double.isNaN(value)) {
            LiveReadings.values.remove(id);
        } else {
            LiveReadings.values.put(id, value);
        }
    }

    /** While the starter turns: only RPM, ICP/IPR and battery voltage, as often as the bus answers. */
    private void pollCranking() throws IOException {
        double rpmValue = PidCatalog.get(PidCatalog.RPM).decode(realAdapter.readPid(PidCatalog.RPM));
        Double rpm = Double.isNaN(rpmValue) ? null : rpmValue;
        double[] icpIpr = pwmBus ? realAdapter.readFordIcpIpr() : new double[]{Double.NaN, Double.NaN};
        double volts = realAdapter.readVolts();
        long now = System.currentTimeMillis();
        crankLog.add(now, rpmValue, icpIpr[0], icpIpr[1], volts > 0 ? volts : Double.NaN);
        if (rpm == null) {
            LiveReadings.values.remove(PidCatalog.RPM);
        } else {
            LiveReadings.values.put(PidCatalog.RPM, rpm);
        }
        // The crank is the part of a no-start worth graphing and recording. Only what was
        // read on this pass goes in; the other readings aren't asked for while cranking.
        java.util.Map<Integer, Double> fresh = new java.util.HashMap<>();
        if (rpm != null) fresh.put(PidCatalog.RPM, rpm);
        if (pwmBus) {
            putOrRemove(PidCatalog.FORD_ICP, icpIpr[0]);
            putOrRemove(PidCatalog.FORD_IPR, icpIpr[1]);
            if (!Double.isNaN(icpIpr[0])) fresh.put(PidCatalog.FORD_ICP, icpIpr[0]);
            if (!Double.isNaN(icpIpr[1])) fresh.put(PidCatalog.FORD_IPR, icpIpr[1]);
        }
        recordAndRemember(now, fresh);
        LiveReadings.status = crankLog.liveLine();
        updateNotification(LiveReadings.status);
        lastConnectedTimestamp = now;
        lastTickTimestamp = now; // cranking isn't engine-on time
        if (rpm != null && rpm > 0) lastEngineTurning = now;
        trackKeyOnAndCrank(now, rpm, rpm != null && rpm > 0); // the key cycle's crank timing keeps counting
        onEngineEvents(engineWatch.update(now, rpm), now, rpm);
    }

    private void onEngineEvents(List<EngineWatch.Event> events, long now, Double rpm) {
        for (EngineWatch.Event event : events) {
            switch (event) {
                case STALLED: {
                    long at = engineWatch.lastStallAt();
                    String where = saveReport("stall", at, stallLog.report(at));
                    AppLog.i(this, TAG, "Stall: RPM fell to 0 with the key on. Report: " + where);
                    postAlert(STALL_ALERT_ID, "Engine stalled",
                            "RPM fell to 0 with the key on. Last minute of readings saved to " + where);
                    break;
                }
                case CRANK_STARTED:
                    crankLog = new CrankLog(now);
                    crankLog.add(now, rpm != null ? rpm : Double.NaN, Double.NaN, Double.NaN, Double.NaN);
                    LiveReadings.status = crankLog.liveLine();
                    break;
                case STARTED:
                case NO_START: {
                    boolean started = event == EngineWatch.Event.STARTED;
                    String summary = crankLog.summary(started, now);
                    String where = saveReport("crank", crankLog.startedAt(), crankLog.report(started, now));
                    AppLog.i(this, TAG, summary + ". Report: " + where);
                    postAlert(CRANK_ALERT_ID, started ? "Engine started" : "No start", summary + ". Saved to " + where);
                    crankLog = null;
                    break;
                }
            }
        }
    }

    /** Writes a report to the tablet; returns where it went, or why it didn't. */
    private String saveReport(String kind, long at, String text) {
        String name = kind + "_" + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date(at)) + ".csv";
        try {
            return TabletFiles.save(this, name, text);
        } catch (IOException | RuntimeException e) {
            AppLog.e(this, TAG, "Couldn't save " + name, e);
            return "nowhere (" + e.getMessage() + ")";
        }
    }

    /** Writes pending driving as deltas, then reloads the row to pick up UI edits (odometer, oil change). */
    private void flushProfile() {
        if (pendingMiles > 0 || pendingHours > 0 || pendingGallons > 0 || pendingOilPercent > 0) {
            db.vehicleProfileDao().applyDrive(pendingMiles, pendingHours, pendingGallons, pendingOilPercent);
            pendingMiles = pendingHours = pendingGallons = pendingOilPercent = 0;
        }
        VehicleProfile fresh = db.vehicleProfileDao().getSync();
        if (fresh != null) profile = fresh;
    }

    private void persist(long now, double speedMph, double rpm, double maf) {
        flushProfile();
        db.sessionDao().update(activeSession);

        TripPoint point = new TripPoint();
        point.sessionId = activeSession.id;
        point.timestamp = now;
        point.latitude = lastLat;
        point.longitude = lastLon;
        point.speedMph = speedMph;
        point.distanceDeltaMiles = distanceSincePoint;
        point.rpm = (int) Math.round(rpm);
        point.mafGramsPerSec = (float) maf;
        point.instantMpg = lastInstantMpg;
        db.tripPointDao().insert(point);
        distanceSincePoint = 0;

        updateNotification(String.format(java.util.Locale.US,
                "%.0f mph | %.1f MPG | Oil life %.0f%%",
                speedMph, lastInstantMpg, profile.oilLifePercent));
    }

    private void startSession(long now) {
        activeSession = new Session();
        activeSession.startTimestamp = now;
        activeSession.startOdometerMiles = profile.odometerMiles + pendingMiles;
        activeSession.id = db.sessionDao().insert(activeSession);
        distanceSincePoint = 0;
        mainHandler.post(this::startGps);
    }

    private void endSession(long now) {
        activeSession.endTimestamp = now;
        db.sessionDao().update(activeSession);
        flushProfile();
        activeSession = null;
        checkServiceAlerts();
        mainHandler.post(this::stopGps);
    }

    /** Service alerts wait until the truck is parked — never a buzz mid-drive. */
    private void checkServiceAlerts() {
        try {
            ServiceAlertPolicy.checkAndNotify(this, profile, db.maintenanceDao(), db.sessionDao());
        } catch (RuntimeException e) {
            AppLog.e(this, TAG, "Service alert check failed", e);
        }
    }

    private void postAlert(int id, String title, String text) {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, NotificationUtils.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true);

        android.app.NotificationManager manager =
                (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(id, builder.build());
        }
    }

    private static String describePids(Set<Integer> pids) {
        StringBuilder sb = new StringBuilder();
        for (int pid : new java.util.TreeSet<>(pids)) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format("%02X", pid));
        }
        return sb.toString();
    }

    private android.app.Notification buildNotification(String text) {
        NotificationCompat.Builder builder = NotificationUtils.trackingNotificationBuilder(this, activeSession != null)
                .setContentText(text);
        return builder.build();
    }

    private void updateNotification(String text) {
        android.app.NotificationManager manager =
                (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NotificationUtils.TRACKING_NOTIFICATION_ID, buildNotification(text));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        stopped = true;
        isRunning = false;
        mainHandler.removeCallbacks(pollTask);
        unregisterReceiver(wakeReceiver);
        if (motionSensor != null) sensors.cancelTriggerSensor(motionListener, motionSensor);
        AlarmManager alarms = getSystemService(AlarmManager.class);
        if (alarms != null) alarms.cancel(idleCheckIntent);
        gpsTracker.stop();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        LiveReadings.clearValues();
        LiveReadings.supported = Collections.emptySet();
        LiveReadings.status = stopReason != null ? stopReason : LiveReadings.IDLE_STATUS;
        try {
            ioExecutor.execute(() -> {
                try {
                    if (realAdapter != null) realAdapter.disconnect();
                    boolean hadTrip = activeSession != null;
                    if (hadTrip) {
                        activeSession.endTimestamp = System.currentTimeMillis();
                        db.sessionDao().update(activeSession);
                    }
                    finishKoeo();
                    stopRecording("Tracking stopped");
                    if (profile != null) flushProfile();
                    if (hadTrip) checkServiceAlerts(); // key-off drops the adapter before the engine-off timer ends the trip
                } finally {
                    cleanupPending = false;
                }
            });
        } catch (RejectedExecutionException ignored) {
            cleanupPending = false;
        }
        ioExecutor.shutdown();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
