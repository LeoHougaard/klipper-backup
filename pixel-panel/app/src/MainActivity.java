package dev.leo.voronpanel;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.json.*;

/** Native touch console; Klipper on the Pi owns print execution. */
public final class MainActivity extends Activity {
  final Handler ui = new Handler(Looper.getMainLooper());
  final ExecutorService reads = Executors.newSingleThreadExecutor(),
      actions = Executors.newSingleThreadExecutor(),
      urgent = Executors.newSingleThreadExecutor(),
      images = Executors.newSingleThreadExecutor();
  final ExecutorService fileReads = Executors.newSingleThreadExecutor();
  final ArrayList<Runnable> bindings = new ArrayList<>(), dialogBindings = new ArrayList<>();
  final ArrayList<Runnable> railBindings = new ArrayList<>();
  final ArrayList<View> persistentControls = new ArrayList<>();
  static final int GUTTER = PanelUi.GUTTER, ACTION_HEIGHT = 60;
  PanelUi p;
  PrinterClient client;
  JSONObject status = new JSONObject();
  long seen, lastPoll, pageGeneration, lastFileRequest, noticeUntil;
  boolean filesFetching;
  String fileError = "";
  volatile long connectionGeneration;
  boolean resumed, polling, commandBusy, emergencyBusy, cameraDecoding, destroyed;
  volatile boolean filamentOperation, filamentWaiting, filamentCancelled;
  String page = "Home",
      prepareTab = "Move",
      homeMode = "",
      lastError = "",
      actionLabel = "",
      notice = "";
  int noticeColor = PanelUi.MUTED, filamentTemperature = 200, probeCount = 5;
  TextView connection, feedback;
  boolean overviewVisible;
  TextView dialogFeedback;
  String urgentMessage = "", dialogNotice = "";
  int calibrationResultColor = PanelUi.ACCENT;
  LinearLayout workspace, navigationRail, dialogFooter;
  Dialog activeDialog;
  static final class Destination {
    final String page, tab;

    Destination(String page, String tab) {
      this.page = page;
      this.tab = tab;
    }

    boolean matches(String next, String nextTab) {
      return page.equals(next) && (!page.equals("Prepare") || tab.equals(nextTab));
    }
  }

  final ArrayDeque<Destination> pageHistory = new ArrayDeque<>();
  boolean localAccessDenied;
  boolean navigatingBack, emergencyShutdownObserved;
  Button emergencyButton, dialogClose;
  int sideInset, screenTopInset, screenBottomInset, sheetWidthDp;
  LinearLayout actionRow;
  PanelPage panel;
  double xyStep = 10, zStep = .1, extrudeStep = 5, paperStep = .025;
  double xySpeed = 20, zSpeed = 5, extrudeSpeed = 3;
  boolean calibrationRequested;
  String calibrationResult = "";
  String filamentForJob;
  String draggingHeater;
  double temperaturePreview;
  byte[] displayedFrame;
  ImageView cameraImage;
  Bitmap plateSource, plateArt;
  TextView cameraOverlay;
  ArrayList<JSONObject> files = new ArrayList<>();
  final Map<String, JSONObject> metadata = new ConcurrentHashMap<>();
  final Map<String, Bitmap> thumbnails = new ConcurrentHashMap<>();
  final Set<String> fileMetadataRequests = new HashSet<>();
  long fileRefreshGeneration;
  LinearLayout fileList;
  String fileFilter = "";
  final Runnable heartbeat =
      new Runnable() {
        public void run() {
          if (!resumed || destroyed) return;
          if (!polling && SystemClock.elapsedRealtime() - lastPoll >= 1800) poll();
          if (page.equals("Home")
              && ready()
              && !filesFetching
              && SystemClock.elapsedRealtime() - lastFileRequest > 15000) fetchFiles();
          updateViews();
          ui.postDelayed(this, 500);
        }
      };

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    p = new PanelUi(this);
    filamentTemperature = getSharedPreferences("panel", 0).getInt("filament_temperature", 200);
    client = new PrinterClient(this);
    if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        && getIntent().hasExtra("test_endpoint")) {
      client =
          new PrinterClient(
              PrinterClient.normalize(getIntent().getStringExtra("test_endpoint")), "");
      if (getIntent().getBooleanExtra("test_reverse_landscape", false))
        setRequestedOrientation(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE);
    }
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().setDecorFitsSystemWindows(false);
    WindowManager.LayoutParams window = getWindow().getAttributes();
    window.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
    getWindow().setAttributes(window);
    getWindow().setStatusBarColor(PanelUi.BG);
    getWindow().setNavigationBarColor(PanelUi.BG);
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    getWindow()
        .getDecorView()
        .setOnApplyWindowInsetsListener((v, insets) -> {
          Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
              | WindowInsets.Type.mandatorySystemGestures());
          Insets cutout = insets.getInsets(WindowInsets.Type.displayCutout());
          screenTopInset = Math.max(bars.top, cutout.top);
          screenBottomInset = Math.max(Math.max(bars.bottom, cutout.bottom),
              insets.getInsets(WindowInsets.Type.ime()).bottom);

          // Use one safe rectangle for every row, including the footer.
          // Keep both edges identical, including when the phone rotates 180°.
          int edge = Math.max(bars.left, bars.right);
          for (int i = 0; i < 4; i++) {
            RoundedCorner corner = insets.getRoundedCorner(i);
            if (corner == null) continue;
            int r = corner.getRadius();
            int y = Math.min(r, p.dp(GUTTER - 2));
            int arc = r - (int) Math.sqrt(y * (2.0 * r - y));
            edge = Math.max(edge, arc - y);
          }
          sideInset = Math.max(edge, Math.max(cutout.left, cutout.right));
          v.setPadding(sideInset, screenTopInset, sideInset, screenBottomInset);
          if (activeDialog != null) positionSheet(activeDialog);
          return insets;
        });
    localAccessDenied = needsLocalAccess();
    show("Home");
    if (Build.VERSION.SDK_INT >= 33)
      getOnBackInvokedDispatcher()
          .registerOnBackInvokedCallback(
              android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
    if (localAccessDenied) requestPermissions(new String[] {Manifest.permission.ACCESS_LOCAL_NETWORK}, 12);
  }

  boolean needsLocalAccess() {
    return Build.VERSION.SDK_INT >= 37
        && checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED;
  }

  void refreshLocalAccess() {
    boolean denied = needsLocalAccess();
    if (localAccessDenied == denied) return;
    localAccessDenied = denied;
    seen = lastPoll = 0;
    lastError = "";
    updateViews();
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    refreshLocalAccess();
    ui.removeCallbacks(heartbeat);
    ui.post(heartbeat);
    startConnection();
    if (getSharedPreferences("panel", 0).getBoolean("monitor_on_open", false)
        && !MonitorService.running
        && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
      startCamera();
  }

  @Override
  protected void onPause() {
    super.onPause();
    filamentCancelled = true;
    if (draggingHeater != null) notice = "";
    draggingHeater = null;
    resumed = false;
    if (panel != null) panel.finishMotion();
    ui.removeCallbacks(heartbeat);
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    if (panel != null) panel.finishMotion();
    ui.removeCallbacksAndMessages(null);
    reads.shutdownNow();
    actions.shutdownNow();
    urgent.shutdownNow();
    images.shutdownNow();
    fileReads.shutdownNow();
    super.onDestroy();
  }

  @Override
  public void onBackPressed() {
    if (pageHistory.isEmpty() && page.equals("Home")) {
      moveTaskToBack(true);
      return;
    }
    Destination previous = pageHistory.pollLast();
    navigatingBack = true;
    try {
      if (previous != null && previous.page.equals("Prepare")) openPrepare(previous.tab);
      else show(previous == null ? "Home" : previous.page);
    } finally {
      navigatingBack = false;
    }
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN && panel != null && panel.moving()) {
      // The moving workspace has no active hit targets. Both rails remain live.
      Rect target = new Rect();
      panel.deck.getGlobalVisibleRect(target);
      if (target.contains((int) event.getRawX(), (int) event.getRawY())) return true;
      panel.finishMotion();
    }
    if (activeDialog != null && activeDialog.isShowing() && emergencyButton != null) {
      Rect target = new Rect();
      emergencyButton.getGlobalVisibleRect(target);
      boolean allowed = target.contains((int) event.getRawX(), (int) event.getRawY());
      for (View control : persistentControls) {
        control.getGlobalVisibleRect(target);
        allowed |= target.contains((int) event.getRawX(), (int) event.getRawY());
      }
      if (!allowed) return true;
    }
    return super.dispatchTouchEvent(event);
  }

  void startConnection() {
    if (!getSharedPreferences("panel", 0).getBoolean("gateway_enabled", true)) return;
    try {
      ConnectionService.start(this, client);
    } catch (Exception e) {
      tell("Local sharing could not start. Open connection settings.", PanelUi.AMBER);
    }
  }

  void poll() {
    polling = true;
    lastPoll = SystemClock.elapsedRealtime();
    final PrinterClient target = client;
    final long generation = connectionGeneration;
    reads.execute(() -> {
      try {
        JSONObject next = target.status();
        ui.post(() -> {
          if (destroyed || target != client || generation != connectionGeneration) return;
          status = next;
          seen = SystemClock.elapsedRealtime();
          lastError = "";
        });
      } catch (Exception e) {
        ui.post(() -> {
          if (destroyed || target != client || generation != connectionGeneration) return;
          lastError = message(e);
          seen = 0;
        });
      } finally {
        ui.post(() -> polling = false);
      }
    });
  }

  JSONObject obj(String name) {
    JSONObject v = status.optJSONObject(name);
    return v == null ? new JSONObject() : v;
  }

  String engine() {
    return obj("webhooks").optString("state", "");
  }

  String jobState() {
    return obj("print_stats").optString("state", "");
  }

  boolean fresh() {
    return seen > 0 && SystemClock.elapsedRealtime() - seen < 6000;
  }

  boolean ready() {
    return fresh()
        && engine().equals("ready")
        && Arrays.asList("standby", "printing", "paused", "complete", "cancelled", "error")
            .contains(jobState());
  }

  boolean idle() {
    return ready() && !jobState().equals("printing") && !jobState().equals("paused");
  }

  boolean activePrint() {
    return ready() && (jobState().equals("printing") || jobState().equals("paused"));
  }

  boolean manual() {
    return ready() && obj("manual_probe").optBoolean("is_active");
  }

  boolean capable(String command) {
    JSONArray names = status.optJSONArray("_commands");
    if (names == null) return false;
    for (int i = 0; i < names.length(); i++) if (command.equals(names.optString(i))) return true;
    return false;
  }

  static double finite(JSONObject o, String key) {
    double v = o.optDouble(key, Double.NaN);
    return Double.isFinite(v) ? v : Double.NaN;
  }

  String value(double n, int decimals) {
    return Double.isFinite(n) ? String.format(Locale.US, "%." + decimals + "f", n) : "—";
  }

  String temperature(String heater) {
    return fresh() ? value(finite(obj(heater), "temperature"), 0) + "°" : "—";
  }

  boolean heating() {
    for (String h : new String[] {"extruder", "heater_bed"})
      if (finite(obj(h), "target") > finite(obj(h), "temperature") + 3) return true;
    return false;
  }

  boolean connecting() {
    return seen == 0 && lastError.isEmpty();
  }

  String stateTitle() {
    if (!fresh() && localAccessDenied) return "No access";
    if (!fresh()) return connecting() ? "Connecting" : "Disconnected";
    if (!engine().equals("ready"))
      return engine().equals("shutdown")
          ? "Printer shutdown"
          : engine().equals("error") ? "Printer error" : "Starting Klipper";
    if (!ready()) return "Status unavailable";
    if (!urgentMessage.isEmpty()) return emergencyBusy ? "Stopping…" : "Check stop";
    if (manual()) return "Paper calibration";
    if (jobState().equals("paused")) return "Print paused";
    if (jobState().equals("printing")) return "Printing";
    if (jobState().equals("complete")) return "Print complete";
    if (jobState().equals("error")) return "Print failed";
    return heating() ? "Heating" : "Ready";
  }

  String mode() {
    if (!fresh() && localAccessDenied) return "unavailable:permission";
    if (!ready())
      return "unavailable:"
          + (fresh() ? engine() : connecting() ? "connecting" : "disconnected");
    if (manual()) return "paper:" + obj("y_axis_z_offset").optInt("calibration_point", 0);
    return (activePrint() ? "active:" + jobState() + ":" : "idle:" + jobState() + ":")
        + obj("print_stats").optString("filename");
  }

  void updateViews() {
    if (destroyed || connection == null) return;
    if (!urgentMessage.isEmpty() && fresh()) {
      if (engine().equals("shutdown") || engine().equals("error")) emergencyShutdownObserved = true;
      else if (engine().equals("ready") && emergencyShutdownObserved && !emergencyBusy) {
        urgentMessage = "";
        emergencyShutdownObserved = false;
      }
    }
    if (page.equals("Home") && !homeMode.equals(mode())) {
      show("Home");
      return;
    }
    if (page.equals("Prepare")
        && prepareTab.equals("Bed setup")
        && !bedMode.equals(manual() ? "paper" : "setup")) {
      show("Prepare");
      return;
    }
    String title = stateTitle();
    connection.setTextSize(title.length() > 11 ? 13 : 16);
    connection.setText(title);
    if (!urgentMessage.isEmpty() || emergencyBusy) panel.finishMotion();
    boolean fault = !urgentMessage.isEmpty() || fresh()
        && (engine().equals("shutdown") || engine().equals("error") || jobState().equals("error"));
    connection.setTextColor(fault ? PanelUi.DANGER
        : !ready() || jobState().equals("paused") || heating() ? PanelUi.AMBER : PanelUi.GOOD);
    if (!commandBusy && noticeUntil > 0 && SystemClock.elapsedRealtime() > noticeUntil) notice = "";
    feedback.setText(
        !urgentMessage.isEmpty() ? urgentMessage : commandBusy ? actionLabel + "…" : notice);
    feedback.setVisibility(feedback.getText().length() == 0 ? View.GONE : View.VISIBLE);
    feedback.setTextColor(
        !urgentMessage.isEmpty() ? PanelUi.DANGER : commandBusy ? PanelUi.ACCENT : noticeColor);
    if (dialogFeedback != null) {
      dialogFeedback.setText(commandBusy ? actionLabel + "…" : dialogNotice);
      dialogFeedback.setVisibility(dialogFeedback.length() == 0 ? View.GONE : View.VISIBLE);
      dialogFeedback.setTextColor(commandBusy ? PanelUi.ACCENT : noticeColor);
    }
    for (Runnable b : railBindings) b.run();
    for (Runnable b : new ArrayList<>(bindings)) b.run();
    for (Runnable b : new ArrayList<>(dialogBindings)) b.run();
    updateCamera();
  }

  void tell(String text, int color) {
    notice = text;
    noticeUntil = SystemClock.elapsedRealtime() + (color == PanelUi.DANGER ? 15000 : 6000);
    noticeColor = color;
    if (activeDialog != null) dialogNotice = text;
    if (feedback != null) {
      feedback.setText(text);
      feedback.setTextColor(color);
    }
  }

  static String message(Exception e) {
    if (e instanceof java.net.SocketTimeoutException)
      return "Response not confirmed. Check printer status before retrying.";
    return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
  }

  void bindText(TextView v, Supplier<String> s) {
    bindings.add(() -> v.setText(s.get()));
    v.setText(s.get());
  }

  Button button(String label, String icon, int style, Runnable action) {
    return p.button(label, icon, style, action);
  }

  void gate(Button v, BooleanSupplier s) {
    bindings.add(() -> v.setEnabled(s.getAsBoolean() && !commandBusy));
    v.setEnabled(s.getAsBoolean() && !commandBusy);
  }

  void add(LinearLayout parent, View v, int height) {
    parent.addView(v, new LinearLayout.LayoutParams(-1, height < 0 ? height : p.dp(height)));
  }

  void subtext(LinearLayout parent, String text) {
    TextView t = p.text(text, 13, PanelUi.MUTED);
    t.setLineSpacing(p.dp(2), 1);
    parent.addView(t);
  }

  void hideKeyboard() {
    View focused = getCurrentFocus();
    if (focused != null) {
      ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
          .hideSoftInputFromWindow(focused.getWindowToken(), 0);
      focused.clearFocus();
    }
  }

  void textInput(EditText input, int action, Runnable submit) {
    input.setBackground(p.outline(PanelUi.RAISED));
    input.setHintTextColor(PanelUi.MUTED);
    p.pad(input, 12, 8);
    input.setImeOptions(
        action
            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN);
    input.setOnEditorActionListener((v, id, event) -> {
      if (id == action
          || event != null
              && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
              && event.getAction() == KeyEvent.ACTION_UP) {
        if (submit != null) submit.run();
        hideKeyboard();
        return true;
      }
      return false;
    });
  }

  void rowButtons(LinearLayout parent, Button... buttons) {
    LinearLayout row = p.row();
    for (Button b : buttons) p.weighted(row, b, 48);
    add(parent, row, 48);
  }

  LinearLayout scroll(LinearLayout parent) {
    ScrollView s = new ScrollView(this);
    s.setFillViewport(true);
    LinearLayout body = p.col();
    s.addView(body);
    parent.addView(s, new LinearLayout.LayoutParams(-1, -1));
    return body;
  }

  void show(String next) {
    show(next, !next.equals(page));
  }

  void buildPanel() {
    panel = new PanelPage(this, p);
    navigationRail = p.roundedColumn();
    String[] names = {"Home", "Prepare", "Files", "Camera", "More"};
    String[] icons = {"home", "move", "files", "camera", "more"};
    for (int i = 0; i < names.length; i++) {
      String name = names[i];
      View item = p.navigation(name, icons[i], () -> {
        if (name.equals("Prepare")) openPrepare("Move");
        else if (!name.equals(page)) show(name);
      });
      navigationRail.addView(item, new LinearLayout.LayoutParams(-1, 0, 1));
    }
    panel.install(navigationRail, statusRail(), stopButton());
    railBindings.addAll(bindings);
    bindings.clear();
    setContentView(panel);
  }

  void show(String next, boolean animate) {
    show(next, animate, prepareTab);
  }

  void show(String next, boolean animate, String tabName) {
    if (panel == null) buildPanel();
    panel.finishMotion();
    if (filamentOperation && !next.equals("Prepare")) filamentCancelled = true;
    Destination current = new Destination(page, prepareTab);
    if (!current.matches(next, tabName)) {
      hideKeyboard();
      if (!navigatingBack) {
        // The visible return button and Android Back should unwind the same path.
        if (!pageHistory.isEmpty() && pageHistory.peekLast().matches(next, tabName)) {
          pageHistory.removeLast();
        } else {
          if (pageHistory.size() >= 12) pageHistory.removeFirst();
          pageHistory.addLast(current);
        }
      }
    }
    prepareTab = tabName;
    page = next;
    pageGeneration++;
    bindings.clear();
    cameraImage = null;
    cameraOverlay = null;
    displayedFrame = null;
    fileList = null;
    overviewVisible = page.equals("Home") && ready() && !manual()
        && !Arrays.asList("error", "cancelled").contains(jobState());
    boolean move = page.equals("Prepare") && prepareTab.equals("Move");
    boolean filament = page.equals("Prepare") && prepareTab.equals("Filament");
    int tab = page.equals("Home") ? 0 : move || filament ? 1 : page.equals("Files") ? 2
        : page.equals("Camera") ? 3 : 4;
    if (overviewVisible || move || filament) actionRow = p.grid(1, 1, 1);
    else if (page.equals("Files")) actionRow = p.grid(5, 2);
    else actionRow = p.grid(1, 1);
    LinearLayout main = p.col();
    workspace = p.col();
    workspace.setContentDescription("Screen: " + page);
    main.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1));
    feedback = p.text("", 12, PanelUi.MUTED);
    feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    feedback.setMaxLines(2);
    feedback.setEllipsize(TextUtils.TruncateAt.END);
    feedback.setPadding(0, p.dp(4), 0, 0);
    feedback.setVisibility(View.GONE);
    add(main, feedback, -2);
    switch (page) {
      case "Home":
        homeMode = mode();
        home();
        break;
      case "Prepare":
        prepare();
        break;
      case "Files":
        filesPage();
        break;
      case "Camera":
        cameraPage();
        break;
      case "Connection":
        connectionPage();
        break;
      default:
        morePage();
    }
    p.gap(main, GUTTER);
    add(main, actionRow, ACTION_HEIGHT);
    boolean dialog = activeDialog != null && activeDialog.isShowing();
    panel.display(main, tab, navigatingBack || move,
        animate && resumed && !dialog && !emergencyBusy && urgentMessage.isEmpty());
    panel.requestFocus();
    updateViews();
    if (dialog) sheetFocus(true);
  }

  Button stopButton() {
    emergencyButton = button("E-stop", "stop", 2, this::emergencyStop);
    emergencyButton.setContentDescription("Emergency stop");
    return emergencyButton;
  }

  LinearLayout statusRail() {
    LinearLayout statusRail = p.roundedColumn();
    LinearLayout identity = p.col();
    identity.setGravity(Gravity.CENTER_VERTICAL);
    identity.setContentDescription("Connection details");
    identity.setBackground(p.buttonBackground(4));
    identity.setOnClickListener(v -> show("Connection"));
    p.pad(identity, 10, 0);
    LinearLayout machine = p.row();
    TextView brand = p.label("VORON 0.2r1");
    brand.setTextSize(12);
    machine.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
    ImageView wifi = new ImageView(this);
    wifi.setImageDrawable(new PanelUi.Icon(this, "wifi", PanelUi.MUTED));
    wifi.setScaleType(ImageView.ScaleType.FIT_CENTER);
    machine.addView(wifi, new LinearLayout.LayoutParams(p.dp(19), p.dp(19)));
    add(identity, machine, 22);
    connection = p.text("Connecting", 16, PanelUi.MUTED);
    connection.setMaxLines(2);
    connection.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    identity.addView(connection);
    statusRail.addView(identity, new LinearLayout.LayoutParams(-1, 0, 1));
    p.divider(statusRail, GUTTER, 10);
    addStatusHeater(statusRail, "Nozzle", "extruder");
    p.divider(statusRail, GUTTER, 10);
    addStatusHeater(statusRail, "Bed", "heater_bed");
    LinearLayout printTools = p.col();
    p.divider(printTools, GUTTER, 10);
    Button tune = p.quietButton("Tune print", "speed", this::tuningSheet);
    p.pad(tune, 4, 6);
    tune.setContentDescription("Print tuning");
    gate(tune, () -> activePrint() && !manual());
    printTools.addView(tune, new LinearLayout.LayoutParams(-1, -1));
    bindings.add(() -> printTools.setVisibility(activePrint() ? View.VISIBLE : View.GONE));
    add(statusRail, printTools, 76);
    TextView fast = p.text("FAST", 11, PanelUi.AMBER);
    fast.setGravity(Gravity.CENTER);
    bindings.add(() -> fast.setVisibility(fastControls() ? View.VISIBLE : View.GONE));
    add(statusRail, fast, 24);
    return statusRail;
  }

  void sheetFocus(boolean open) {
    if (workspace != null) {
      panel.finishMotion();
      workspace.setAlpha(open ? .58f : 1f);
    }
    if (navigationRail != null) navigationRail.setAlpha(open ? .35f : 1f);
    for (int i = 0; i < actionRow.getChildCount(); i++)
      actionRow.getChildAt(i).setAlpha(open ? .35f : 1f);
  }

  void addStatusHeater(LinearLayout rail, String title, String heater) {
    LinearLayout cell = p.col();
    cell.setGravity(Gravity.CENTER_VERTICAL);
    p.pad(cell, 10, 0);
    TextView label = p.text(title, 14, PanelUi.MUTED);
    label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    TextView handle = p.text("↕", 17, PanelUi.MUTED);
    handle.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
    handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    LinearLayout line = p.row(), reading = p.row();
    ImageView icon = new ImageView(this);
    icon.setImageResource(getResources().getIdentifier(
        heater.equals("extruder") ? "hotend" : "heated_bed", "drawable", getPackageName()));
    icon.setColorFilter(PanelUi.MUTED);
    line.addView(icon, new LinearLayout.LayoutParams(p.dp(19), p.dp(19)));
    p.gap(line, 6);
    line.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    line.addView(handle, new LinearLayout.LayoutParams(p.dp(18), p.dp(20)));
    add(cell, line, 23);
    TextView actual = p.text("", 24, PanelUi.TEXT), target = p.text("", 13, PanelUi.MUTED);
    reading.setGravity(Gravity.TOP);
    actual.setLetterSpacing(-.035f);
    actual.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    actual.setSingleLine();
    target.setMaxLines(1);
    reading.setBaselineAligned(true);
    bindText(actual, () -> temperature(heater));
    bindText(
        target,
        () -> {
          double n =
              heater.equals(draggingHeater) ? temperaturePreview : finite(obj(heater), "target");
          return fresh() && Double.isFinite(n)
              ? heater.equals(draggingHeater)
                  ? " → " + value(n, 0) + "°"
                  : n > 0 ? " / " + value(n, 0) + "°" : " / off"
              : " / —";
        });
    reading.addView(actual);
    target.setTag("heater-target");
    reading.addView(target, new LinearLayout.LayoutParams(-2, -2));
    cell.addView(reading, new LinearLayout.LayoutParams(-1, -2));
    ProgressBar heat = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    heat.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    heat.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(PanelUi.LINE));
    heat.setProgressTintList(android.content.res.ColorStateList.valueOf(PanelUi.AMBER));
    add(cell, heat, 6);
    cell.setContentDescription("Set " + title.toLowerCase(Locale.US) + " temperature");
    cell.setOnClickListener(v -> temperatureSheet(heater));
    temperatureDrag(cell, heater);
    cell.setFocusable(true);
    cell.setBackground(p.buttonBackground(4));
    persistentControls.add(cell);
    bindings.add(() -> {
      boolean enabled = ready() && !manual() && !commandBusy;
      cell.setEnabled(enabled);
      boolean dragging = heater.equals(draggingHeater);
      label.setTextColor(dragging ? PanelUi.AMBER : PanelUi.MUTED);
      handle.setVisibility(enabled || dragging ? View.VISIBLE : View.INVISIBLE);
      handle.setTextColor(dragging ? PanelUi.AMBER : PanelUi.MUTED);
      target.setTypeface(Typeface.create(dragging ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
      double setpoint = finite(obj(heater), "target");
      double measured = finite(obj(heater), "temperature");
      boolean warm = fresh() && setpoint > 0 && setpoint > measured + 3;
      target.setTextColor(heater.equals(draggingHeater) ? PanelUi.AMBER : PanelUi.MUTED);
      actual.setTextColor(warm ? PanelUi.AMBER : PanelUi.TEXT);
      heat.setVisibility(warm && !heater.equals(draggingHeater) ? View.VISIBLE : View.INVISIBLE);
      if (warm) heat.setProgress((int) (100 * measured / setpoint));
    });
    rail.addView(cell, new LinearLayout.LayoutParams(-1, 0, 1));
  }

  void home() {
    if (overviewVisible) {
      dashboard();
      return;
    }
    LinearLayout columns = p.grid(3, 2);
    LinearLayout left = p.col(), right = p.col();
    p.pad(left, GUTTER, 0);
    p.pad(right, GUTTER, 0);
    columns.addView(left);
    columns.addView(right);
    add(workspace, columns, -1);
    if (!ready()) {
      unavailable(left);
      right.setGravity(Gravity.CENTER_VERTICAL);
      right.addView(p.heading("Connection path"));
      p.gap(right, 14);
      TextView address = p.text(client.base, 13, PanelUi.MUTED);
      address.setMaxLines(2);
      add(right, address, 40);
      statusLine(right, "Pixel sharing", () -> ConnectionService.running ? "On" : "Off");
      statusLine(right, "Moonraker", () -> fresh() ? "Responding" : localAccessDenied ? "No access"
          : connecting() ? "Waiting…" : "No response");
      statusLine(right, "Klipper", () -> fresh() ? engine() : "Unknown");
      p.gap(right, 14);
      add(right, button("Connection settings", "wifi", 0, () -> show("Connection")), 48);
      return;
    }
    if (manual()) {
      left.addView(p.label("BED CALIBRATION"));
      p.gap(left, 12);
      left.addView(p.heading("Continue the paper test"));
      p.gap(left, 10);
      subtext(left, "The printer is waiting for the next nozzle contact measurement.");
      p.gap(left, 18);
      actionRow.addView(button("Continue calibration", "calibrate", 1, () -> openPrepare("Bed setup")));
      actionRow.addView(button("Connection settings", "wifi", 0, () -> show("Connection")));
      right.addView(p.label("IN PROGRESS"));
      p.gap(right, 12);
      subtext(right, "Accept or abort the active paper contact before other printer tasks.");
      return;
    }
    finishedJob(left, right);
  }

  void statusLine(LinearLayout parent, String label, Supplier<String> reading) {
    LinearLayout row = p.row();
    row.addView(p.text(label, 13, PanelUi.MUTED), new LinearLayout.LayoutParams(0, -1, 1));
    TextView value = p.text("", 13, PanelUi.TEXT);
    bindText(value, reading);
    row.addView(value);
    add(parent, row, 30);
  }

  ImageView preview(LinearLayout parent, int width, int height, Supplier<String> filename) {
    ImageView image = new ImageView(this);
    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
    image.setContentDescription("Model preview");
    final Bitmap[] previous = {null};
    final String[] previousName = {null};
    bindings.add(() -> {
      String name = filename.get();
      Bitmap bitmap = thumbnails.get(name);
      if (!Objects.equals(previousName[0], name) || previous[0] != bitmap) {
        previousName[0] = name;
        previous[0] = bitmap;
        image.setBackgroundColor(previewBackground(bitmap));
        if (bitmap != null) image.setImageBitmap(bitmap);
        else image.setImageDrawable(new PanelUi.Icon(this, "files", PanelUi.MUTED));
      }
    });
    parent.addView(
        image, new LinearLayout.LayoutParams(width < 0 ? width : p.dp(width), height < 0 ? height : p.dp(height)));
    return image;
  }

  int previewBackground(Bitmap bitmap) {
    if (bitmap == null) return PanelUi.SURFACE;
    int color = bitmap.getPixel(0, 0), w = bitmap.getWidth() - 1, h = bitmap.getHeight() - 1;
    // Slicer previews may have an opaque flat background. Extend that color
    // through the letterbox area instead of cropping the model to fill it.
    for (int corner : new int[] {color, bitmap.getPixel(w, 0), bitmap.getPixel(0, h), bitmap.getPixel(w, h)}) {
      if (android.graphics.Color.alpha(corner) != 255
          || Math.abs(android.graphics.Color.red(corner) - android.graphics.Color.red(color)) > 3
          || Math.abs(android.graphics.Color.green(corner) - android.graphics.Color.green(color)) > 3
          || Math.abs(android.graphics.Color.blue(corner) - android.graphics.Color.blue(color)) > 3)
        return PanelUi.SURFACE;
    }
    return color;
  }

  JSONObject recentFile() {
    return files.isEmpty() ? null : files.get(0);
  }

  String recentName() {
    JSONObject file = recentFile();
    return file == null ? "" : file.optString("path");
  }

  void dashboard() {
    boolean printing = activePrint();
    boolean paused = jobState().equals("paused");
    boolean complete = jobState().equals("complete");
    Supplier<String> filename = printing || complete
        ? () -> obj("print_stats").optString("filename") : this::recentName;
    Runnable details = () -> {
      JSONObject file = listedFile(filename.get());
      if (file != null) fileDetails(file); else show("Files");
    };

    LinearLayout model = plateCard(details);
    add(workspace, model, -1);
    plateStage(model, filename);
    if (printing) add(model, printProgressBar(), 7);
    plateCaption(model, printing, () -> filename.get().isEmpty() ? "No file selected" : friendly(filename.get()),
        () -> {
          String name = filename.get();
          if (name.isEmpty()) return filesFetching ? "Loading files…" : "Browse files";
          if (printing || complete) {
            double seconds = finite(obj("print_stats"), "print_duration");
            if (Double.isFinite(seconds)) return duration(seconds) + (complete ? " total" : " elapsed");
          }
          JSONObject file = listedFile(name);
          if (file == null) return "Browse files";
          return fileSummary(file, metadata.get(name));
        });

    LinearLayout actions = actionRow;
    Button filament = filamentShortcut();
    if (printing) {
      Button pause = button(paused ? "Resume" : "Pause", paused ? "play" : "pause", 1, this::pauseResume);
      Button cancel = button("Cancel print", null, 0, this::cancelPrint);
      cancel.setTextColor(p.ink(PanelUi.DANGER));
      for (Button action : new Button[] {pause, cancel}) gate(action, this::activePrint);
      actions.addView(pause);
      if (paused) actions.addView(filament);
      else {
        Button speed = button("", null, 0, this::printSpeedSheet);
        bindText(speed, () -> "Speed " + value(tuneValue(status, "speed_factor"), 0) + "%");
        gate(speed, this::activePrint);
        actions.addView(speed);
      }
      actions.addView(cancel);
    } else {
      Button print = button("", "play", 1, details);
      p.pad(print, 4, 4);
      bindText(print, () -> listedFile(filename.get()) == null ? "Choose file"
          : complete ? "Print again" : "Review print");
      Button preheat = button("Preheat", "heat", 0, this::preheatSheet);
      preheat.setContentDescription("Temperature presets");
      gate(preheat, this::idle);
      for (Button action : new Button[] {print, filament, preheat})
        actions.addView(action);
    }
  }

  LinearLayout plateCard(Runnable open) {
    LinearLayout card = p.roundedColumn();
    card.setForeground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(PanelUi.RIPPLE), null,
        p.shape(Color.WHITE, PanelUi.CONTROL_RADIUS)));
    card.setContentDescription("Print details");
    card.setFocusable(true);
    card.setOnClickListener(v -> open.run());
    return card;
  }

  void plateStage(LinearLayout card, Supplier<String> filename) {
    // Allow warnings without moving the footer or covering printer controls.
    ((ViewGroup) feedback.getParent()).removeView(feedback);
    feedback.setMaxLines(3);
    p.pad(feedback, 14, 4);
    add(card, feedback, -2);
    PlateView plate = new PlateView(this);
    card.addView(plate, new LinearLayout.LayoutParams(-1, 0, 1));
    final Bitmap[] current = {null};
    bindings.add(() -> {
      Bitmap source = thumbnails.get(filename.get());
      if (source == current[0]) return;
      current[0] = source;
      plate.setModel(source == plateSource ? plateArt : null);
      if (source == null || source == plateSource) return;
      long generation = pageGeneration;
      fileReads.execute(() -> {
        Bitmap art = PlateView.contours(source);
        ui.post(() -> {
          if (destroyed || generation != pageGeneration || current[0] != source) return;
          plateSource = source;
          plateArt = art;
          plate.setModel(art);
        });
      });
    });
  }

  void plateCaption(LinearLayout card, boolean printing, Supplier<String> title, Supplier<String> summary) {
    LinearLayout caption = p.row(), copy = p.col();
    caption.setBackgroundColor(PanelUi.RAISED);
    p.pad(caption, 16, 0);
    copy.setGravity(Gravity.CENTER_VERTICAL);
    TextView name = p.text("", 16, PanelUi.TEXT);
    name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    name.setMaxLines(2);
    name.setEllipsize(TextUtils.TruncateAt.END);
    bindText(name, title);
    copy.addView(name);
    TextView detail = p.text("", 12, PanelUi.MUTED);
    detail.setSingleLine();
    detail.setEllipsize(TextUtils.TruncateAt.END);
    bindText(detail, summary);
    p.gap(copy, 4);
    copy.addView(detail);
    caption.addView(copy, new LinearLayout.LayoutParams(0, -1, 1));
    if (printing) {
      LinearLayout progress = p.col();
      progress.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
      TextView percent = p.text("", 21, PanelUi.ACCENT);
      percent.setGravity(Gravity.END);
      bindText(percent, () -> value(progress() * 100, 0) + "%");
      progress.addView(percent);
      TextView time = p.text("", 12, PanelUi.MUTED);
      time.setGravity(Gravity.END);
      bindText(time, () -> timeLeft() + layerText());
      progress.addView(time);
      p.pad(progress, 12, 0);
      caption.addView(progress);
    }
    ImageView arrow = new ImageView(this);
    arrow.setImageDrawable(new PanelUi.Icon(this, "arrow", PanelUi.MUTED));
    caption.addView(arrow, new LinearLayout.LayoutParams(p.dp(18), p.dp(18)));
    add(card, caption, 62);
  }

  void plateIdentity(LinearLayout parent, String filename) {
    LinearLayout identity = p.row();
    preview(identity, 88, 88, () -> filename);
    LinearLayout info = plateInfo(filename);
    info.setPadding(p.dp(12), 0, 0, 0);
    identity.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
    add(parent, identity, 88);
  }

  LinearLayout plateInfo(String filename) {
    LinearLayout info = p.col();
    TextView name = p.text(friendly(filename), 17, PanelUi.TEXT);
    name.setMaxLines(2);
    name.setEllipsize(TextUtils.TruncateAt.END);
    add(info, name, 44);
    TextView material = p.text("", 12, PanelUi.MUTED);
    bindText(
        material,
        () -> {
          JSONObject meta = metadata.get(filename);
          return meta == null ? "Stored G-code" : meta.optString("filament_type", "Stored G-code");
        });
    add(info, material, 20);
    TextView elapsed = p.text("", 12, PanelUi.MUTED);
    bindText(
        elapsed,
        () -> duration(finite(obj("print_stats"), "print_duration")) + " elapsed" + layerText());
    add(info, elapsed, 22);
    return info;
  }

  String layerText() {
    JSONObject info = obj("print_stats").optJSONObject("info");
    return info != null && info.optInt("total_layer") > 0
        ? " · Layer " + info.optInt("current_layer") + "/" + info.optInt("total_layer")
        : "";
  }

  String timeLeft() {
    double seconds = finite(obj("print_stats"), "print_duration"), f = progress();
    return Double.isFinite(seconds) && f > .02
        ? "~" + duration(seconds * (1 - f) / f) + " left"
        : "Calculating…";
  }

  void liveZControls(LinearLayout right) {
    LinearLayout title = p.row();
    title.addView(
        p.text("Z offset", 15, PanelUi.TEXT), new LinearLayout.LayoutParams(0, p.dp(24), 1));
    right.addView(title);
    TextView offset = p.text("", 16, PanelUi.ACCENT);
    dialogBindings.add(() -> offset.setText(value(zOffset(), 3) + " mm"));
    title.addView(offset);
    p.gap(right, 8);
    Button closer = button("Closer −0.025", null, 0, () -> adjustZ(-.025));
    Button further = button("Further +0.025", null, 0, () -> adjustZ(.025));
    closer.setTextSize(12);
    further.setTextSize(12);
    p.pad(closer, 5, 8);
    p.pad(further, 5, 8);
    dialogGate(closer, () -> activePrint() && homed("xyz"));
    dialogGate(further, () -> activePrint() && homed("xyz"));
    rowButtons(right, closer, further);
    p.gap(right, 8);
  }

  void finishedJob(LinearLayout left, LinearLayout right) {
    boolean failed = jobState().equals("error");
    TextView state =
        p.text(
            failed
                ? "Print failed"
                : jobState().equals("cancelled") ? "Print cancelled" : "Print finished",
            24,
            failed ? PanelUi.DANGER : PanelUi.ACCENT);
    left.addView(state);
    p.gap(left, 10);
    plateIdentity(left, obj("print_stats").optString("filename"));
    p.gap(left, 10);
    TextView outcome =
        p.text(
            failed
                ? obj("print_stats").optString("message", "The print was interrupted.")
                : "Clear the plate before starting another print.",
            13,
            PanelUi.MUTED);
    outcome.setMaxLines(2);
    add(left, outcome, 36);
    p.gap(left, 10);
    actionRow.addView(
        button(
            failed ? "Print again" : "Reprint",
            "play",
            1,
            () -> {
              JSONObject file = listedFile(obj("print_stats").optString("filename"));
              if (file != null) fileDetails(file);
              else show("Files");
            }));
    actionRow.addView(button("Choose print", "files", 0, () -> show("Files")));
    right.addView(p.text(failed ? "Inspect and prepare" : "Next plate", 18, PanelUi.TEXT));
    p.gap(right, 10);
    TextView next = p.text("", 13, PanelUi.MUTED);
    next.setMaxLines(3);
    bindText(
        next,
        () ->
            failed
                ? "Check the plate, nozzle and filament before trying again."
                : finite(obj("extruder"), "target") > 0 || finite(obj("heater_bed"), "target") > 0
                    ? "Heaters are still on. Cool down when finished."
                    : "Heaters are off.");
    add(right, next, 42);
    LinearLayout cooldown = p.col();
    p.gap(cooldown, 14);
    add(cooldown, button("Cool down", "heat", 0,
        () -> gcode("Turning heaters off", "TURN_OFF_HEATERS", Policy.IDLE, null)), 48);
    add(right, cooldown, -2);
    bindings.add(() -> cooldown.setVisibility(
        finite(obj("extruder"), "target") > 0 || finite(obj("heater_bed"), "target") > 0
            ? View.VISIBLE : View.GONE));
    p.gap(right, 6);
    add(right, button("Change filament", "filament", 0, () -> openPrepare("Filament")), 48);
  }

  double progress() {
    double n = finite(obj("virtual_sdcard"), "progress");
    return Double.isFinite(n) ? Math.max(0, Math.min(1, n)) : 0;
  }

  double zOffset() {
    JSONArray a = obj("gcode_move").optJSONArray("homing_origin");
    return a == null ? Double.NaN : a.optDouble(2, Double.NaN);
  }

  ProgressBar printProgressBar() {
    ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    bar.setProgressTintList(android.content.res.ColorStateList.valueOf(PanelUi.ACCENT));
    bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(PanelUi.LINE));
    // Opening a running job starts at its actual progress, never a fictitious 0%.
    bar.setProgress((int) (progress() * 100));
    bindings.add(() -> {
      int target = (int) (progress() * 100);
      if (bar.getProgress() != target) bar.setProgress(target, PanelUi.motionEnabled());
    });
    return bar;
  }

  String remaining() {
    double seconds = finite(obj("print_stats"), "print_duration");
    if (!Double.isFinite(seconds)) return "Time unavailable";
    JSONObject info = obj("print_stats").optJSONObject("info");
    String layer =
        info != null && info.optInt("total_layer") > 0
            ? " · Layer " + info.optInt("current_layer") + "/" + info.optInt("total_layer")
            : "";
    if (jobState().equals("paused")) return duration(seconds) + " elapsed";
    double f = progress();
    return f > .02
        ? "~" + duration(seconds * (1 - f) / f) + " left" + layer
        : duration(seconds) + " elapsed" + layer;
  }

  static String duration(double seconds) {
    if (!Double.isFinite(seconds) || seconds < 0) return "—";
    int minutes = (int) Math.ceil(seconds / 60);
    return minutes >= 60 ? minutes / 60 + "h " + minutes % 60 + "m" : minutes + "m";
  }

  static String friendly(String filename) {
    if (filename == null || filename.isEmpty()) return "Untitled plate";
    return filename
        .substring(filename.lastIndexOf('/') + 1)
        .replaceFirst("(?i)\\.(gcode|gco|g)$", "")
        .replace('_', ' ');
  }

  void unavailable(LinearLayout body) {
    if (!fresh()) {
      PlateView printer = new PlateView(this, PanelUi.BG);
      printer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      body.addView(printer, new LinearLayout.LayoutParams(-1, 0, 1));
      p.gap(body, 12);
    }
    if (!fresh() && localAccessDenied) {
      body.addView(p.heading("Local network access"));
      p.gap(body, 10);
      subtext(body, "Allow Voron to reach the printer on your network. Open Permissions in App settings, then return here to reconnect.");
      p.gap(body, 16);
      actionRow.addView(button("App settings", null, 1, () -> {
        try {
          startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
              Uri.fromParts("package", getPackageName(), null)));
        } catch (ActivityNotFoundException e) {
          openSettings(Settings.ACTION_APPLICATION_SETTINGS);
        }
      }));
      actionRow.addView(button("Join Wi-Fi", "wifi", 0, () -> openSettings(Settings.ACTION_WIFI_SETTINGS)));
      return;
    }
    body.addView(p.heading(fresh() ? "Printer stopped"
        : connecting() ? "Connecting to Voron…" : "Printer unavailable"));
    p.gap(body, 10);
    TextView detail =
        p.text(
            fresh()
                ? obj("webhooks").optString("state_message", "Klipper is not ready.")
                : connecting()
                    ? "Waiting for Moonraker to report the printer state."
                    : "Check the Pi's power and the printer address.",
            14,
            PanelUi.MUTED);
    detail.setMaxLines(3);
    body.addView(detail);
    p.gap(body, 12);
    subtext(
        body,
        fresh() && !engine().equals("ready")
            ? "Resolve the reported printer fault before restarting Klipper."
            : "For local printing, connect the Pixel and printer to the same network.");
    p.gap(body, 16);
    if (fresh() && !engine().equals("ready")) {
      actionRow.addView(button("Restart Klipper", "refresh", 0, () -> recover(false)));
      actionRow.addView(button("Firmware restart", null, 0, () -> recover(true)));
    } else {
      Button retry = button(connecting() ? "Connecting…" : "Retry", "refresh", 1, () -> {
        lastPoll = 0;
        if (!polling) poll();
      });
      retry.setEnabled(!connecting());
      actionRow.addView(retry);
      actionRow.addView(button("Error details", null, 0, () -> information(
          "Connection error", lastError.isEmpty() ? "Waiting for a printer response." : lastError)));
    }
  }

  enum Policy {
    READY,
    IDLE,
    FILAMENT,
    MANUAL
  }

  interface Action {
    void run(JSONObject current, PrinterClient destination) throws Exception;
  }

  void runAction(String label, Policy policy, Action work, Runnable success) {
    if (commandBusy) {
      tell(actionLabel + " is still running", PanelUi.AMBER);
      return;
    }
    if (!ready()) {
      tell("Connect to a ready printer first", PanelUi.AMBER);
      return;
    }
    final PrinterClient destination = client;
    final long generation = connectionGeneration;
    commandBusy = true;
    actionLabel = label;
    updateViews();
    actions.execute(() -> {
      try {
        JSONObject current = destination.status();
        validate(current, policy);
        if (generation != connectionGeneration || destroyed) return;
        work.run(current, destination);
        JSONObject observed = null;
        try {
          observed = destination.status();
        } catch (Exception ignored) {
        }
        final JSONObject after = observed;
        ui.post(() -> {
          if (generation != connectionGeneration || destroyed) return;
          if (after != null) {
            status = after;
            seen = SystemClock.elapsedRealtime();
            lastError = "";
          }
          tell(label + " · done", PanelUi.ACCENT);
          if (success != null) success.run();
        });
      } catch (Exception e) {
        ui.post(() -> {
          if (generation == connectionGeneration && !destroyed)
            tell(label + " · " + message(e), e instanceof CancellationException ? PanelUi.AMBER : PanelUi.DANGER);
          if (label.equals("Starting bed calibration")) {
            calibrationRequested = false;
            calibrationResult =
                "Start response not confirmed. Check printer status before retrying.";
            calibrationResultColor = PanelUi.AMBER;
          }
        });
      } finally {
        ui.post(() -> {
          if (policy == Policy.FILAMENT) { filamentOperation = false; filamentWaiting = false; }
          commandBusy = false;
          actionLabel = "";
          lastPoll = 0;
          updateViews();
        });
      }
    });
  }

  void validate(JSONObject current, Policy policy) throws Exception {
    JSONObject hooks = current.optJSONObject("webhooks");
    if (hooks == null || !"ready".equals(hooks.optString("state")))
      throw new Exception("Printer is not ready");
    JSONObject print = current.optJSONObject("print_stats");
    String state = print == null ? "" : print.optString("state");
    if (!Arrays.asList("standby", "complete", "cancelled", "error", "printing", "paused")
        .contains(state)) throw new Exception("Print state is unavailable");
    if (policy == Policy.IDLE && (state.equals("printing") || state.equals("paused")))
      throw new Exception("Wait until the print has finished");
    if (policy == Policy.FILAMENT && state.equals("printing"))
      throw new Exception("Pause the print before changing filament");
    JSONObject probe = current.optJSONObject("manual_probe");
    if (policy == Policy.MANUAL && (probe == null || !probe.optBoolean("is_active")))
      throw new Exception("The paper test is not active");
    if (policy != Policy.MANUAL && probe != null && probe.optBoolean("is_active"))
      throw new Exception("Finish or abort the paper test first");
  }

  void gcode(String label, String script, Policy policy, Runnable success) {
    runAction(label, policy, (s, d) -> d.gcode(script), success);
  }

  void emergencyStop() {
    if (emergencyBusy) return;
    if (activeDialog != null) activeDialog.getWindow().setWindowAnimations(0);
    dismissSheet();
    connectionGeneration++;
    seen = 0;
    emergencyBusy = true;
    emergencyShutdownObserved = false;
    final PrinterClient target = client;
    urgentMessage = "Sending emergency stop…";
    updateViews();
    urgent.execute(() -> {
      try {
        target.request("POST", "/printer/emergency_stop", null);
        ui.post(() -> {
          urgentMessage = "Emergency stop sent · printer shutdown";
          updateViews();
        });
      } catch (Exception e) {
        ui.post(() -> {
          urgentMessage = "Stop could not reach printer · use its power switch";
          updateViews();
        });
      } finally {
        ui.post(() -> {
          emergencyBusy = false;
          lastPoll = 0;
        });
      }
    });
  }

  void recover(boolean firmware) {
    confirm(
        firmware ? "Restart printer firmware?" : "Restart Klipper?",
        firmware
            ? "Clears a shutdown latch and restarts the printer controllers. Do not resume an"
                + " interrupted print."
            : "Reloads Klipper. The printer must not be printing.",
        firmware ? "Firmware restart" : "Restart Klipper",
        () -> {
          if (emergencyBusy) return;
          emergencyBusy = true;
          PrinterClient target = client;
          urgent.execute(() -> {
            try {
              JSONObject info = target.request("GET", "/server/info", null).getJSONObject("result");
              if (info.optString("klippy_state").equals("ready")) {
                JSONObject check = target.status().getJSONObject("print_stats");
                if (Arrays.asList("printing", "paused").contains(check.optString("state")))
                  throw new Exception("Finish or cancel the print first");
              }
              target.request(
                  "POST", firmware ? "/printer/firmware_restart" : "/printer/restart", null);
              ui.post(() -> {
                urgentMessage = "";
                emergencyShutdownObserved = false;
                calibrationRequested = false;
                tell("Restart requested", PanelUi.ACCENT);
              });
            } catch (Exception e) {
              ui.post(() -> tell(message(e), PanelUi.DANGER));
            } finally {
              ui.post(() -> {
                emergencyBusy = false;
                seen = 0;
                lastPoll = 0;
              });
            }
          });
        });
  }

  void pauseResume() {
    pauseResume(null);
  }

  void pauseResume(Runnable success) {
    boolean resume = jobState().equals("paused");
    String filename = obj("print_stats").optString("filename");
    Runnable send =
        () ->
            runAction(
                resume ? "Resuming print" : "Pausing print",
                Policy.READY,
                (s, d) -> {
                  String now = s.getJSONObject("print_stats").optString("state");
                  if (!now.equals(resume ? "paused" : "printing")
                      || !filename.equals(s.getJSONObject("print_stats").optString("filename")))
                    throw new Exception("Print state changed; refresh before trying again");
                  d.request(
                      "POST", resume ? "/printer/print/resume" : "/printer/print/pause", null);
                },
                success);
    if (resume)
      confirm("Resume this print?", "Check that the toolhead and print are clear.", "Resume", send);
    else send.run();
  }

  void cancelPrint() {
    String filename = obj("print_stats").optString("filename");
    confirm(
        "Cancel this print?",
        friendly(filename) + " will stop printing.",
        "Cancel print",
        () ->
            runAction(
                "Cancelling print",
                Policy.READY,
                (s, d) -> {
                  JSONObject print = s.getJSONObject("print_stats");
                  if (!Arrays.asList("printing", "paused").contains(print.optString("state"))
                      || !filename.equals(print.optString("filename")))
                    throw new Exception(
                        "Print changed. Check the current plate before cancelling.");
                  d.request("POST", "/printer/print/cancel", null);
                },
                () -> show("Home")));
  }

  void openPrepare(String tab) {
    if (filamentOperation && !tab.equals("Filament")) filamentCancelled = true;
    if (tab.equals("Filament")
        && jobState().equals("paused")
        && !Objects.equals(filamentForJob, obj("print_stats").optString("filename"))) {
      filamentForJob = obj("print_stats").optString("filename");
      double target = finite(obj("extruder"), "target");
      if (Double.isFinite(target) && target > 0) rememberFilamentTemperature((int) Math.round(target));
    }
    boolean changed = !page.equals("Prepare") || !prepareTab.equals(tab);
    if (changed) show("Prepare", true, tab); else updateViews();
  }

  void prepare() {
    if (prepareTab.equals("Bed setup")) {
      bedPage(workspace);
      return;
    }
    if (prepareTab.equals("Move")) {
      movePage(workspace);
      return;
    }
    filamentPage(workspace);
  }

  void prepareSpace(LinearLayout card) {
    p.gap(card, 12);
  }

  void prepareHeading(LinearLayout card, String title) {
    add(card, p.heading(title), 26);
    p.gap(card, 6);
  }

  Button prepareButton(String title, String icon, int style, Runnable click) {
    return button(title, icon, style, click);
  }

  void prepareButtons(LinearLayout parent, Button... controls) {
    rowButtons(parent, controls);
  }

  void preparePriority(Button control, BooleanSupplier primary) {
    bindings.add(() -> {
      boolean active = primary.getAsBoolean();
      if (Boolean.valueOf(active).equals(control.getTag())) return;
      control.setTag(active);
      int ink = active ? PanelUi.BG : PanelUi.TEXT;
      control.setTextColor(p.ink(ink));
      control.setBackground(p.buttonBackground(active ? 1 : 0));
      for (android.graphics.drawable.Drawable drawable : control.getCompoundDrawables())
        if (drawable instanceof PanelUi.Icon) ((PanelUi.Icon) drawable).setInk(ink);
    });
  }

  boolean homed(String axes) {
    String h = obj("toolhead").optString("homed_axes");
    for (char axis : axes.toCharArray()) if (h.indexOf(axis) < 0) return false;
    return true;
  }

  String position() {
    JSONArray a = obj("toolhead").optJSONArray("position");
    if (!fresh() || a == null) return "Position unavailable";
    return "X "
        + value(a.optDouble(0, Double.NaN), 1)
        + "   Y "
        + value(a.optDouble(1, Double.NaN), 1)
        + "   Z "
        + value(a.optDouble(2, Double.NaN), 2);
  }

  Button filamentShortcut() {
    return button("Filament", "filament", 0, () -> openPrepare("Filament"));
  }

  void movePage(LinearLayout body) {
    manualControls(body);
    Button motors = button("Release motors", null, 0,
        () -> confirm("Release the motors?", "The bed may move when its motor is released.",
            "Release motors", () -> gcode("Releasing motors", "M84", Policy.IDLE, null)));
    gate(motors, () -> idle() && !manual());
    Button fan = button("Part fan", null, 0, this::fanSheet);
    gate(fan, () -> ready() && !manual());
    LinearLayout actions = actionRow;
    Button level = button("Level", "calibrate", 0, this::refreshHeightmap);
    gate(level, () -> idle() && !manual() && capable("CALIBRATE_COMPENSATED_BED_MESH"));
    actions.addView(level);
    actions.addView(motors);
    actions.addView(fan);
  }

  boolean manualMotionAllowed() {
    return ready() && !manual() && !jobState().equals("printing");
  }

  void manualControls(LinearLayout parent) {
    LinearLayout motion = p.grid(3, 2, 2), xy = p.col(), z = p.col();
    motion.addView(xy);
    motion.addView(z);
    parent.addView(motion, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout positions = p.grid(1, 1);
    positions.addView(axisPosition("X"));
    positions.addView(axisPosition("Y"));
    add(xy, positions, 52);
    add(z, axisPosition("Z"), 52);
    p.gap(xy, GUTTER);
    p.gap(z, GUTTER);
    Button north = p.quietButton("Y +", "up", () -> jog("Y", xyStep));
    Button east = p.quietButton("X +", "right", () -> jog("X", xyStep));
    Button south = p.quietButton("Y \u2212", "down", () -> jog("Y", -xyStep));
    Button west = p.quietButton("X \u2212", "left", () -> jog("X", -xyStep));
    for (Button jog : new Button[] {north, east, south, west}) {
      gate(jog, this::manualMotionAllowed);
      jog.setContentDescription(jog.getText());
      PanelUi.Icon icon = (PanelUi.Icon) jog.getCompoundDrawables()[0];
      icon.setBounds(0, 0, p.dp(18), p.dp(18));
      jog.setCompoundDrawables(jog == west ? icon : null, jog == north ? icon : null,
          jog == east ? icon : null, jog == south ? icon : null);
      jog.setCompoundDrawablePadding(p.dp(4));
    }
    Button home = p.quietButton("XYZ", "home", this::homeAxes);
    home.setContentDescription("Home axes");
    PanelUi.Icon homeIcon = (PanelUi.Icon) home.getCompoundDrawables()[0];
    homeIcon.setBounds(0, 0, p.dp(18), p.dp(18));
    home.setCompoundDrawables(null, homeIcon, null, null);
    home.setCompoundDrawablePadding(p.dp(2));
    home.setTextColor(PanelUi.ACCENT);
    homeIcon.setInk(PanelUi.ACCENT);
    gate(home, () -> idle() && !manual());
    xy.addView(p.motionPad(north, east, south, west, home), new LinearLayout.LayoutParams(-1, 0, 1));
    Button up = button("Z +", "up", 0, () -> jog("Z", zStep));
    Button down = button("Z −", "down", 0, () -> jog("Z", -zStep));
    addJogPair(z, up, down);
    motionSettings(xy, "XY");
    motionSettings(z, "Z");
    LinearLayout filament = p.col();
    add(filament, filamentShortcut(), 52);
    p.gap(filament, GUTTER);
    filament.addView(manualFeed(), new LinearLayout.LayoutParams(-1, 0, 1));
    motion.addView(filament);
  }

  void addJogPair(LinearLayout column, Button up, Button down) {
    for (Button b : new Button[] {up, down}) {
      if (b == down) p.gap(column, GUTTER);
      gate(b, this::manualMotionAllowed);
      android.graphics.drawable.Drawable arrow = b.getCompoundDrawables()[0];
      arrow.setBounds(0, 0, p.dp(30), p.dp(30));
      b.setCompoundDrawables(null, arrow, null, null);
      b.setMaxLines(1);
      b.setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      p.pad(b, 3, 2);
      column.addView(b, new LinearLayout.LayoutParams(-1, 0, 1));
    }
  }

  void motionSettings(LinearLayout column, String axis) {
    p.gap(column, GUTTER);
    LinearLayout row = p.row();
    Button step = motionDistanceButton(axis), speed = motionSpeedButton(axis);
    step.setBackground(p.pairedSetting(true));
    speed.setBackground(p.pairedSetting(false));
    row.addView(step, new LinearLayout.LayoutParams(0, -1, 1));
    p.gap(row, 2);
    row.addView(speed, new LinearLayout.LayoutParams(0, -1, 1));
    add(column, row, 52);
  }

  LinearLayout manualFeed() {
    LinearLayout feed = p.col();
    feed.setTag("manual-feed");
    feed.setBackgroundColor(PanelUi.BG);
    Button retract = button("", "unload", 0, () -> feed(-extrudeStep));
    Button advance = button("", "load", 0, () -> feed(extrudeStep));
    bindText(advance, () -> "Feed " + trimNumber(extrudeStep) + " mm");
    bindText(retract, () -> "Retract " + trimNumber(extrudeStep) + " mm");
    addJogPair(feed, retract, advance);
    motionSettings(feed, "E");
    return feed;
  }

  Button motionSetting(Runnable edit) {
    Button setting = button("", null, PanelUi.SETTING, edit);
    p.pad(setting, 2, 2);
    setting.setTextSize(14);
    setting.setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    setting.setMaxLines(1);
    return setting;
  }

  Button motionDistanceButton(String axis) {
    boolean e = axis.equals("E"), z = axis.equals("Z");
    Button distance = motionSetting(() -> amountSheet(
        e ? "Extrusion distance" : axis + " move distance", e ? extrudeStep : z ? zStep : xyStep,
        e ? .1 : .001, e ? extrusionLimit(status) : 120, e ? 50 : z ? 10 : 120, z ? .01 : .1,
        "mm", e ? new double[] {1, 2, 5, 7.5, 10, 25, 50}
            : z ? new double[] {.01, .05, .1, .5, 1, 5, 10}
                : new double[] {.1, .5, 1, 5, 10, 25, 50},
        AmountType.SETTING, v -> {
          if (e) extrudeStep = v; else if (z) zStep = v; else xyStep = v;
          dismissSheet();
          updateViews();
        }));
    distance.setContentDescription(e ? "Extrusion distance" : axis + " move distance");
    bindText(distance, () -> trimNumber(e ? extrudeStep : z ? zStep : xyStep) + " mm");
    return distance;
  }

  double motionSpeed(String axis) {
    return axis.equals("XY") ? xySpeed : axis.equals("Z") ? zSpeed : extrudeSpeed;
  }

  double motionSpeedLimit(JSONObject current, String axis) {
    JSONObject config = current.optJSONObject("configfile");
    JSONObject settings = config == null ? null : config.optJSONObject("settings");
    JSONObject section = settings == null ? null : settings.optJSONObject(axis.equals("E") ? "extruder" : "printer");
    String key = axis.equals("E") ? "max_extrude_only_velocity" : axis.equals("Z") ? "max_z_velocity" : "max_velocity";
    double fallback = axis.equals("E") ? 5 : axis.equals("Z") ? 15 : 300;
    double limit = section == null ? fallback : section.optDouble(key, fallback);
    return Double.isFinite(limit) && limit > 0 ? limit : fallback;
  }

  Button motionSpeedButton(String axis) {
    Button speed = motionSetting(() -> motionSpeedSheet(axis));
    speed.setContentDescription(axis + " movement speed");
    bindText(speed, () -> trimNumber(motionSpeed(axis)) + " mm/s");
    return speed;
  }

  void motionSpeedSheet(String axis) {
    boolean xy = axis.equals("XY"), z = axis.equals("Z");
    double max = motionSpeedLimit(status, axis);
    amountSheet(axis + " speed", motionSpeed(axis), .1, max, max, xy ? 1 : .1, "mm/s",
        xy ? new double[] {5, 10, 20, 30, 50, 75, 100}
            : z ? new double[] {.5, 1, 2, 3, 5, 10, 15}
                : new double[] {.5, 1, 2, 3, 4, 5, 10},
        AmountType.SETTING, v -> {
          if (xy) xySpeed = v; else if (z) zSpeed = v; else extrudeSpeed = v;
          dismissSheet();
          updateViews();
        });
  }

  void printSpeedSheet() {
    numberSheet("Speed (%)", tuneValue(status, "speed_factor"), 50, 150,
        v -> runAction("Setting print speed", Policy.READY,
            (s, d) -> d.gcode("M220 S" + Math.round(v)), this::dismissSheet), this::dismissSheet);
  }

  Button axisPosition(String axis) {
    int index = "XYZ".indexOf(axis);
    Button position = button("", null, PanelUi.SETTING, () -> {
      try {
        JSONObject t = obj("toolhead");
        double max = t.getJSONArray("axis_maximum").getDouble(index);
        amountSheet(axis + " position", t.getJSONArray("position").getDouble(index),
            t.getJSONArray("axis_minimum").getDouble(index), max, max, index == 2 ? .01 : .1, "mm",
            new double[] {0, 20, 40, 60, 80, 100, 120}, AmountType.POSITION,
            v -> moveAxis(axis, v, true));
      } catch (Exception e) { tell("Position or travel limits unavailable", PanelUi.AMBER); }
    });
    position.setTextSize(15);
    position.setCompoundDrawablePadding(p.dp(4));
    p.pad(position, 3, 3);
    position.setGravity(Gravity.CENTER);
    position.setContentDescription("Set " + axis + " position");
    bindText(position, () -> {
      JSONArray pos = obj("toolhead").optJSONArray("position");
      return axis + " " + (fresh() && homed(axis.toLowerCase(Locale.US)) && pos != null ? value(pos.optDouble(index, Double.NaN), axis.equals("Z") ? 2 : 1) : "—");
    });
    gate(position, () -> manualMotionAllowed() && homed(axis.toLowerCase(Locale.US)));
    position.setLetterSpacing(.015f);
    PanelUi.Icon pencil = new PanelUi.Icon(this, "edit", PanelUi.MUTED);
    pencil.setBounds(0, 0, p.dp(13), p.dp(13));
    bindings.add(() -> {
      if (position.isEnabled() != (position.getCompoundDrawables()[2] != null))
        position.setCompoundDrawables(null, null, position.isEnabled() ? pencil : null, null);
    });
    return position;
  }

  void stepSelector(
      LinearLayout parent, double[] values, DoubleSupplier selected, DoubleConsumer choose) {
    LinearLayout row = p.row();
    for (double step : values) {
      String label = trimNumber(step);
      Button b =
          button(
              label,
              null,
              0,
              () -> {
                choose.accept(step);
                updateViews();
              });
      b.setTextSize(12);
      b.setPadding(p.dp(5), 0, p.dp(5), 0);
      SpannableString caption = new SpannableString(label + "\nmm");
      caption.setSpan(
          new android.text.style.AbsoluteSizeSpan(11, true),
          label.length() + 1,
          caption.length(),
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      b.setMaxLines(2);
      b.setText(caption);
      bindings.add(() -> {
        boolean active = Math.abs(selected.getAsDouble() - step) < .00001;
        PanelUi.selection(b, active, p);
      });
      b.setContentDescription("Move step " + label + " mm");
      p.weighted(row, b, 48);
    }
    add(parent, row, 48);
  }

  static String trimNumber(double n) {
    return java.math.BigDecimal.valueOf(n).stripTrailingZeros().toPlainString();
  }

  void homeAxes() {
    confirm(
        "Home all axes?",
        "Clear the printer. The toolhead and bed will move.",
        "Home axes",
        () -> gcode("Homing axes", "G28", Policy.IDLE, null));
  }

  void jog(String axis, double distance) {
    moveAxis(axis, distance, false);
  }

  void moveAxis(String axis, double distance, boolean absolute) {
    final double speed = axis.equals("Z") ? zSpeed : xySpeed;
    runAction(
        "Moving " + axis,
        Policy.FILAMENT,
        (s, d) -> {
          JSONObject t = s.getJSONObject("toolhead");
          if (!t.optString("homed_axes").contains(axis.toLowerCase(Locale.US)))
            throw new Exception("Home " + axis + " first");
          int i = "XYZ".indexOf(axis);
          JSONArray pos = t.getJSONArray("position"),
              min = t.getJSONArray("axis_minimum"),
              max = t.getJSONArray("axis_maximum");
          double target = absolute ? distance : pos.optDouble(i, Double.NaN) + distance;
          if (!Double.isFinite(target) || target < min.getDouble(i) || target > max.getDouble(i))
            throw new Exception("Move is outside " + axis + " travel");
          if (!Double.isFinite(speed) || speed <= 0 || speed > motionSpeedLimit(s, axis.equals("Z") ? "Z" : "XY"))
            throw new Exception("Movement speed is outside the printer limit");
          d.gcode(
              "SAVE_GCODE_STATE NAME=panel_move\nG91\nG0 "
                  + axis
                  + trimNumber(absolute ? target - pos.getDouble(i) : distance)
                  + " F"
                  + trimNumber(speed * 60)
                  + "\nRESTORE_GCODE_STATE NAME=panel_move");
        },
        absolute ? this::dismissSheet : null);
  }

  void filamentPage(LinearLayout body) {
    LinearLayout header = p.row();
    p.pad(header, GUTTER, 0);
    TextView heading = p.heading("Change filament");
    header.addView(heading, new LinearLayout.LayoutParams(0, p.dp(48), 1));
    ((ViewGroup) feedback.getParent()).removeView(feedback);
    feedback.setTextSize(15);
    header.addView(feedback, new LinearLayout.LayoutParams(0, p.dp(48), 1));
    bindings.add(() -> heading.setVisibility(feedback.length() == 0 ? View.VISIBLE : View.GONE));
    header.addView(button("Move", "back", 0, () -> openPrepare("Move")),
        new LinearLayout.LayoutParams(p.dp(104), p.dp(48)));
    add(body, header, 48);
    p.divider(body, GUTTER, 0);
    LinearLayout cols = p.grid(1, 1);
    body.addView(cols, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout automatic = p.col(), manual = p.col();
    cols.addView(automatic);
    cols.addView(manual);
    add(manual, p.label("MANUAL FEED"), 26);
    manual.addView(manualFeed(), new LinearLayout.LayoutParams(-1, 0, 1));
    add(automatic, p.label("MATERIAL"), 26);
    LinearLayout target = p.col();
    target.setGravity(Gravity.CENTER);
    target.setBackground(p.buttonBackground(PanelUi.SETTING));
    target.setOnClickListener(v -> filamentTemperatureSheet());
    target.setFocusable(true);
    target.setContentDescription("Filament temperature");
    TextView selected = p.text("", 17, PanelUi.TEXT);
    selected.setGravity(Gravity.CENTER);
    selected.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    PanelUi.Icon edit = new PanelUi.Icon(this, "edit", PanelUi.MUTED);
    edit.setBounds(0, 0, p.dp(16), p.dp(16));
    selected.setCompoundDrawables(null, null, edit, null);
    selected.setCompoundDrawablePadding(p.dp(6));
    bindText(selected, () -> "Nozzle target  " + filamentTemperature + "°");
    target.addView(selected, new LinearLayout.LayoutParams(-2, p.dp(32)));
    bindings.add(() -> {
      boolean enabled = ready() && !manual() && !jobState().equals("printing") && !commandBusy;
      target.setEnabled(enabled);
      target.setAlpha(enabled ? 1f : .55f);
    });
    add(automatic, target, 48);
    p.gap(automatic, GUTTER);
    Button load = prepareButton("Load filament", "load", 1, () -> filamentMacro(true)),
        unload = prepareButton("Unload filament", "unload", 0, () -> filamentMacro(false));
    preparePriority(load, () -> !jobState().equals("paused"));
    gate(load, () -> !filamentOperation && ready() && !manual() && !jobState().equals("printing") && capable("LOAD_FILAMENT"));
    gate(unload, () -> !filamentOperation && ready() && !manual() && !jobState().equals("printing") && capable("UNLOAD_FILAMENT"));
    actionRow.addView(load);
    actionRow.addView(unload);
    TextView automaticHint = p.text("", 13, PanelUi.MUTED);
    automaticHint.setGravity(Gravity.CENTER);
    p.pad(automaticHint, GUTTER, 0);
    automaticHint.setMaxLines(2);
    bindText(automaticHint, () -> filamentReady() ? "Ready to load or unload"
        : "Heats before loading or unloading.");
    FrameLayout context = new FrameLayout(this);
    target.addView(automaticHint);
    add(automatic, context, 48);
    View space = new View(this);
    add(automatic, space, GUTTER);
    for (int preset : new int[] {200, 240}) {
      if (preset == 240) p.gap(automatic, GUTTER);
      Button b = button(preset == 200 ? "PLA 200°" : "ABS 240°", "filament", 0,
          () -> { rememberFilamentTemperature(preset); updateViews(); });
      bindings.add(() -> {
        PanelUi.selection(b, filamentTemperature == preset, p);
        b.setEnabled(!commandBusy);
      });
      automatic.addView(b, new LinearLayout.LayoutParams(-1, 0, 1));
    }
    Button cancel = button("Cancel heating", null, 0, () -> {
      filamentCancelled = true;
      actionLabel = "Cancelling filament operation";
      updateViews();
    });
    bindings.add(() -> {
      boolean waiting = filamentOperation && filamentWaiting;
      cancel.setVisibility(waiting ? View.VISIBLE : View.GONE);
      cancel.setEnabled(waiting && !filamentCancelled);
    });
    context.addView(cancel);
    Button resume = prepareButton("Resume print", "play", 1, () -> pauseResume(() -> show("Home")));
    bindings.add(() -> resume.setVisibility(jobState().equals("paused") && !filamentOperation
        ? View.VISIBLE : View.GONE));
    gate(resume, () -> ready() && jobState().equals("paused"));
    context.addView(resume);
    bindings.add(() -> {
      boolean showAction = cancel.getVisibility() == View.VISIBLE || resume.getVisibility() == View.VISIBLE;
      context.setVisibility(showAction ? View.VISIBLE : View.GONE);
      space.setVisibility(showAction ? View.VISIBLE : View.GONE);
      automaticHint.setVisibility(showAction ? View.GONE : View.VISIBLE);
      int height = p.dp(showAction ? 48 : 104);
      if (target.getLayoutParams().height != height) {
        target.getLayoutParams().height = height;
        target.requestLayout();
      }
    });

    Button warm = prepareButton("Heat nozzle", "heat", 0,
        () -> setTemperature("extruder", filamentTemperature, null));
    bindings.add(() -> warm.setText(filamentReady()
        ? finite(obj("extruder"), "target") == filamentTemperature ? "At temperature" : "Keep at " + filamentTemperature + "°"
        : filamentHeating() ? "Heating…" : "Heat to " + filamentTemperature + "°"));
    gate(warm, () -> ready() && !jobState().equals("printing") && !manual()
        && (!filamentReady() || finite(obj("extruder"), "target") != filamentTemperature)
        && !filamentHeating());
    p.pad(warm, 4, 4);
    actionRow.addView(warm);
  }

  void filamentTemperatureSheet() {
    double max = heaterMax(status, "extruder");
    amountSheet("Filament temperature", filamentTemperature, minimumExtrudeTemperature(status),
        max, max, 1, "°C", new double[] {170, 190, 200, 210, 220, 230, 240}, AmountType.SETTING,
        v -> { rememberFilamentTemperature((int) Math.round(v)); dismissSheet(); updateViews(); });
  }

  void rememberFilamentTemperature(int target) {
    filamentTemperature = target;
    getSharedPreferences("panel", 0).edit().putInt("filament_temperature", target).apply();
  }

  boolean filamentHeating() {
    return ready()
        && !filamentReady()
        && !jobState().equals("printing")
        && finite(obj("extruder"), "temperature") < filamentTemperature - 5
        && finite(obj("extruder"), "target") >= filamentTemperature;
  }

  boolean filamentReady() {
    return ready()
        && !jobState().equals("printing")
        && !manual()
        && obj("extruder").optBoolean("can_extrude")
        && finite(obj("extruder"), "temperature") >= filamentTemperature - 5;
  }

  void filamentMacro(boolean load) {
    if (commandBusy || !ready()) { tell("Wait for the printer to be ready", PanelUi.AMBER); return; }
    final int target = filamentTemperature;
    final long generation = connectionGeneration;
    filamentOperation = true;
    filamentWaiting = true;
    filamentCancelled = false;
    String macro = load ? "LOAD_FILAMENT" : "UNLOAD_FILAMENT";
    runAction(
        load ? "Loading filament" : "Unloading filament",
        Policy.FILAMENT,
        (s, d) -> {
          JSONArray list = s.optJSONArray("_commands");
          boolean supported = false;
          if (list != null)
            for (int i = 0; i < list.length(); i++)
              if (macro.equals(list.optString(i))) supported = true;
          if (!supported) throw new Exception("This printer does not expose " + macro);
          double previous = finite(s.getJSONObject("extruder"), "target");
          if (target < minimumExtrudeTemperature(s) || !Double.isFinite(heaterMax(s, "extruder"))
              || target > heaterMax(s, "extruder") || !Double.isFinite(previous))
            throw new Exception("Select a valid filament temperature first");
          String job = s.getJSONObject("print_stats").optString("filename");
          boolean paused = s.getJSONObject("print_stats").optString("state").equals("paused");
          boolean heated = false, started = false;
          try {
            checkFilamentContext(s, job, paused, generation);
            if (previous != target) {
              heated = true;
              d.gcode("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=" + target);
            }
            long deadline = SystemClock.elapsedRealtime() + 600000;
            while (true) {
              checkFilamentContext(s = d.status(), job, paused, generation);
              JSONObject hot = s.getJSONObject("extruder");
              if (finite(hot, "target") != target)
                throw new Exception("Nozzle target changed; filament operation cancelled");
              if (hot.optBoolean("can_extrude") && finite(hot, "temperature") >= target - 5) break;
              if (SystemClock.elapsedRealtime() > deadline)
                throw new Exception("Nozzle did not reach the selected temperature");
              ui.post(() -> {
                if (generation == connectionGeneration && !destroyed && !filamentCancelled) {
                  actionLabel = "Heating to " + target + "° to " + (load ? "load" : "unload");
                  updateViews();
                }
              });
              Thread.sleep(500);
            }
            checkFilamentContext(s, job, paused, generation);
            filamentWaiting = false;
            ui.post(this::updateViews);
            started = true;
            d.gcode(
              "SAVE_GCODE_STATE NAME=panel_filament\n"
                  + macro
                  + "\nRESTORE_GCODE_STATE NAME=panel_filament");
          } finally {
            // Restore only a heater target owned by an unfinished operation.
            // A new print, another target, or E-stop must never be overwritten.
            if (heated && !started && generation == connectionGeneration) {
              try {
                JSONObject current = d.status();
                validate(current, Policy.FILAMENT);
                JSONObject print = current.getJSONObject("print_stats");
                if (paused == print.optString("state").equals("paused")
                    && job.equals(print.optString("filename"))
                    && finite(current.getJSONObject("extruder"), "target") == target)
                  d.gcode("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=" + trimNumber(previous));
              } catch (Exception e) {
                throw new Exception("Filament stopped; check the nozzle target", e);
              }
            }
          }
        },
        null);
  }

  void checkFilamentContext(JSONObject s, String job, boolean paused, long generation) throws Exception {
    if (filamentCancelled || destroyed || generation != connectionGeneration)
      throw new CancellationException("Filament operation cancelled");
    validate(s, Policy.FILAMENT);
    JSONObject print = s.getJSONObject("print_stats");
    if (paused != print.optString("state").equals("paused") || !job.equals(print.optString("filename")))
      throw new Exception("Print changed; filament operation cancelled");
  }

  double minimumExtrudeTemperature(JSONObject current) {
    JSONObject config = current.optJSONObject("configfile");
    JSONObject settings = config == null ? null : config.optJSONObject("settings");
    JSONObject extruder = settings == null ? null : settings.optJSONObject("extruder");
    double minimum = extruder == null ? 170 : extruder.optDouble("min_extrude_temp", 170);
    return Double.isFinite(minimum) ? minimum : 170;
  }

  double extrusionLimit(JSONObject current) {
    JSONObject config = current.optJSONObject("configfile");
    JSONObject settings = config == null ? null : config.optJSONObject("settings");
    JSONObject extruder = settings == null ? null : settings.optJSONObject("extruder");
    return extruder == null ? 50 : extruder.optDouble("max_extrude_only_distance", 50);
  }

  void feed(double distance) {
    final double speed = extrudeSpeed;
    runAction(
        distance > 0 ? "Feeding filament" : "Retracting filament",
        Policy.FILAMENT,
        (s, d) -> {
          if (!s.getJSONObject("extruder").optBoolean("can_extrude"))
            throw new Exception("Heat the nozzle first");
          double max = extrusionLimit(s);
          if (!Double.isFinite(distance) || !Double.isFinite(max) || distance == 0 || Math.abs(distance) > max)
            throw new Exception("Extrusion distance is outside the printer limit");
          if (!Double.isFinite(speed) || speed <= 0 || speed > motionSpeedLimit(s, "E"))
            throw new Exception("Extrusion speed is outside the printer limit");
          d.gcode(
              "SAVE_GCODE_STATE NAME=panel_extrude\nM83\nG1 E"
                  + trimNumber(distance)
                  + " F" + trimNumber(speed * 60) + "\nRESTORE_GCODE_STATE NAME=panel_extrude");
        },
        null);
  }

  String bedMode = "";

  void bedPage(LinearLayout body) {
    bedMode = manual() ? "paper" : "setup";
    LinearLayout cols = p.grid(4, 3);
    LinearLayout main = p.col(), options = p.col();
    p.pad(main, GUTTER, PanelUi.CARD_INSET);
    p.pad(options, GUTTER, PanelUi.CARD_INSET);
    cols.addView(main);
    cols.addView(options);
    add(body, cols, -1);
    if (manual()) {
      TextView title = p.heading("");
      bindText(
          title,
          () ->
              (obj("y_axis_z_offset").optInt("calibration_point", 0) == 0 ? "Front" : "Rear")
                  + " paper contact");
      add(main, title, 26);
      p.gap(main, 6);
      subtext(
          main,
          "Slide paper under the nozzle. Move closer until it just grips, then accept this point.");
      prepareSpace(main);
      LinearLayout pos = p.row();
      pos.addView(p.label("NOZZLE HEIGHT"), new LinearLayout.LayoutParams(0, -2, 1));
      TextView z = p.text("", 22, PanelUi.TEXT);
      bindText(z, () -> value(finite(obj("manual_probe"), "z_position"), 3) + " mm");
      pos.addView(z);
      add(main, pos, 32);
      p.gap(main, 6);
      Button closer = prepareButton("Closer", null, 0, () -> paperAdjust(-paperStep)),
          further = prepareButton("Further", null, 0, () -> paperAdjust(paperStep));
      gate(closer, this::manual);
      gate(further, this::manual);
      prepareButtons(main, closer, further);
      p.gap(main, 8);
      stepSelector(main, new double[] {.01, .025, .1}, () -> paperStep, v -> paperStep = v);
      prepareHeading(options, "Paper calibration");
      String[] stages = {"Front contact", "Rear contact", "Corrected heightmap"};
      for (int index = 0; index < 3; index++) {
        final int step = index;
        TextView line = p.text("", 13, PanelUi.MUTED);
        line.setPadding(p.dp(8), 0, p.dp(8), 0);
        bindings.add(() -> {
          int point = obj("y_axis_z_offset").optInt("calibration_point", 0);
          boolean selected = step == point;
          line.setText((step < point ? "✓  " : (step + 1) + "  ") + stages[step]);
          if (!Boolean.valueOf(selected).equals(line.getTag())) {
            line.setTag(selected);
            line.setTextColor(selected ? PanelUi.ACCENT : PanelUi.MUTED);
            line.setTypeface(Typeface.create(selected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
          }
        });
        add(options, line, 28);
      }
      prepareSpace(options);
      Button accept = prepareButton("Accept contact", "check", 1, this::acceptPaper);
      gate(accept, this::manual);
      actionRow.addView(accept);
      Button abort =
          prepareButton(
              "Abort calibration",
              null,
              2,
              () ->
                  confirm(
                      "Abort the paper test?",
                      "The new contact measurements will not be saved.",
                      "Abort calibration",
                      () ->
                          gcode(
                              "Aborting calibration",
                              "ABORT",
                              Policy.MANUAL,
                              () -> {
                                calibrationRequested = false;
                                calibrationResult = "Calibration aborted";
                              })));
      gate(abort, this::manual);
      actionRow.addView(abort);
    } else {
      prepareHeading(main, "Front / rear bed calibration");
      subtext(
          main,
          "Clean the nozzle and clear the bed. A mesh comes first, then front and rear paper"
              + " contacts.");
      p.gap(main, 8);
      TextView phase = p.text("", 14, PanelUi.ACCENT);
      bindText(
          phase,
          () ->
              calibrationRequested
                  ? commandBusy && actionLabel.contains("rear")
                      ? "Rebuilding the corrected heightmap…"
                      : "Creating the initial heightmap…"
                  : calibrationResult);
      bindings.add(
          () -> phase.setVisibility(phase.getText().length() == 0 ? View.GONE : View.VISIBLE));
      bindings.add(() -> phase.setTextColor(calibrationResultColor));
      add(main, phase, 40);
      prepareSpace(main);
      Button start =
          prepareButton(
              "Start paper calibration",
              "calibrate",
              1,
              () ->
                  confirm(
                      "Start bed calibration?",
                      "The printer will home and probe a "
                          + probeCount
                          + " × "
                          + probeCount
                          + " mesh before the paper tests. Clear the bed and clean the nozzle.",
                      "Home & calibrate",
                      () -> {
                        calibrationRequested = true;
                        calibrationResult = "";
                        calibrationResultColor = PanelUi.ACCENT;
                        gcode(
                            "Starting bed calibration",
                            "CALIBRATE_BED_TILT PROBE_COUNT=" + probeCount,
                            Policy.IDLE,
                            () -> tell("Bed calibration · follow the paper test", PanelUi.ACCENT));
                      }));
      gate(start, () -> idle() && capable("CALIBRATE_BED_TILT"));
      actionRow.addView(start);
      p.divider(main, 12, 0);
      TextView result =
          p.text("Both contacts save the correction and refresh the heightmap.", 12, PanelUi.MUTED);
      result.setMaxLines(2);
      add(main, result, 34);
      prepareHeading(options, "Mesh detail");
      LinearLayout choices = p.row();
      for (int n : new int[] {5, 9, 13}) {
        Button b =
            button(
                n + " × " + n,
                null,
                0,
                () -> {
                  probeCount = n;
                  updateViews();
                });
        b.setTextSize(12);
        b.setPadding(0, 0, 0, 0);
        bindings.add(() -> {
          PanelUi.selection(b, probeCount == n, p);
        });
        p.weighted(choices, b, 48);
      }
      add(options, choices, 48);
      p.gap(options, 8);
      TextView hint =
          p.text("Refresh the heightmap after adjusting the bed screws.", 12, PanelUi.MUTED);
      hint.setMaxLines(2);
      add(options, hint, 34);
      prepareSpace(options);
      Button mesh =
          prepareButton(
              "Refresh heightmap",
              "refresh",
              0,
              this::refreshHeightmap);
      gate(mesh, () -> idle() && capable("CALIBRATE_COMPENSATED_BED_MESH"));
      actionRow.addView(mesh);
      p.gap(options, 8);
      Button viewMesh = prepareButton("View heightmap", "mesh", 0, this::heightmapSheet);
      gate(viewMesh, this::ready);
      add(options, viewMesh, 48);
    }
  }

  void paperAdjust(double amount) {
    gcode("Adjusting paper contact", "TESTZ Z=" + trimNumber(amount), Policy.MANUAL, null);
  }

  void refreshHeightmap() {
    confirm("Refresh the heightmap?",
        "The printer will home and probe. Existing paper-calibration values are preserved.",
        "Home & probe", () -> gcode("Refreshing heightmap",
            "CALIBRATE_COMPENSATED_BED_MESH PROBE_COUNT=" + probeCount, Policy.IDLE, null));
  }

  void heightmapSheet() {
    LinearLayout body = sheet("Active heightmap");
    JSONArray matrix = obj("bed_mesh").optJSONArray("probed_matrix");
    BedMeshView map = new BedMeshView(this, matrix);
    LinearLayout summary = p.row();
    TextView offsets =
        p.text(
            "Saved correction\nFront "
                + value(finite(obj("y_axis_z_offset"), "front_offset"), 3)
                + " · Rear "
                + value(finite(obj("y_axis_z_offset"), "rear_offset"), 3)
                + " mm",
            12,
            PanelUi.MUTED);
    summary.addView(offsets, new LinearLayout.LayoutParams(0, -1, 1));
    TextView range = p.text(map.summary(), 12, PanelUi.ACCENT);
    range.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
    summary.addView(range, new LinearLayout.LayoutParams(0, -1, 1));
    add(body, summary, 32);
    add(body, map, 170);
  }

  void acceptPaper() {
    boolean rear = obj("y_axis_z_offset").optInt("calibration_point", 0) == 1;
    if (!rear) {
      gcode("Accepting front contact", "ACCEPT", Policy.MANUAL, null);
      return;
    }
    final String[] result = {"Completion not confirmed. Check printer status before retrying."};
    final int[] color = {PanelUi.AMBER};
    runAction(
        "Accepting rear contact",
        Policy.MANUAL,
        (s, d) -> {
          double boundary = Double.NaN;
          try {
            JSONArray before =
                d.request("GET", "/server/gcode_store?count=1000", null)
                    .getJSONObject("result")
                    .getJSONArray("gcode_store");
            boundary = 0;
            for (int i = 0; i < before.length(); i++)
              boundary = Math.max(boundary, before.getJSONObject(i).optDouble("time", 0));
          } catch (Exception ignored) {
          }
          try {
            d.gcode("ACCEPT");
          } catch (Exception ignored) {
            // A timeout may follow a completed physical operation. Never replay it or
            // claim that nothing happened merely because its response was lost.
          }
          if (Double.isNaN(boundary)) return;
          try {
            JSONArray after =
                d.request("GET", "/server/gcode_store?count=1000", null)
                    .getJSONObject("result")
                    .getJSONArray("gcode_store");
            boolean contactsAccepted = false;
            for (int i = 0; i < after.length(); i++) {
              JSONObject entry = after.getJSONObject(i);
              if (entry.optDouble("time", 0) <= boundary) continue;
              String text = entry.optString("message");
              if (text.contains("offsets were not changed")) {
                result[0] =
                    "Correction exceeded the safety limit. Previous offsets kept; repeat the paper"
                        + " test.";
                color[0] = PanelUi.DANGER;
                return;
              }
              if (text.contains("Paper calibration complete: front")) contactsAccepted = true;
              if (text.contains("Front/rear Z calibration complete. The displayed heightmap")) {
                result[0] = "Calibration saved · corrected heightmap rebuilt";
                color[0] = PanelUi.ACCENT;
                return;
              }
            }
            if (contactsAccepted)
              result[0] =
                  "Contacts accepted. Saving and heightmap completion unconfirmed; check printer"
                      + " status.";
          } catch (Exception ignored) {
          }
        },
        () -> {
          calibrationRequested = false;
          calibrationResult = result[0];
          calibrationResultColor = color[0];
          tell(calibrationResult, calibrationResultColor);
        });
  }

  LinearLayout sheet(String title) {
    return sheet(title, 560);
  }

  void positionSheet(Dialog dialog) {
    Window window = dialog.getWindow();
    WindowManager.LayoutParams params = window.getAttributes();
    int gap = p.dp(GUTTER);
    int width = getWindowManager().getCurrentWindowMetrics().getBounds().width()
        - 2 * (sideInset + gap);
    int left = PanelUi.boundary(width, gap, 1, 10);
    int right = PanelUi.boundary(width, gap, 8, 10) - gap;
    int available = right - left;
    params.width = Math.min(p.dp(sheetWidthDp), Math.max(1, available));
    params.height = WindowManager.LayoutParams.WRAP_CONTENT;
    params.gravity = Gravity.TOP | Gravity.RIGHT;
    params.x = sideInset + gap + width - right;
    params.y = screenTopInset + p.dp(GUTTER);
    window.setAttributes(params);
    window.getDecorView().requestLayout();
  }

  LinearLayout sheet(String title, int widthDp) {
    if (activeDialog != null) {
      // Replacing an editor must not leave its previous window fading over it.
      activeDialog.getWindow().setWindowAnimations(0);
      activeDialog.dismiss();
    }
    dialogBindings.clear();
    Dialog d = new Dialog(this);
    // Let the weighted scroll region yield to the actual header, footer and feedback.
    LinearLayout frame = new LinearLayout(this) {
      @Override protected void onMeasure(int width, int height) {
        int cap = Math.max(1, getWindowManager().getCurrentWindowMetrics().getBounds().height()
            - screenTopInset - screenBottomInset - p.dp(2 * GUTTER));
        if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED)
          cap = Math.min(cap, MeasureSpec.getSize(height));
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
      }
    };
    frame.setOrientation(LinearLayout.VERTICAL);
    p.pad(frame, PanelUi.SHEET_INSET, PanelUi.SHEET_INSET);
    LinearLayout header = p.row();
    header.addView(p.heading(title), new LinearLayout.LayoutParams(0, -2, 1));
    Button close = button("Close", null, 0, d::dismiss);
    dialogClose = close;
    header.addView(close, new LinearLayout.LayoutParams(p.dp(72), p.dp(48)));
    frame.addView(header);
    p.gap(frame, 16);
    LinearLayout body = p.col();
    final LinearLayout footer = p.col();
    footer.setVisibility(View.GONE);
    footer.setPadding(0, p.dp(8), 0, 0);
    dialogFooter = footer;
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(false);
    scroll.setVerticalFadingEdgeEnabled(true);
    scroll.setFadingEdgeLength(p.dp(12));
    scroll.addView(body);
    frame.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
    frame.addView(footer);
    dialogFeedback = p.text("", 13, PanelUi.MUTED);
    dialogFeedback.setVisibility(View.GONE);
    dialogFeedback.setMaxLines(2);
    dialogFeedback.setEllipsize(TextUtils.TruncateAt.END);
    dialogNotice = "";
    LinearLayout.LayoutParams feedbackSpace = new LinearLayout.LayoutParams(-1, -2);
    feedbackSpace.topMargin = p.dp(8);
    frame.addView(dialogFeedback, feedbackSpace);
    d.setContentView(frame);
    android.graphics.drawable.GradientDrawable sheet = p.shape(PanelUi.SURFACE, PanelUi.SHEET_RADIUS);
    sheet.setStroke(p.dp(1), PanelUi.EDGE);
    d.getWindow().setBackgroundDrawable(sheet);
    sheetWidthDp = widthDp;
    // Position in the same full-window coordinate system as the main rails.
    d.getWindow().getAttributes().layoutInDisplayCutoutMode =
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
    d.getWindow().getAttributes().setFitInsetsTypes(0);
    positionSheet(d);
    d.getWindow().setWindowAnimations(PanelUi.motionEnabled()
        ? getResources().getIdentifier("PanelSheetMotion", "style", getPackageName()) : 0);
    d.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    d.setCanceledOnTouchOutside(false);
    d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
    d.setOnDismissListener(v -> {
      if (activeDialog == d) {
        activeDialog = null;
        dialogFeedback = null;
        dialogFooter = null;
        dialogBindings.clear();
        sheetFocus(false);
      }
    });
    activeDialog = d;
    d.show();
    sheetFocus(true);
    return body;
  }

  void dismissSheet() {
    if (activeDialog != null) activeDialog.dismiss();
  }

  void information(String title, String message) {
    LinearLayout body = sheet(title);
    TextView text = p.text(message, 14, PanelUi.MUTED);
    body.addView(text);
  }

  void confirm(String title, String detail, String action, Runnable run) {
    if (fastControls()) {
      dismissSheet();
      Toast.makeText(this, detail, Toast.LENGTH_LONG).show();
      run.run();
      return;
    }
    LinearLayout body = sheet(title);
    subtext(body, detail);
    p.gap(body, 18);
    rowButtons(
        body,
        button("Back", null, 0, this::dismissSheet),
        button(
            action,
            null,
            action.startsWith("Cancel") || action.startsWith("Abort") ? 2 : 1,
            () -> {
              dismissSheet();
              run.run();
            }));
  }

  void dialogGate(Button button, BooleanSupplier predicate) {
    dialogBindings.add(() -> button.setEnabled(!commandBusy && predicate.getAsBoolean()));
    button.setEnabled(!commandBusy && predicate.getAsBoolean());
  }

  boolean fastControls() {
    return getSharedPreferences("panel", 0).getBoolean("fast_controls", false);
  }

  double heaterMax(JSONObject current, String heater) {
    JSONObject config = current.optJSONObject("configfile");
    JSONObject settings = config == null ? null : config.optJSONObject("settings");
    JSONObject device = settings == null ? null : settings.optJSONObject(heater);
    return device == null ? Double.NaN : finite(device, "max_temp");
  }

  void temperatureDrag(View control, String heater) {
    control.setOnTouchListener(
        new View.OnTouchListener() {
          float startPosition;
          double start, selected;
          long generation;
          boolean sliding;

          public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
              case MotionEvent.ACTION_DOWN:
                startPosition = event.getRawY();
                double target = finite(obj(heater), "target");
                start = Double.isFinite(target) ? Math.round(target / 5) * 5 : 0;
                selected = start;
                generation = connectionGeneration;
                sliding = false;
                view.setPressed(true);
                return true;
              case MotionEvent.ACTION_MOVE:
                float distance = event.getRawY() - startPosition;
                if (!sliding
                    && Math.abs(distance)
                        > ViewConfiguration.get(MainActivity.this).getScaledTouchSlop()) {
                  sliding = true;
                  draggingHeater = heater;
                  view.getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (sliding) {
                  double max = Math.floor(heaterMax(status, heater) / 5) * 5;
                  double next =
                      Math.max(0, Math.min(max, start + Math.round(distance / p.dp(8)) * 5));
                  if (next != selected)
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                  selected = next;
                  temperaturePreview = next;
                  tell(
                      (heater.equals("extruder") ? "Nozzle" : "Bed")
                          + " → "
                          + value(next, 0)
                          + "° · release to set",
                      PanelUi.ACCENT);
                  updateViews();
                }
                return true;
              case MotionEvent.ACTION_UP:
              case MotionEvent.ACTION_CANCEL:
                view.setPressed(false);
                view.getParent().requestDisallowInterceptTouchEvent(false);
                boolean active = heater.equals(draggingHeater);
                draggingHeater = null;
                boolean commit = event.getActionMasked() == MotionEvent.ACTION_UP;
                if (sliding) {
                  notice = "";
                  if (commit
                      && active
                      && selected != start
                      && generation == connectionGeneration
                      && ready()
                      && !manual()) setTemperature(heater, selected, null);
                  updateViews();
                } else if (commit) view.performClick();
                return true;
              default:
                return true;
            }
          }
        });
  }

  void setTemperature(String heater, double target, Runnable success) {
    Runnable send =
        () ->
            runAction(
                "Setting "
                    + (heater.equals("extruder") ? "nozzle" : "bed")
                    + " to "
                    + value(target, 0)
                    + "°",
                Policy.READY,
                (s, d) -> {
                  double max = heaterMax(s, heater);
                  if (!Double.isFinite(target)
                      || !Double.isFinite(max)
                      || target < 0
                      || target > max)
                    throw new Exception("Target is outside the printer's temperature limits");
                  d.gcode(
                      "SET_HEATER_TEMPERATURE HEATER=" + heater + " TARGET=" + trimNumber(target));
                },
                () -> {
                  if (heater.equals("extruder") && target >= minimumExtrudeTemperature(status))
                    rememberFilamentTemperature((int) Math.round(target));
                  if (success != null) success.run();
                });
    if (target == 0 && activePrint())
      confirm(
          "Turn this heater off?",
          "This changes the heater target during the current print.",
          "Turn heater off",
          send);
    else send.run();
  }

  void temperatureSheet(String heater) {
    boolean nozzle = heater.equals("extruder");
    String title = nozzle ? "Nozzle temperature" : "Bed temperature";
    double max = heaterMax(status, heater);
    if (!ready() || !Double.isFinite(max)) {
      information(title, "Connect to the printer to read its temperature limits.");
      return;
    }
    double target = finite(obj(heater), "target");
    amountSheet(title, Double.isFinite(target) ? target : 0, 0, max, max, 1, "°C",
        nozzle ? new double[] {0, 170, 200, 210, 220, 230, 240}
            : new double[] {0, 50, 60, 70, 80, 90, 100},
        nozzle ? AmountType.NOZZLE : AmountType.BED,
        v -> setTemperature(heater, v, this::dismissSheet));
  }

  enum AmountType { SETTING, POSITION, NOZZLE, BED }

  // Presets may immediately change a local setting. Moving or heating always
  // requires the separate action button, even after dragging the slider.
  void amountSheet(String title, double initial, double min, double max, double sliderLimit,
      double tick, String unit, double[] choices, AmountType type, DoubleConsumer accept) {
    if (!Double.isFinite(min) || !Double.isFinite(max) || max <= min || !Double.isFinite(initial)) {
      information(title, "Printer limits unavailable.");
      return;
    }
    boolean quick = type == AmountType.SETTING, position = type == AmountType.POSITION;
    boolean heater = !quick && !position;
    String suffix = unit.equals("°C") ? "°" : " " + unit;
    LinearLayout body = sheet(title, 520);
    if (quick || position) dialogClose.setText("Cancel");
    double[] draft = {Math.min(max, Math.max(min, initial))};
    double limit = Math.min(max, Math.max(sliderLimit, draft[0]));
    LinearLayout adjust = p.row();
    TextView number = p.text("", 28, PanelUi.ACCENT);
    number.setGravity(Gravity.CENTER);
    number.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    LinearLayout presets = p.row();
    Map<Button, Double> values = new LinkedHashMap<>();
    SeekBar slider = new SeekBar(this);
    slider.setContentDescription(title + " slider");
    slider.setProgressTintList(android.content.res.ColorStateList.valueOf(PanelUi.ACCENT));
    android.graphics.drawable.GradientDrawable thumb = p.shape(PanelUi.ACCENT, 12);
    thumb.setSize(p.dp(22), p.dp(22));
    slider.setThumb(thumb);
    slider.setThumbOffset(p.dp(11));
    slider.setSplitTrack(false);
    slider.setMinHeight(p.dp(5));
    slider.setMaxHeight(p.dp(5));
    int firstTick = (int) Math.floor(min / tick);
    slider.setMax((int) Math.ceil(limit / tick) - firstTick);
    Button apply = button("", "check", 1, () -> accept.accept(draft[0]));
    dialogGate(apply, () -> quick || (position ? manualMotionAllowed() : ready() && !manual()));
    String delta = trimNumber(tick) + (unit.equals("°C") ? "°" : "");
    Button minus = p.button("−" + delta, null, 0);
    Button plus = p.button("+" + delta, null, 0);
    DoubleConsumer select = v -> {
      double n = Math.max(min, Math.min(limit, Math.round(v * 10000) / 10000d));
      minus.setEnabled(n > min);
      plus.setEnabled(n < limit);
      draft[0] = n;
      String label = trimNumber(n) + suffix;
      number.setText(label);
      apply.setText(quick ? "Apply " + label : position ? "Move to " + label : "Set " + label);
      int progress = n == min ? 0 : n == limit ? slider.getMax() : (int) Math.round(n / tick) - firstTick;
      slider.setProgress(progress);
      slider.setStateDescription(label);
      values.forEach((b, preset) -> PanelUi.selection(b, n == preset, p));
    };
    minus.setOnClickListener(v -> select.accept(draft[0] - tick));
    plus.setOnClickListener(v -> select.accept(draft[0] + tick));
    adjust.addView(minus, new LinearLayout.LayoutParams(p.dp(80), -1));
    adjust.addView(number, new LinearLayout.LayoutParams(0, -1, 1));
    adjust.addView(plus, new LinearLayout.LayoutParams(p.dp(80), -1));
    add(body, adjust, 52);
    slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onStartTrackingTouch(SeekBar bar) {}
      public void onStopTrackingTouch(SeekBar bar) {}
      public void onProgressChanged(SeekBar bar, int progress, boolean user) {
        if (user) select.accept(progress == 0 ? min : progress == bar.getMax() ? limit
            : (firstTick + progress) * tick);
      }
    });
    add(body, slider, 48);
    for (double n : choices) {
      if (n < min || n > max) continue;
      String label = heater && n == 0 ? "Off" : trimNumber(n) + (unit.equals("°C") ? "°" : "");
      Button b = button(label, null, 0, () -> {
        if (quick) accept.accept(n); else select.accept(n);
      });
      values.put(b, n);
      if (!heater) b.setContentDescription("Use " + trimNumber(n) + " " + unit);
      p.pad(b, 1, 2);
      p.weighted(presets, b, 52);
    }
    if (presets.getChildCount() > 0) add(body, presets, 52);
    if (heater) {
      TextView current = p.text("", 14, PanelUi.MUTED);
      current.setGravity(Gravity.CENTER);
      add(body, current, 32);
      String key = type == AmountType.NOZZLE ? "extruder" : "heater_bed";
      dialogBindings.add(() -> current.setText("Current " + temperature(key) + "  ·  Max " + (int) max + "°"));
    }
    String customTitle = heater ? (type == AmountType.NOZZLE ? "Nozzle" : "Bed") + " target (°C)"
        : title + " (" + unit + ")";
    Button custom = button(heater ? "Custom target" : "Custom", "edit", 0,
        () -> numberSheet(customTitle, draft[0], min, max, accept,
            () -> amountSheet(title, draft[0], min, max, sliderLimit, tick, unit, choices, type, accept)));
    dialogFooter.setVisibility(View.VISIBLE);
    rowButtons(dialogFooter, custom, apply);
    select.accept(draft[0]);
    updateViews();
  }

  void numberSheet(
      String title, double initial, double min, double max, DoubleConsumer accept, Runnable back) {
    hideKeyboard();
    LinearLayout body = sheet(title, 480);
    dialogClose.setText("Cancel");
    dialogClose.setOnClickListener(v -> back.run());
    activeDialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    activeDialog
        .getWindow()
        .setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
    ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
        .hideSoftInputFromWindow(activeDialog.getWindow().getDecorView().getWindowToken(), 0);
    activeDialog.setOnCancelListener(v -> back.run());
    LinearLayout columns = p.row(), entry = p.col(), keypad = p.col();
    LinearLayout.LayoutParams entrySize = new LinearLayout.LayoutParams(0, -2, 1);
    entrySize.rightMargin = p.dp(16);
    columns.addView(entry, entrySize);
    columns.addView(keypad, new LinearLayout.LayoutParams(p.dp(204), -2));
    EditText input = new EditText(this);
    input.setTextColor(PanelUi.TEXT);
    input.setTextSize(24);
    input.setSingleLine(true);
    input.setInputType(
        android.text.InputType.TYPE_CLASS_NUMBER
            | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            | (min < 0 ? android.text.InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
    input.setShowSoftInputOnFocus(false);
    input.setText(trimNumber(Double.isFinite(initial) ? initial : 0));
    input.selectAll();
    input.setContentDescription(title);
    input.setBackground(p.outline(PanelUi.RAISED));
    p.pad(input, 12, 8);
    add(entry, input, 48);
    p.gap(entry, 4);
    TextView range = p.text(trimNumber(min) + " – " + trimNumber(max), 12, PanelUi.MUTED);
    add(entry, range, 24);
    p.gap(entry, 8);
    add(entry, button("Clear", null, 0, () -> input.setText("")), 48);
    p.gap(entry, 8);
    Runnable apply =
        () -> {
          try {
            double v = Double.parseDouble(input.getText().toString());
            if (!Double.isFinite(v) || v < min || v > max) throw new IllegalArgumentException();
            accept.accept(v);
          } catch (Exception e) {
            range.setText("Use " + trimNumber(min) + " – " + trimNumber(max));
            range.setTextColor(PanelUi.DANGER);
          }
        };
    add(entry, button("Apply", "check", 1, apply), 48);
    if (min < 0) {
      p.gap(entry, 4);
      add(
          entry,
          button(
              "±",
              null,
              0,
              () -> {
                String value = input.getText().toString();
                input.setText(value.startsWith("-") ? value.substring(1) : "-" + value);
                input.setSelection(input.length());
              }),
          48);
    }
    for (String[] keys :
        new String[][] {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {".", "0", "⌫"}}) {
      LinearLayout row = p.row();
      for (String key : keys) {
        Button digit =
            button(
                key,
                null,
                0,
                () -> {
                  input.setError(null);
                  int a = Math.max(0, input.getSelectionStart()),
                      b = Math.max(0, input.getSelectionEnd());
                  if (key.equals("⌫")) {
                    if (a == b && a > 0) a--;
                    int start = Math.min(a, b);
                    input.getText().delete(start, Math.max(a, b));
                    input.setSelection(start);
                  } else {
                    int start = Math.min(a, b);
                    input.getText().replace(start, Math.max(a, b), key);
                    input.setSelection(start + key.length());
                  }
                });
        digit.setContentDescription(
            key.equals("⌫") ? "Delete digit" : key.equals(".") ? "Decimal point" : "Digit " + key);
        p.weighted(row, digit, 48);
      }
      add(keypad, row, 48);
      if (!keys[0].equals(".")) p.gap(keypad, 4);
    }
    body.addView(columns);
    textInput(input, android.view.inputmethod.EditorInfo.IME_ACTION_DONE, apply);
    input.requestFocus();
    input.selectAll();
  }

  void preheatSheet() {
    LinearLayout body = sheet("Temperature presets");
    subtext(body, "Sets nozzle and bed together. Individual targets are on Home.");
    p.gap(body, 14);
    Button pla = button("Heat PLA · 200° / 60°", "heat", 0, () -> preheat(200, 60)),
        abs = button("Heat ABS · 240° / 100°", "heat", 0, () -> preheat(240, 100));
    dialogGate(pla, () -> idle() && !manual());
    dialogGate(abs, () -> idle() && !manual());
    rowButtons(body, pla, abs);
    p.gap(body, 14);
    Button cool =
        button(
            "Turn heaters off",
            null,
            0,
            () ->
                gcode("Turning heaters off", "TURN_OFF_HEATERS", Policy.IDLE, this::dismissSheet));
    dialogGate(cool, this::idle);
    add(body, cool, 48);
    if (activePrint())
      subtext(
          body,
          "Presets and cooldown are locked during printing. Edit an individual target instead.");
  }

  void preheat(int nozzle, int bed) {
    runAction(
        "Preheating printer",
        Policy.IDLE,
        (s, d) -> {
          if (nozzle > heaterMax(s, "extruder") || bed > heaterMax(s, "heater_bed"))
            throw new Exception("Preset exceeds printer limits");
          d.gcode(
              "SET_HEATER_TEMPERATURE HEATER=extruder TARGET="
                  + nozzle
                  + "\nSET_HEATER_TEMPERATURE HEATER=heater_bed TARGET="
                  + bed);
        },
        () -> {
          if (nozzle >= minimumExtrudeTemperature(status)) rememberFilamentTemperature(nozzle);
          dismissSheet();
        });
  }

  void adjustZ(double amount) {
    runAction(
        "Adjusting Z",
        Policy.READY,
        (s, d) -> {
          String state = s.getJSONObject("print_stats").optString("state");
          if (!Arrays.asList("printing", "paused").contains(state))
            throw new Exception("Live Z adjustment is only available during a print");
          if (!s.getJSONObject("toolhead").optString("homed_axes").contains("xyz"))
            throw new Exception("Home all axes first");
          d.gcode("SET_GCODE_OFFSET Z_ADJUST=" + trimNumber(amount) + " MOVE=1");
        },
        null);
  }

  void tuningSheet() {
    LinearLayout body = sheet("Tune this print", 420);
    liveZControls(body);
    tuneRow(body, "Speed", "speed_factor", 10, 50, 150, "M220 S");
    tuneRow(body, "Flow", "extrude_factor", 5, 50, 150, "M221 S");
    tuneRow(body, "Part fan", "fan", 10, 0, 100, "M106 S");
    updateViews();
  }

  double tuneValue(JSONObject s, String field) {
    JSONObject o = s.optJSONObject(field.equals("fan") ? "fan" : "gcode_move");
    return o == null ? Double.NaN : finite(o, field.equals("fan") ? "speed" : field) * 100;
  }

  void tuneRow(
      LinearLayout body, String title, String field, int step, int min, int max, String prefix) {
    tuneRow(body, title, field, step, min, max, prefix, this::tuningSheet);
  }

  void tuneRow(
      LinearLayout body,
      String title,
      String field,
      int step,
      int min,
      int max,
      String prefix,
      Runnable reopen) {
    LinearLayout row = p.row();
    row.addView(p.text(title, 15, PanelUi.TEXT), new LinearLayout.LayoutParams(0, p.dp(48), 1));
    Button minus = button("−" + step, null, 0, () -> adjustTune(field, -step, min, max, prefix)),
        plus = button("+" + step, null, 0, () -> adjustTune(field, step, min, max, prefix));
    p.pad(minus, 4, 8);
    p.pad(plus, 4, 8);
    int buttonWidth = 56;
    LinearLayout controls = p.row();
    controls.addView(minus, new LinearLayout.LayoutParams(p.dp(buttonWidth), p.dp(48)));
    Button number =
        p.parameterButton(
            "",
            "edit",
            () ->
                numberSheet(
                    title + " (%)",
                    tuneValue(status, field),
                    min,
                    max,
                    v ->
                        runAction(
                            "Setting " + title.toLowerCase(Locale.US),
                            Policy.READY,
                            (s, d) ->
                                d.gcode(prefix + Math.round(field.equals("fan") ? v * 2.55 : v)),
                            reopen),
                    reopen));
    number.setTextSize(15);
    number.setCompoundDrawablePadding(p.dp(3));
    p.pad(number, 2, 4);
    number.setGravity(Gravity.CENTER);
    controls.addView(number, new LinearLayout.LayoutParams(p.dp(72), p.dp(48)));
    controls.addView(plus, new LinearLayout.LayoutParams(p.dp(buttonWidth), p.dp(48)));
    row.addView(controls);
    Runnable refresh =
        () -> {
          String current = fresh() ? value(tuneValue(status, field), 0) + "%" : "—";
          number.setText(current);
          number.setContentDescription(title + " " + current);
        };
    dialogBindings.add(refresh);
    refresh.run();
    minus.setContentDescription(
        "Decrease " + title.toLowerCase(Locale.US) + " by " + step + " percent");
    plus.setContentDescription(
        "Increase " + title.toLowerCase(Locale.US) + " by " + step + " percent");
    BooleanSupplier canDecrease =
        () ->
            ready() && Double.isFinite(tuneValue(status, field)) && tuneValue(status, field) > min;
    BooleanSupplier canIncrease =
        () ->
            ready() && Double.isFinite(tuneValue(status, field)) && tuneValue(status, field) < max;
    dialogGate(number, this::ready);
    dialogGate(minus, canDecrease);
    dialogGate(plus, canIncrease);
    body.addView(row);
    p.gap(body, 6);
  }

  void adjustTune(String field, int step, int min, int max, String prefix) {
    runAction(
        "Adjusting "
            + (field.equals("fan") ? "part fan" : field.equals("speed_factor") ? "speed" : "flow"),
        Policy.READY,
        (s, d) -> {
          double current = tuneValue(s, field);
          if (!Double.isFinite(current)) throw new Exception("Use " + min + "–" + max + "%");
          double n = Math.max(min, Math.min(max, current + step));
          d.gcode(prefix + Math.round(field.equals("fan") ? n * 2.55 : n));
        },
        null);
  }

  void fanSheet() {
    LinearLayout body = sheet("Part cooling fan");
    tuneRow(body, "Fan", "fan", 10, 0, 100, "M106 S", this::fanSheet);
  }

  void filesPage() {
    EditText search = new EditText(this);
    search.setSingleLine(true);
    search.setTextSize(14);
    search.setTextColor(PanelUi.TEXT);
    search.setHintTextColor(PanelUi.MUTED);
    search.setHint("Find a stored print");
    search.setContentDescription("Search stored prints");
    search.setText(fileFilter);
    textInput(search, android.view.inputmethod.EditorInfo.IME_ACTION_DONE, null);
    search.setBackground(p.shape(PanelUi.RAISED, PanelUi.CONTROL_RADIUS));
    p.pad(search, 12, 8);
    actionRow.addView(search);
    actionRow.addView(button("Refresh", "refresh", 0, this::fetchFiles));
    add(workspace, p.heading("Stored prints"), 42);
    p.divider(workspace, GUTTER, 0);
    fileList = scroll(workspace);
    search.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int a, int c, int f) {}

          public void onTextChanged(CharSequence s, int start, int before, int count) {
            fileFilter = s.toString();
            renderFiles();
          }

          public void afterTextChanged(Editable s) {}
        });
    renderFiles();
    fetchFiles();
  }

  void fetchFiles() {
    if (filesFetching) return;
    filesFetching = true;
    lastFileRequest = SystemClock.elapsedRealtime();
    final PrinterClient target = client;
    final long generation = connectionGeneration;
    final long refreshGeneration = ++fileRefreshGeneration;
    fileReads.execute(() -> {
      try {
        JSONArray data =
            target.request("GET", "/server/files/list?root=gcodes", null).getJSONArray("result");
        ArrayList<JSONObject> next = new ArrayList<>();
        for (int i = 0; i < data.length(); i++) {
          JSONObject f = data.getJSONObject(i);
          if (f.optString("path").matches("(?i).+\\.(gcode|gco|g)$")) next.add(f);
        }
        next.sort((a, b) -> Double.compare(b.optDouble("modified"), a.optDouble("modified")));
        ui.post(() -> {
          if (destroyed
              || target != client
              || generation != connectionGeneration
              || refreshGeneration != fileRefreshGeneration) return;
          Set<String> names = new HashSet<>();
          for (JSONObject file : next) {
            String name = file.optString("path");
            names.add(name);
            JSONObject previous = listedFile(name);
            if (previous == null || !fileIdentity(previous).equals(fileIdentity(file))) {
              metadata.remove(name);
              thumbnails.remove(name);
            }
          }
          metadata.keySet().retainAll(names);
          thumbnails.keySet().retainAll(names);
          filesFetching = false;
          fileError = "";
          files = next;
          JSONObject currentPlate = listedFile(obj("print_stats").optString("filename"));
          if (currentPlate != null) requestFileMetadata(currentPlate, null);
          renderFiles();
          preloadFileMetadata(next, 0, target, generation, refreshGeneration);
        });
      } catch (Exception e) {
        ui.post(() -> {
          if (destroyed
              || target != client
              || generation != connectionGeneration
              || refreshGeneration != fileRefreshGeneration) return;
          filesFetching = false;
          fileError = "Could not read stored prints";
          if (page.equals("Files") && fileList != null) {
            fileList.removeAllViews();
            subtext(fileList, "Could not load stored prints. Check the connection, then refresh.");
          }
          tell("Files · " + message(e), PanelUi.AMBER);
        });
      } finally {
        ui.post(() -> {
          if (refreshGeneration == fileRefreshGeneration) filesFetching = false;
        });
      }
    });
  }

  JSONObject listedFile(String name) {
    for (JSONObject file : files) if (name.equals(file.optString("path"))) return file;
    return null;
  }

  String fileIdentity(JSONObject file) {
    return String.valueOf(file.opt("size")) + ":" + String.valueOf(file.opt("modified"));
  }

  void preloadFileMetadata(
      ArrayList<JSONObject> list,
      int index,
      PrinterClient target,
      long generation,
      long refreshGeneration) {
    if (destroyed
        || target != client
        || generation != connectionGeneration
        || refreshGeneration != fileRefreshGeneration
        || index >= Math.min(12, list.size())) return;
    requestFileMetadata(
        list.get(index),
        () -> preloadFileMetadata(list, index + 1, target, generation, refreshGeneration));
  }

  void requestFileMetadata(JSONObject file, Runnable complete) {
    final String name = file.optString("path"), identity = fileIdentity(file);
    final PrinterClient target = client;
    final long generation = connectionGeneration;
    final String requestKey = generation + "\n" + name + "\n" + identity;
    JSONObject current = listedFile(name);
    if (destroyed
        || current == null
        || !identity.equals(fileIdentity(current))
        || metadata.containsKey(name)
        || !fileMetadataRequests.add(requestKey)) {
      if (complete != null) complete.run();
      return;
    }
    fileReads.execute(() -> {
      JSONObject result = null;
      Bitmap preview = null;
      try {
        result =
            target
                .request(
                    "GET",
                    "/server/files/metadata?filename=" + URLEncoder.encode(name, "UTF-8"),
                    null)
                .getJSONObject("result");
        try {
          preview = thumbnail(target, name, result);
        } catch (Exception ignored) {
          /* File details are still useful without a preview. */
        }
      } catch (Exception ignored) {
        /* Selecting the file again retries unavailable metadata. */
      }
      final JSONObject meta = result;
      final Bitmap bitmap = preview;
      ui.post(() -> {
        fileMetadataRequests.remove(requestKey);
        JSONObject latest = listedFile(name);
        if (!destroyed
            && target == client
            && generation == connectionGeneration
            && latest != null
            && identity.equals(fileIdentity(latest))
            && meta != null) {
          metadata.put(name, meta);
          if (bitmap != null) thumbnails.put(name, bitmap);
          else thumbnails.remove(name);
          renderFiles();
        }
        if (!destroyed && complete != null) complete.run();
      });
    });
  }

  Bitmap thumbnail(PrinterClient target, String filename, JSONObject meta) throws Exception {
    JSONArray variants = meta.optJSONArray("thumbnails");
    if (variants == null || variants.length() == 0) return null;
    JSONObject chosen = null;
    for (int i = 0; i < variants.length(); i++) {
      JSONObject option = variants.getJSONObject(i);
      if (chosen == null || option.optInt("width") > chosen.optInt("width")) chosen = option;
    }
    String parent =
        filename.contains("/") ? filename.substring(0, filename.lastIndexOf('/') + 1) : "";
    String relative = chosen.optString("relative_path");
    if (relative.isEmpty() || relative.contains("..")) return null;
    HttpURLConnection c =
        target.open("GET", "/server/files/gcodes/" + encodedPath(parent + relative));
    try {
      if (c.getResponseCode() != 200) return null;
      try (java.io.InputStream in = c.getInputStream();
          java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream()) {
        byte[] b = new byte[8192];
        int count;
        while ((count = in.read(b)) >= 0) {
          if (bytes.size() + count > 1024 * 1024) return null;
          bytes.write(b, 0, count);
        }
        byte[] data = bytes.toByteArray();
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = chosen.optInt("width") > 320 ? 2 : 1;
        return BitmapFactory.decodeByteArray(data, 0, data.length, options);
      }
    } finally {
      c.disconnect();
    }
  }

  static String encodedPath(String path) throws Exception {
    StringBuilder result = new StringBuilder();
    for (String part : path.split("/")) {
      if (result.length() > 0) result.append('/');
      result.append(URLEncoder.encode(part, "UTF-8").replace("+", "%20"));
    }
    return result.toString();
  }

  void renderFiles() {
    if (!page.equals("Files") || fileList == null) return;
    fileList.removeAllViews();
    int matches = 0;
    for (JSONObject file : files) {
      String name = file.optString("path");
      if (!name.toLowerCase(Locale.ROOT).contains(fileFilter.toLowerCase(Locale.ROOT))) continue;
      matches++;
      LinearLayout row = p.row();
      p.pad(row, 10, 6);
      if (matches > 1) p.divider(fileList, 8, 10);
      row.setBackground(p.buttonBackground(4));
      ImageView image = new ImageView(this);
      Bitmap thumb = thumbnails.get(name);
      if (thumb != null) {
        image.setImageBitmap(thumb);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
      } else image.setImageDrawable(new PanelUi.Icon(this, "files", PanelUi.MUTED));
      row.addView(image, new LinearLayout.LayoutParams(p.dp(48), p.dp(48)));
      LinearLayout labels = p.col();
      labels.setPadding(p.dp(14), 0, p.dp(10), 0);
      TextView title = p.text(friendly(name), 16, PanelUi.TEXT);
      title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      title.setMaxLines(1);
      title.setEllipsize(TextUtils.TruncateAt.END);
      labels.addView(title);
      p.gap(labels, 5);
      TextView details = p.text(fileSummary(file, metadata.get(name)), 13, PanelUi.MUTED);
      details.setSingleLine();
      details.setEllipsize(TextUtils.TruncateAt.END);
      labels.addView(details);
      row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
      ImageView arrow = new ImageView(this);
      arrow.setImageDrawable(new PanelUi.Icon(this, "arrow", PanelUi.MUTED));
      row.addView(arrow, new LinearLayout.LayoutParams(p.dp(20), p.dp(20)));
      row.setContentDescription("Print details: " + name);
      row.setOnClickListener(v -> fileDetails(file));
      add(fileList, row, 72);
    }
    if (matches == 0)
      subtext(
          fileList,
          files.isEmpty()
              ? filesFetching
                  ? "Loading stored prints…"
                  : !fileError.isEmpty()
                      ? fileError + ". Refresh to retry."
                      : "No stored prints yet. Send a plate from Orca, then refresh."
              : "No prints match this search.");
  }

  String fileSummary(JSONObject file, JSONObject meta) {
    ArrayList<String> parts = new ArrayList<>();
    if (meta != null) {
      double time = finite(meta, "estimated_time");
      if (Double.isFinite(time) && time > 0) parts.add(duration(time));
      String material = meta.optString("filament_type", "");
      if (!material.isEmpty()) parts.add(material);
    }
    if (parts.isEmpty()) {
      double size = finite(file, "size");
      parts.add(
          Double.isFinite(size) && size >= 0
              ? String.format(Locale.US, "%.1f MB", size / 1048576)
              : "Size unavailable");
    }
    double timestamp = finite(file, "modified");
    if (Double.isFinite(timestamp) && timestamp > 0)
      parts.add(
          android.text.format.DateFormat.format("MMM d", (long) (timestamp * 1000)).toString());
    return String.join(" · ", parts);
  }

  void fileDetails(JSONObject file) {
    String name = file.optString("path");
    LinearLayout body = sheet("Print details", 560);
    LinearLayout overview = p.row();
    ImageView image = new ImageView(this);
    Bitmap bitmap = thumbnails.get(name);
    if (bitmap != null) image.setImageBitmap(bitmap);
    else image.setImageDrawable(new PanelUi.Icon(this, "files", PanelUi.MUTED));
    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
    overview.addView(image, new LinearLayout.LayoutParams(p.dp(100), p.dp(76)));
    LinearLayout details = p.col();
    details.setPadding(p.dp(16), 0, 0, 0);
    TextView title = p.text(friendly(name), 19, PanelUi.TEXT);
    title.setMaxLines(2);
    title.setEllipsize(TextUtils.TruncateAt.END);
    details.addView(title);
    p.gap(details, 8);
    TextView summary = p.text(fileSummary(file, metadata.get(name)), 13, PanelUi.MUTED);
    summary.setLineSpacing(p.dp(2), 1);
    details.addView(summary);
    final Bitmap[] displayed = {bitmap};
    final String[] requestedIdentity = {fileIdentity(file)};
    dialogBindings.add(() -> {
      JSONObject latest = listedFile(name);
      if (latest != null && !requestedIdentity[0].equals(fileIdentity(latest))) {
        requestedIdentity[0] = fileIdentity(latest);
        requestFileMetadata(latest, null);
      }
      summary.setText(
          latest == null
              ? "File no longer listed. Refresh stored prints."
              : fileSummary(latest, metadata.get(name)));
      Bitmap next = thumbnails.get(name);
      if (displayed[0] != next) {
        displayed[0] = next;
        if (next != null) image.setImageBitmap(next);
        else image.setImageDrawable(new PanelUi.Icon(this, "files", PanelUi.MUTED));
      }
    });
    overview.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
    body.addView(overview);
    p.gap(body, 8);
    TextView path = p.text(name, 12, PanelUi.MUTED);
    path.setMaxLines(2);
    path.setEllipsize(TextUtils.TruncateAt.MIDDLE);
    body.addView(path);
    p.gap(body, 8);
    subtext(body, "Check that the plate is clear and prepared before starting.");
    p.gap(body, 8);
    Button start =
        button(
            "Start print",
            "play",
            1,
            () ->
                runAction(
                    "Starting print",
                    Policy.IDLE,
                    (s, d) ->
                        d.request(
                            "POST", "/printer/print/start", new JSONObject().put("filename", name)),
                    () -> {
                      dismissSheet();
                      show("Home");
                    }));
    dialogGate(start, () -> idle() && listedFile(name) != null);
    dialogBindings.add(() -> start.setText(commandBusy ? "Starting…" : "Start print"));
    dialogFooter.setVisibility(View.VISIBLE);
    add(dialogFooter, start, 48);
    if (!idle()) subtext(body, "Starting is available when the printer is ready and idle.");
    requestFileMetadata(file, null);
  }

  void cameraPage() {
    LinearLayout cols = p.row();
    cols.setGravity(Gravity.TOP);
    FrameLayout preview = new FrameLayout(this);
    cameraImage = new ImageView(this);
    cameraImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
    cameraImage.setRotation(
        getWindowManager().getDefaultDisplay().getRotation() == Surface.ROTATION_270 ? 180 : 0);
    preview.addView(cameraImage, new FrameLayout.LayoutParams(-1, -1));
    cameraOverlay = p.text("", 16, PanelUi.MUTED);
    p.pad(cameraOverlay, 20, 12);
    PanelUi.Icon lens = new PanelUi.Icon(this, "camera", PanelUi.MUTED);
    lens.setBounds(0, 0, p.dp(44), p.dp(44));
    cameraOverlay.setCompoundDrawables(null, lens, null, null);
    cameraOverlay.setCompoundDrawablePadding(p.dp(12));
    cameraOverlay.setGravity(Gravity.CENTER);
    LinearLayout placeholder = p.col();
    placeholder.setGravity(Gravity.CENTER);
    placeholder.addView(cameraOverlay);
    preview.addView(placeholder, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
    LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, -1, 1);
    pp.rightMargin = p.dp(18);
    cols.addView(preview, pp);
    LinearLayout controls = p.col();
    cols.addView(controls, new LinearLayout.LayoutParams(p.dp(220), -1));
    TextView state = p.heading("");
    bindings.add(() -> {
      boolean live = MonitorService.hasFreshFrame();
      state.setTextColor(live ? PanelUi.GOOD : PanelUi.TEXT);
      state.setText(live ? "●  Live · 1 frame/s"
          : MonitorService.frameTime > 0 ? "Feed needs a fresh frame" : "Starting camera…");
      state.setVisibility(MonitorService.running ? View.VISIBLE : View.GONE);
    });
    state.setMaxLines(2);
    state.setTextSize(17);
    add(controls, state, 48);
    Button toggle = button("Turn camera on", "camera", 0, () -> {
      if (MonitorService.running) stopCamera(); else startCamera();
    });
    bindings.add(() -> {
      boolean running = MonitorService.running;
      toggle.setText(running ? "Turn camera off" : "Turn camera on");
      controls.setVisibility(running || activePrint() ? View.VISIBLE : View.GONE);
    });
    actionRow.addView(toggle);
    LinearLayout lighting = p.col();
    controls.addView(lighting);
    bindings.add(() -> lighting.setVisibility(MonitorService.running ? View.VISIBLE : View.GONE));
    p.rule(lighting);
    LinearLayout light = p.row();
    light.addView(p.label("CAMERA LIGHT"), new LinearLayout.LayoutParams(0, -2, 1));
    TextView level = p.text("", 13, PanelUi.MUTED);
    bindText(level, () -> MonitorService.light + "%");
    light.addView(level);
    lighting.addView(light);
    p.gap(lighting, 4);
    SeekBar brightness = new SeekBar(this);
    brightness.setMax(100);
    brightness.setProgress(MonitorService.light);
    brightness.setContentDescription("Camera light brightness");
    bindings.add(() -> {
      brightness.setEnabled(MonitorService.running);
      if (!brightness.isPressed()) brightness.setProgress(MonitorService.light);
    });
    brightness.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onProgressChanged(SeekBar b, int n, boolean user) {
            if (user) MonitorService.setLight(n);
          }

          public void onStartTrackingTouch(SeekBar b) {}

          public void onStopTrackingTouch(SeekBar b) {}
        });
    add(lighting, brightness, 48);
    Button torch =
        button(
            "Toggle light",
            "light",
            0,
            () -> MonitorService.setLight(MonitorService.light > 0 ? 0 : 16));
    bindings.add(() -> torch.setEnabled(MonitorService.running));
    actionRow.addView(torch);
    p.gap(controls, 8);
    LinearLayout job = p.col();
    LinearLayout summary = p.row();
    TextView percent = p.text("", 22, PanelUi.TEXT);
    bindText(percent, () -> value(progress() * 100, 0) + "%");
    summary.addView(percent);
    TextView time = p.text("", 12, PanelUi.MUTED);
    time.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
    time.setMaxLines(2);
    bindText(time, this::remaining);
    summary.addView(time, new LinearLayout.LayoutParams(0, -1, 1));
    add(job, summary, 32);
    add(job, printProgressBar(), 6);
    p.gap(job, 8);
    Button pause = button("Pause print", "pause", 0, this::pauseResume);
    bindings.add(() -> {
      job.setVisibility(activePrint() ? View.VISIBLE : View.GONE);
      boolean resume = jobState().equals("paused");
      pause.setText(resume ? "Resume print" : "Pause print");
      if (!Boolean.valueOf(resume).equals(pause.getTag())) {
        pause.setTag(resume);
        PanelUi.Icon icon = new PanelUi.Icon(this, resume ? "play" : "pause", PanelUi.TEXT);
        icon.setBounds(0, 0, p.dp(19), p.dp(19));
        pause.setCompoundDrawables(icon, null, null, null);
      }
    });
    gate(pause, this::activePrint);
    add(job, pause, 48);
    bindings.add(() -> job.setGravity(MonitorService.running ? Gravity.BOTTOM : Gravity.CENTER_VERTICAL));
    controls.addView(job, new LinearLayout.LayoutParams(-1, 0, 1));
    add(workspace, cols, -1);
  }

  void updateCamera() {
    if (cameraImage == null) return;
    boolean live = MonitorService.hasFreshFrame();
    cameraOverlay.setVisibility(live ? View.GONE : View.VISIBLE);
    cameraOverlay.setText(
        MonitorService.state.startsWith("Monitoring failed")
            ? MonitorService.state
            : MonitorService.running
                ? "Waiting for a fresh frame…"
                : "Camera off");
    cameraImage.setVisibility(live ? View.VISIBLE : View.INVISIBLE);
    byte[] frame = MonitorService.latest;
    if (!live || frame == displayedFrame || cameraDecoding || frame == null) return;
    cameraDecoding = true;
    final ImageView target = cameraImage;
    images.execute(() -> {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inSampleSize = 2;
      Bitmap b = BitmapFactory.decodeByteArray(frame, 0, frame.length, o);
      ui.post(() -> {
        cameraDecoding = false;
        if (!destroyed && cameraImage == target && b != null && MonitorService.hasFreshFrame()) {
          displayedFrame = frame;
          target.setImageBitmap(b);
        }
      });
    });
  }

  void startCamera() {
    ArrayList<String> permissions = new ArrayList<>();
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
      permissions.add(Manifest.permission.CAMERA);
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        && !getSharedPreferences("panel", 0).getBoolean("notifications_asked", false))
      permissions.add(Manifest.permission.POST_NOTIFICATIONS);
    if (!permissions.isEmpty()) {
      if (permissions.contains(Manifest.permission.POST_NOTIFICATIONS))
        getSharedPreferences("panel", 0).edit().putBoolean("notifications_asked", true).apply();
      requestPermissions(permissions.toArray(new String[0]), 10);
      return;
    }
    getSharedPreferences("panel", 0).edit().putBoolean("monitor_on_open", true).apply();
    try {
      startForegroundService(new Intent(this, MonitorService.class));
    } catch (Exception e) {
      tell("Camera could not start · " + message(e), PanelUi.AMBER);
    }
    updateViews();
  }

  void stopCamera() {
    getSharedPreferences("panel", 0).edit().putBoolean("monitor_on_open", false).apply();
    stopService(new Intent(this, MonitorService.class));
    displayedFrame = null;
    ui.postDelayed(this::updateViews, 200);
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
    super.onRequestPermissionsResult(request, permissions, grants);
    if (request == 10
        && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
      startCamera();
    if (request == 11) {
      String required =
          Build.VERSION.SDK_INT >= 33
              ? Manifest.permission.NEARBY_WIFI_DEVICES
              : Manifest.permission.ACCESS_FINE_LOCATION;
      if (checkSelfPermission(required) == PackageManager.PERMISSION_GRANTED)
        ConnectionService.toggleHotspot(this);
      else tell("Allow nearby Wi-Fi access to create an offline network", PanelUi.AMBER);
    }
    if (request == 12) refreshLocalAccess();
  }

  void menuRow(LinearLayout parent, String title, String subtitle, String icon, Runnable action) {
    if (parent.getChildCount() > 0) p.divider(parent, 2, 12);
    LinearLayout row = p.row();
    p.pad(row, 12, 6);
    row.setBackground(p.buttonBackground(4));
    ImageView picture = new ImageView(this);
    picture.setImageDrawable(new PanelUi.Icon(this, icon, PanelUi.MUTED));
    row.addView(picture, new LinearLayout.LayoutParams(p.dp(22), p.dp(22)));
    LinearLayout text = p.col();
    text.setPadding(p.dp(12), 0, p.dp(8), 0);
    TextView heading = p.text(title, 15, PanelUi.TEXT);
    heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    text.addView(heading);
    TextView detail = p.text(subtitle, 12, PanelUi.MUTED);
    detail.setMaxLines(1);
    detail.setEllipsize(TextUtils.TruncateAt.END);
    text.addView(detail);
    row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
    ImageView arrow = new ImageView(this);
    arrow.setImageDrawable(new PanelUi.Icon(this, "arrow", PanelUi.MUTED));
    row.addView(arrow, new LinearLayout.LayoutParams(p.dp(18), p.dp(18)));
    row.setContentDescription(title);
    row.setOnClickListener(v -> action.run());
    add(parent, row, 56);
  }

  void morePage() {
    LinearLayout columns = p.row();
    columns.setGravity(Gravity.TOP);
    LinearLayout system = p.panel(), mode = p.panel();
    columns.addView(system, new LinearLayout.LayoutParams(0, -2, 1));
    p.verticalRule(columns, 0);
    columns.addView(mode, new LinearLayout.LayoutParams(0, -2, 1));
    system.addView(p.heading("System"));
    p.gap(system, 8);
    LinearLayout menu = p.col();
    system.addView(menu);
    menuRow(menu, "Connection", "Wi-Fi, USB and Orca", "wifi", () -> show("Connection"));
    actionRow.addView(button("Maintenance", "tools", 0, this::maintenanceSheet));
    menuRow(menu, "Startup", "Display preferences", "home", this::startupSheet);
    actionRow.addView(button("Mainsail", "external", 0, () -> openMainsail(false)));
    mode.addView(p.heading("Control mode"));
    p.gap(mode, 10);
    Switch fast = new Switch(this);
    fast.setTextSize(15);
    fast.setTextColor(PanelUi.TEXT);
    fast.setChecked(fastControls());
    fast.setOnCheckedChangeListener((v, enabled) -> {
      getSharedPreferences("panel", 0).edit().putBoolean("fast_controls", enabled).apply();
      updateViews();
    });
    bindings.add(() -> fast.setText("Fast controls: " + (fastControls() ? "on" : "off")));
    add(mode, fast, 48);
    p.gap(mode, 8);
    subtext(mode, "Run routine actions with brief warnings instead of confirmation sheets.");
    p.gap(mode, 16);
    p.divider(mode, 12, 0);
    mode.addView(p.label("PIXEL SERVICES"));
    p.gap(mode, 4);
    statusLine(mode, "Local sharing", () -> ConnectionService.running ? "On" : "Off");
    statusLine(mode, "Camera", () -> MonitorService.running ? "On" : "Off");
    add(workspace, columns, -1);
  }

  void connectionPage() {
    LinearLayout body = scroll(workspace);
    LinearLayout cols = p.row();
    cols.setGravity(Gravity.TOP);
    LinearLayout printer = p.col();
    p.pad(printer, 0, PanelUi.CARD_INSET);
    LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1);
    left.rightMargin = p.dp(GUTTER);
    cols.addView(printer, left);
    printer.addView(p.heading("Printer connection"));
    p.gap(printer, GUTTER);
    EditText endpoint = new EditText(this);
    endpoint.setSingleLine(true);
    endpoint.setTextColor(PanelUi.TEXT);
    endpoint.setTextSize(15);
    endpoint.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
    endpoint.setText(client.base);
    endpoint.setContentDescription("Moonraker address");
    add(printer, endpoint, 48);
    p.gap(printer, 8);
    Button connect =
        button(
            "Connect",
            "check",
            1,
            () -> {
              try {
                String url = PrinterClient.normalize(endpoint.getText().toString());
                getSharedPreferences("panel", 0).edit().putString("endpoint", url).apply();
                changeClient(new PrinterClient(this));
                tell("Connecting to the printer…", PanelUi.ACCENT);
              } catch (Exception e) {
                endpoint.setError(message(e));
              }
            });
    gate(connect, () -> !commandBusy);
    textInput(endpoint, android.view.inputmethod.EditorInfo.IME_ACTION_GO, connect::performClick);
    rowButtons(printer, connect, button("API key", null, 0, this::apiKeySheet));
    p.gap(printer, GUTTER);
    TextView details = p.text("", 13, PanelUi.MUTED);
    bindText(
        details,
        () ->
            fresh()
                ? "Printer: " + stateTitle()
                : localAccessDenied ? "Allow local network access in App settings."
                : lastError.isEmpty()
                    ? "Connecting…"
                    : "Printer unavailable. Check its address and power.");
    printer.addView(details);
    LinearLayout network = p.col();
    p.pad(network, 0, PanelUi.CARD_INSET);
    cols.addView(network, new LinearLayout.LayoutParams(0, -2, 1));
    network.addView(p.heading("Network & sharing"));
    p.gap(network, GUTTER);
    rowButtons(
        network,
        button("Join Wi-Fi", "wifi", 0, () -> openSettings(Settings.ACTION_WIFI_SETTINGS)),
        button("USB link", null, 0, () -> openSettings("android.settings.TETHER_SETTINGS")));
    p.gap(network, GUTTER);
    Button hotspot = button("Offline network", "wifi", 0, this::toggleHotspot);
    bindings.add(() ->
        hotspot.setText(
            ConnectionService.hotspotName.isEmpty()
                ? "Create offline network"
                : "Stop offline network"));
    add(network, hotspot, 48);
    p.gap(network, 8);
    TextView hotspotState = p.text("", 13, PanelUi.MUTED);
    bindText(
        hotspotState,
        () ->
            ConnectionService.hotspotName.isEmpty()
                ? ConnectionService.hotspotState
                : ConnectionService.hotspotName + " · local network");
    network.addView(hotspotState);
    p.gap(network, 8);
    Button networkDetails = button("Network details", null, 0, () -> networkDetailsSheet());
    add(network, networkDetails, 48);
    add(body, cols, -2);
    p.gap(body, 14);
    Button pair = button("Set up Orca connection", "files", 1, this::sharingSheet);
    actionRow.addView(pair);
    Button onOff =
        button(
            "Local sharing",
            null,
            0,
            () -> {
              boolean on = getSharedPreferences("panel", 0).getBoolean("gateway_enabled", true);
              getSharedPreferences("panel", 0).edit().putBoolean("gateway_enabled", !on).apply();
              if (on) ConnectionService.stop(this);
              else startConnection();
              updateViews();
            });
    bindings.add(() ->
        onOff.setText(ConnectionService.running ? "Stop local sharing" : "Start local sharing"));
    actionRow.addView(onOff);
    p.gap(body, 10);
    subtext(
        body,
        "An offline network supports nearby use. Remote access from another location still needs"
            + " internet and private remote-access setup.");
  }

  void changeClient(PrinterClient selected) {
    connectionGeneration++;
    client = selected;
    seen = 0;
    status = new JSONObject();
    lastError = "";
    lastPoll = 0;
    metadata.clear();
    thumbnails.clear();
    plateSource = plateArt = null;
    files.clear();
    lastFileRequest = 0;
    filesFetching = false;
    fileError = "";
    startConnection();
    updateViews();
  }

  void apiKeySheet() {
    LinearLayout body = sheet("Printer API key");
    subtext(body, "Leave empty when Moonraker trusts this local connection.");
    p.gap(body, 12);
    EditText key = new EditText(this);
    key.setTextColor(PanelUi.TEXT);
    key.setSingleLine(true);
    key.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
    key.setText(client.key);
    body.addView(key);
    p.gap(body, 12);
    Button save =
        button(
            "Save key",
            "check",
            1,
            () -> {
              getSharedPreferences("panel", 0)
                  .edit()
                  .putString("api_key", key.getText().toString().trim())
                  .apply();
              changeClient(new PrinterClient(this));
              dismissSheet();
            });
    dialogGate(save, () -> !commandBusy);
    textInput(key, android.view.inputmethod.EditorInfo.IME_ACTION_DONE, save::performClick);
    add(body, save, 48);
  }

  void toggleHotspot() {
    String permission =
        Build.VERSION.SDK_INT >= 33
            ? Manifest.permission.NEARBY_WIFI_DEVICES
            : Manifest.permission.ACCESS_FINE_LOCATION;
    if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(
          Build.VERSION.SDK_INT >= 33
              ? new String[] {Manifest.permission.NEARBY_WIFI_DEVICES}
              : new String[] {
                Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION
              },
          11);
      return;
    }
    ConnectionService.toggleHotspot(this);
  }

  void networkDetailsSheet() {
    LinearLayout body = sheet("Network details");
    subtext(
        body, "Phone addresses\n" + networkAddresses() + "\n\nPrinter destination\n" + client.base);
    if (!ConnectionService.hotspotName.isEmpty()) {
      p.gap(body, 14);
      subtext(body, "Offline network: " + ConnectionService.hotspotName);
      p.gap(body, 8);
      add(
          body,
          button(
              "Show Wi-Fi password",
              null,
              0,
              () ->
                  information(
                      "Offline Wi-Fi",
                      ConnectionService.hotspotName + "\n\n" + ConnectionService.hotspotPassword)),
          48);
    }
  }

  String networkAddresses() {
    ArrayList<String> list = new ArrayList<>();
    try {
      Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
      while (interfaces.hasMoreElements()) {
        NetworkInterface n = interfaces.nextElement();
        Enumeration<InetAddress> ips = n.getInetAddresses();
        while (ips.hasMoreElements()) {
          InetAddress a = ips.nextElement();
          if (a instanceof Inet4Address && !a.isLoopbackAddress())
            list.add(n.getName() + ": " + a.getHostAddress());
        }
      }
    } catch (Exception ignored) {
    }
    return list.isEmpty() ? "No local address" : String.join("\n", list);
  }

  String phoneAddress() {
    String fallback = "";
    try {
      Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
      while (interfaces.hasMoreElements()) {
        NetworkInterface n = interfaces.nextElement();
        Enumeration<InetAddress> ips = n.getInetAddresses();
        while (ips.hasMoreElements()) {
          InetAddress a = ips.nextElement();
          if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
            if (n.getName().equals("wlan0")) return a.getHostAddress();
            if (fallback.isEmpty()) fallback = a.getHostAddress();
          }
        }
      }
    } catch (Exception ignored) {
    }
    return fallback;
  }

  void sharingSheet() {
    LinearLayout body = sheet("Connect Orca to this Pixel");
    String ip = phoneAddress();
    if (ip.isEmpty() || !ConnectionService.running) {
      subtext(body, "Start local sharing and connect the phone to Wi-Fi first.");
      return;
    }
    String host = "http://" + ip + ":8765", key = MonitorService.token(this);
    subtext(
        body,
        "In Orca's printer connection, choose Moonraker (Klipper). Copy these fields. The address"
            + " is local and may change on a different network.");
    p.gap(body, 14);
    rowButtons(
        body,
        button("Copy host URL", null, 1, () -> copy("Printer host", host)),
        button("Copy API key", null, 0, () -> copy("Printer key", key)),
        button("Copy Device UI", null, 0, () -> copy("Device UI", host + "/?token=" + key)));
    p.gap(body, 14);
    subtext(
        body,
        "Host: "
            + host
            + "\n"
            + "The camera feed is included in Device UI. Camera can be off while uploads and"
            + " printer controls remain available.");
  }

  void copy(String label, String value) {
    getSystemService(android.content.ClipboardManager.class)
        .setPrimaryClip(ClipData.newPlainText(label, value));
    tell(label + " copied", PanelUi.ACCENT);
  }

  void openSettings(String action) {
    try {
      startActivity(new Intent(action));
    } catch (Exception e) {
      startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
    }
  }

  void openMainsail(boolean updater) {
    try {
      URI uri = new URI(client.base);
      String url =
          new URI(
                  uri.getScheme(),
                  null,
                  uri.getHost(),
                  uri.getPort() == 7125 ? -1 : uri.getPort(),
                  "/",
                  null,
                  updater ? "/machine" : null)
              .toString();
      startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    } catch (Exception e) {
      tell(message(e), PanelUi.AMBER);
    }
  }

  void maintenanceSheet() {
    LinearLayout body = sheet("Printer maintenance");
    rowButtons(
        body,
        button("Software versions", "refresh", 1, this::versions),
        button("Open updater", null, 0, () -> openMainsail(true)));
    p.gap(body, 8);
    add(body, button("Bed calibration", "calibrate", 0, () -> {
      dismissSheet();
      openPrepare("Bed setup");
    }), 48);
    p.gap(body, 16);
    subtext(
        body,
        "Updates use Mainsail's existing updater. A Klipper update may also require matching"
            + " controller firmware.");
    p.gap(body, 16);
    rowButtons(
        body,
        button("Restart Klipper", null, 0, () -> recover(false)),
        button("Firmware restart", null, 0, () -> recover(true)));
  }

  void versions() {
    tell("Checking software versions…", PanelUi.MUTED);
    PrinterClient target = client;
    long generation = connectionGeneration;
    reads.execute(() -> {
      try {
        JSONObject result =
            target
                .request("GET", "/machine/update/status?refresh=false", null)
                .getJSONObject("result");
        JSONObject info = result.optJSONObject("version_info");
        StringBuilder text = new StringBuilder();
        for (String component : new String[] {"klipper", "moonraker", "mainsail"}) {
          JSONObject data = info == null ? null : info.optJSONObject(component);
          if (data != null)
            text.append(component)
                .append("\nInstalled ")
                .append(data.optString("version", "unknown"))
                .append("\nAvailable ")
                .append(data.optString("remote_version", "unknown"))
                .append("\n\n");
        }
        if (text.length() == 0) text.append("The printer's update manager is unavailable.");
        String summary = text.toString().trim();
        ui.post(() -> {
          if (generation == connectionGeneration && !destroyed) {
            information("Software versions", summary);
            tell("Software versions checked", PanelUi.ACCENT);
          }
        });
      } catch (Exception e) {
        ui.post(() -> tell("Versions unavailable · " + message(e), PanelUi.AMBER));
      }
    });
  }

  void startupSheet() {
    LinearLayout body = sheet("Dedicated printer display");
    CheckBox restore = new CheckBox(this);
    restore.setTextColor(PanelUi.TEXT);
    restore.setText("Restore camera when Voron opens");
    restore.setChecked(getSharedPreferences("panel", 0).getBoolean("monitor_on_open", false));
    restore.setOnCheckedChangeListener((b, on) ->
        getSharedPreferences("panel", 0).edit().putBoolean("monitor_on_open", on).apply());
    add(body, restore, 48);
    p.gap(body, 12);
    subtext(
        body,
        "Choose Voron as your Home app only on a dedicated printer display. On a shared phone,"
            + " keep your usual launcher and open Voron from the app drawer.");
    p.gap(body, 16);
    add(
        body,
        button("Choose Home app", "home", 0, () -> openSettings(Settings.ACTION_HOME_SETTINGS)),
        48);
    try {
      String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
      boolean debug = (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
      p.gap(body, 16);
      subtext(body, "Voron " + version + (debug ? " · Development" : " · Pixel"));
    } catch (PackageManager.NameNotFoundException ignored) {
      // The display controls also work without package metadata.
    }
  }
}
