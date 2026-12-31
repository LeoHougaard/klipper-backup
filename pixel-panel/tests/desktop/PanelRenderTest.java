package dev.leo.voronpanel;

import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w790dp-h412dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PanelRenderTest {
  MainActivity a;
  @Rule public org.junit.rules.ErrorCollector labels = new org.junit.rules.ErrorCollector();
  Rect firstStop, firstNavigation;

  void render(String name) throws Exception {
    View view = ((ViewGroup) a.findViewById(android.R.id.content)).getChildAt(0);
    view.measure(
        View.MeasureSpec.makeMeasureSpec(1580, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY));
    view.layout(0, 0, 1580, 824);
    Bitmap b = Bitmap.createBitmap(1580, 824, Bitmap.Config.ARGB_8888);
    view.draw(new Canvas(b));
    scan(view, name);
    Assert.assertEquals(2, visibleTargets((ViewGroup) view, view, b));
    if (a.overviewVisible) checkOverview();
    if (name.equals("Prepare")) checkMoveControls();
    for (int i = 0; i < a.actionRow.getChildCount(); i++) {
      View action = a.actionRow.getChildAt(i);
      Assert.assertTrue(name + " empty footer slot", action.isClickable() && action.getVisibility() == View.VISIBLE
          && action.getHeight() == a.p.dp(MainActivity.ACTION_HEIGHT));
    }
    pixel(view, name, false);
    pixel(view, name, true);
    Assert.assertEquals(name + " changed with camera side", -1L,
        Files.mismatch(Paths.get(name + "-left.png"), Paths.get(name + "-right.png")));
    try (FileOutputStream out = new FileOutputStream(name + ".png")) {
      b.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
  }

  View find(View root, String label) {
    if (root.getVisibility() != View.VISIBLE) return null;
    if (label.contentEquals(String.valueOf(root.getContentDescription()))
        || root instanceof TextView && label.contentEquals(((TextView) root).getText())) return root;
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        View match = find(group.getChildAt(i), label);
        if (match != null) return match;
      }
    }
    return null;
  }

  Rect bounds(View control) {
    Rect r = new Rect(0, 0, control.getWidth(), control.getHeight());
    a.panel.offsetDescendantRectToMyCoords(control, r);
    return r;
  }

  void checkMoveControls() {
    Assert.assertNull(find(a.panel.status, "Level"));
    Assert.assertNotNull(find(a.actionRow, "Level"));
    Rect zUp = bounds(find(a.workspace, "Z +")), retract = bounds(find(a.workspace, "Retract 5 mm"));
    Rect zDown = bounds(find(a.workspace, "Z −")), feed = bounds(find(a.workspace, "Feed 5 mm"));
    Assert.assertEquals(zUp.top, retract.top);
    Assert.assertEquals(zDown.bottom, feed.bottom);
    Assert.assertEquals(a.p.dp(PanelUi.GUTTER), feed.top - retract.bottom);
    Assert.assertEquals(feed.left, bounds(find(a.workspace, "Filament")).left);
    for (String axis : new String[] {"XY", "Z", "E"}) {
      Rect step = bounds(find(a.workspace, axis.equals("E") ? "Extrusion distance" : axis + " move distance"));
      Rect speed = bounds(find(a.workspace, axis + " movement speed"));
      Assert.assertEquals(a.p.dp(2), speed.left - step.right);
      Assert.assertEquals(step.top, speed.top);
      Assert.assertEquals(feed.bottom + a.p.dp(PanelUi.GUTTER), step.top);
      Assert.assertTrue(step.height() >= a.p.dp(52) && speed.width() >= a.p.dp(60));
    }
  }

  void checkOverview() {
    View model = a.workspace.getChildAt(0);
    int gap = a.p.dp(PanelUi.GUTTER);
    Assert.assertEquals(a.workspace.getWidth(), model.getWidth());
    for (View group : new View[] {a.navigationRail, model, a.panel.status}) {
      Assert.assertTrue(group.getClipToOutline());
      Assert.assertEquals(a.p.dp(PanelUi.CONTROL_RADIUS),
          ((android.graphics.drawable.GradientDrawable) group.getBackground()).getCornerRadius(), 0f);
    }
    for (String name : new String[] {"Home axes", "X +", "Feed", "Load filament", "XY movement speed"})
      Assert.assertNull(name, find(a.workspace, name));
    ViewGroup actions = a.actionRow;
    Assert.assertEquals(3, actions.getChildCount());
    for (int i = 0; i < 3; i++) {
      View button = actions.getChildAt(i);
      Assert.assertEquals(bounds(a.emergencyButton).bottom, bounds(button).bottom);
      if (i > 0) Assert.assertEquals(gap, button.getLeft() - actions.getChildAt(i - 1).getRight());
      Assert.assertTrue(Math.abs(button.getWidth() - actions.getChildAt(0).getWidth()) <= 1);
    }
    Assert.assertNotNull(find(a.panel.status, "Set nozzle temperature"));
    Assert.assertNotNull(find(a.panel.status, "Set bed temperature"));
    Assert.assertNull(find(a.panel.status, "Level"));
    Assert.assertEquals(a.activePrint(), find(a.panel.status, "Print tuning") != null);
  }

  // Text can be scrolled outside its own bounds even when the measured width fits.
  int visibleTargets(ViewGroup root, View v, Bitmap image) {
    if ("heater-target".equals(v.getTag())) {
      Rect r = new Rect(0, 0, v.getWidth(), v.getHeight());
      root.offsetDescendantRectToMyCoords(v, r);
      int ink = 0;
      for (int y = r.top; y < r.bottom; y++)
        for (int x = r.left; x < r.right; x++)
          if (Color.red(image.getPixel(x, y)) > 100) ink++;
      Assert.assertTrue("Blank target " + ((TextView) v).getText(), ink > 35);
      return 1;
    }
    int count = 0;
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) v;
      for (int i = 0; i < group.getChildCount(); i++)
        count += visibleTargets(root, group.getChildAt(i), image);
    }
    return count;
  }

  // Measured 2424 x 1080 Pixel display, 420 dpi. The camera circle is illustrative.
  // Check the full safe inset, not just the drawn lens. Stress a 24 dp gesture area.
  void pixel(View view, String name, boolean reverse) throws Exception {
    View decor = a.getWindow().getDecorView();
    Insets cutout = Insets.of(reverse ? 0 : 132, 0, reverse ? 132 : 0, 0);
    Rect camera = reverse ? new Rect(1714, 352, 1846, 470) : new Rect(0, 352, 132, 470);
    WindowInsets.Builder insets = new WindowInsets.Builder()
        .setDisplayCutout(new DisplayCutout(cutout, reverse ? null : camera, null,
            reverse ? camera : null, null))
        .setInsets(WindowInsets.Type.mandatorySystemGestures(), Insets.of(0, 0, 0, 48));
    for (int i = 0; i < 4; i++) {
      insets.setRoundedCorner(i, new RoundedCorner(i, 106,
          i == 0 || i == 3 ? 106 : 1741, i < 2 ? 106 : 717));
    }
    decor.dispatchApplyWindowInsets(insets.build());
    Assert.assertEquals(decor.getPaddingLeft(), decor.getPaddingRight());
    Assert.assertEquals(132, decor.getPaddingLeft());
    Assert.assertEquals(48, decor.getPaddingBottom());
    float scale = 420f / 320;
    int left = Math.round(decor.getPaddingLeft() * scale);
    int width = (int) (2424 / scale) - decor.getPaddingLeft() - decor.getPaddingRight();
    int height = (int) (1080 / scale) - decor.getPaddingBottom();
    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
    view.layout(0, 0, width, height);
    Bitmap frame = Bitmap.createBitmap(2424, 1080, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(frame);
    Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    pen.setColor(PanelUi.BG);
    c.drawRoundRect(0, 0, 2424, 1080, 138, 138, pen);
    c.save();
    android.graphics.Path glass = new android.graphics.Path();
    glass.addRoundRect(0, 0, 2424, 1080, 138, 138, android.graphics.Path.Direction.CW);
    c.clipPath(glass);
    c.translate(left, 0);
    c.scale(scale, scale);
    view.draw(c);
    c.restore();
    scan(view, name + " Pixel");
    checkBounds(view, 0, 0, width, height);
    Assert.assertTrue(decor.getPaddingLeft() + view.getPaddingLeft() >=
        106 - Math.sqrt(106 * 106 - 90 * 90));
    if (a.overviewVisible) checkOverview();
    if (name.equals("Prepare")) checkMoveControls();
    Rect stop = new Rect(0, 0, a.emergencyButton.getWidth(), a.emergencyButton.getHeight());
    ((ViewGroup) view).offsetDescendantRectToMyCoords(a.emergencyButton, stop);
    Assert.assertEquals(width - a.p.dp(8), stop.right);
    Assert.assertEquals(height - a.p.dp(8), stop.bottom);
    Rect nav = new Rect(0, 0, a.navigationRail.getWidth(), a.navigationRail.getHeight());
    ((ViewGroup) view).offsetDescendantRectToMyCoords(a.navigationRail, nav);
    Rect actions = bounds(a.actionRow);
    int gap = a.p.dp(PanelUi.GUTTER);
    Assert.assertEquals(nav.right + gap, actions.left);
    Assert.assertEquals(actions.right + gap, stop.left);
    Assert.assertEquals(stop.top, actions.top);
    Assert.assertEquals(stop.bottom, actions.bottom);
    Assert.assertEquals(0, a.actionRow.getChildAt(0).getLeft());
    Assert.assertEquals(5, a.navigationRail.getChildCount());
    for (int i = 0; i < 5; i++) Assert.assertTrue(a.navigationRail.getChildAt(i).isClickable());
    Assert.assertEquals(nav.bottom, stop.bottom);
    Assert.assertEquals(bounds(a.panel.status).bottom + gap, stop.top);
    if (firstStop == null) {
      firstStop = stop;
      firstNavigation = nav;
    }
    Assert.assertEquals(name + " moved emergency stop", firstStop, stop);
    Assert.assertEquals(name + " moved navigation", firstNavigation, nav);
    decor.dispatchApplyWindowInsets(new WindowInsets.Builder().build());
    pen.setColor(Color.BLACK);
    c.drawCircle(reverse ? 2336 : 88, 540, 52, pen);
    // A black lens on a black margin needs no artificial outline.
    pen.setColor(0xffbbbbbb);
    c.drawRoundRect(1070, 1044, 1354, 1054, 5, 5, pen);
    try (FileOutputStream out = new FileOutputStream(name + (reverse ? "-right.png" : "-left.png"))) {
      frame.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
    frame.recycle();
  }

  void checkBounds(View v, int x, int y, int width, int height) {
    if (v.getVisibility() != View.VISIBLE) return;
    if (v.isClickable()) {
      if (y < 470 && y + v.getHeight() > 352) {
        int margin = 132 - a.getWindow().getDecorView().getPaddingLeft();
        Assert.assertTrue("Touch target in camera area " + v,
            x >= margin && x + v.getWidth() <= width - margin);
      }
      Assert.assertTrue("Unsafe touch bounds " + v, x >= 0 && y >= 0
          && x + v.getWidth() <= width && y + v.getHeight() <= height);
    }
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) v;
      for (int i = 0; i < group.getChildCount(); i++) {
        View child = group.getChildAt(i);
        checkBounds(child, x + child.getLeft(), y + child.getTop(), width, height);
      }
    }
  }

  void scan(View view, String name) {
    if (view.getVisibility() != View.VISIBLE) return;
    if (view instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) view;
      for (int j = 0; j < g.getChildCount(); j++) scan(g.getChildAt(j), name);
    }
    if ("heater-target".equals(view.getTag())) {
      TextView target = (TextView) view;
      Assert.assertTrue(name + " hidden setpoint " + target.getText(),
          target.getWidth() >= target.getPaint().measureText(target.getText().toString()));
    }
    // The two rails and Home readouts contain multiple controls sharing a surface.
    // Passive text and layout groups elsewhere must remain flat.
    if (!view.isClickable() && view != a.navigationRail && view != a.panel.status
        && view.getBackground() instanceof android.graphics.drawable.GradientDrawable)
      Assert.assertEquals(
          name + " passive card on " + view,
          0f,
          ((android.graphics.drawable.GradientDrawable) view.getBackground()).getCornerRadius(),
          0f);
    if (view instanceof Button) {
      Button button = (Button) view;
      int lines = button.getText().toString().split("\n", -1).length;
      if (button.getLineCount() > lines)
        labels.addError(new AssertionError(name + " wrapped " + button.getText()));
    }
    if (view.isClickable() && (view.getHeight() < 96 || view.getWidth() < 96))
      Assert.fail(
          name
              + " small "
              + view.getContentDescription()
              + " "
              + view.getWidth()
              + "x"
              + view.getHeight());
  }

  // A synthetic slicer thumbnail with holes, shaded walls and a transparent background.
  Bitmap gear() {
    Bitmap b = Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(b);
    c.translate(180, 204);
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    android.graphics.Path shape = new android.graphics.Path();
    for (int i = 0; i < 80; i++) {
      double t = (i / 4 * 4 + new double[] {0, 0.6, 2, 2.6}[i % 4]) * Math.PI / 40;
      int r = i % 4 == 1 || i % 4 == 2 ? 166 : 143;
      float x = (float) (r * Math.cos(t)), y = (float) (r * Math.sin(t));
      if (i == 0) shape.moveTo(x, y);
      else shape.lineTo(x, y);
    }
    shape.close();
    for (int i = 0; i < 6; i++) {
      double angle = i * Math.PI / 3;
      shape.addCircle(
          (float) Math.cos(angle) * 95,
          (float) Math.sin(angle) * 95,
          29,
          android.graphics.Path.Direction.CCW);
    }
    shape.addCircle(0, 0, 24, android.graphics.Path.Direction.CCW);
    for (int z = 0; z <= 84; z++) {
      c.save();
      c.translate(0, -z);
      c.scale(1, .64f);
      p.setShader(
          new LinearGradient(-164, 0, 164, 90, 0xff26303c, 0xff8b95a3, Shader.TileMode.CLAMP));
      if (z == 0 || z == 51 || z == 84) {
        p.setShader(null);
        p.setColor(0xffbdc4cb);
      }
      if (z <= 51) c.drawPath(shape, p);
      else {
        p.setStrokeWidth(29);
        p.setStyle(Paint.Style.STROKE);
        c.drawCircle(0, 0, 38.5f, p);
        p.setStyle(Paint.Style.FILL);
      }
      c.restore();
    }
    return b;
  }

  @Test
  public void landscapeScreens() throws Exception {
    Intent i = new Intent().putExtra("test_endpoint", "http://127.0.0.1:18725");
    // Stop at create. Resuming would start polling and the gateway service.
    a = Robolectric.buildActivity(MainActivity.class, i).create().get();
    boolean pixel = Boolean.getBoolean("panel.pixel");
    Assert.assertEquals(!pixel, a.client.base.equals(i.getStringExtra("test_endpoint")));
    a.client = new PrinterClient("http://127.0.0.1:18725", "");
    int launcher = a.getResources().getIdentifier("panel_launcher", "mipmap", a.getPackageName());
    android.graphics.drawable.Drawable icon = a.getDrawable(launcher);
    Assert.assertTrue(icon instanceof android.graphics.drawable.AdaptiveIconDrawable);
    Assert.assertNotNull(((android.graphics.drawable.AdaptiveIconDrawable) icon).getMonochrome());
    Bitmap badge = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
    icon.setBounds(0, 0, 192, 192);
    icon.draw(new Canvas(badge));
    try (FileOutputStream out = new FileOutputStream("launcher.png")) {
      badge.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
    a.filesFetching = true; // Suppress file network requests, including on the Files page.
    a.seen = SystemClock.elapsedRealtime();
    a.status = new JSONObject(Files.readString(Paths.get("fixture.json")));
    a.show("Home", false);
    render("empty");
    Assert.assertTrue(find(a.actionRow, "Choose file").performClick());
    Assert.assertEquals("Files", a.page);
    a.show("Home", false);
    String file = "Drive_gear_20T.gcode";
    a.files.add(new JSONObject().put("path", file));
    a.metadata.put(file, new JSONObject().put("estimated_time", 3760).put("filament_type", "ABS"));
    Bitmap thumbnail = gear();
    a.thumbnails.put(file, thumbnail);
    a.obj("toolhead").put("homed_axes", "xyz").put("position", new JSONArray("[60,60,5,0]"));
    a.show("Home", false);
    // Wait behind the actual contour task, then deliver its UI callback.
    a.fileReads.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Assert.assertSame(thumbnail, a.plateSource);
    Assert.assertNotSame(thumbnail, a.plateArt);
    Assert.assertEquals(Color.TRANSPARENT, a.plateArt.getPixel(0, 0));
    render("idle");
    checkMotion();
    a.pageHistory.clear();
    a.openPrepare("Move");
    a.openPrepare("Filament");
    a.onBackPressed();
    Assert.assertEquals("Prepare", a.page);
    Assert.assertEquals("Move", a.prepareTab);
    a.openPrepare("Filament");
    Assert.assertTrue(find(a.workspace, "Move").performClick());
    a.onBackPressed();
    Assert.assertEquals("Home", a.page);
    Assert.assertTrue(a.pageHistory.isEmpty());
    a.show("More");
    Assert.assertTrue(find(a.workspace, "Startup").performClick());
    renderSheet("startup");
    a.dismissSheet();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    a.openPrepare("Bed setup");
    a.show("Files");
    a.openPrepare("Move");
    a.onBackPressed();
    Assert.assertEquals("Files", a.page);
    a.onBackPressed();
    Assert.assertEquals("Bed setup", a.prepareTab);
    a.onBackPressed();
    Assert.assertEquals("More", a.page);
    a.onBackPressed();
    Assert.assertEquals("Home", a.page);
    Assert.assertTrue(find(a.actionRow, "Review print").performClick());
    Assert.assertNotNull(find(a.activeDialog.getWindow().getDecorView(), "Start print"));
    Assert.assertFalse(a.commandBusy);
    a.dismissSheet();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Assert.assertTrue(find(a.actionRow, "Filament").performClick());
    Assert.assertNotNull(find(a.actionRow, "Load filament"));
    Assert.assertNotNull(find(a.actionRow, "Unload filament"));
    Assert.assertFalse(a.filamentOperation);
    Assert.assertTrue(find(a.navigationRail, "Open Prepare").performClick());
    Assert.assertNotNull(find(a.workspace, "Home axes"));
    Assert.assertNotNull(find(a.workspace, "XY movement speed"));
    a.show("Home", false);
    a.obj("extruder").put("target", 240).put("temperature", 165);
    a.obj("heater_bed").put("target", 100).put("temperature", 50);
    a.updateViews();
    render("heating");
    a.tell("Response not confirmed. Check printer status before retrying.", PanelUi.DANGER);
    a.updateViews();
    render("warning");
    a.notice = "";
    a.draggingHeater = "extruder";
    a.temperaturePreview = 300;
    a.updateViews();
    render("drag");
    a.draggingHeater = null;
    a.obj("print_stats")
        .put("filename", file)
        .put("print_duration", 3760)
        .put("info", new JSONObject("{current_layer:45,total_layer:168}"));
    a.obj("virtual_sdcard").put("progress", .27);
    a.obj("extruder").put("temperature", 239.6).put("target", 240);
    a.obj("heater_bed").put("temperature", 99.8).put("target", 100);
    for (String state : new String[] {"printing", "paused", "complete"}) {
      a.obj("print_stats").put("state", state);
      a.show("Home", false);
      render(state);
      if (state.equals("paused")) {
        Assert.assertTrue(find(a.actionRow, "Filament").performClick());
        Assert.assertEquals(240, a.filamentTemperature);
        Assert.assertFalse(a.filamentOperation);
        Assert.assertNotNull(find(a.workspace, "Resume print"));
        render("paused-filament");
      }
    }
    a.obj("print_stats")
        .put("state", "paused")
        .put("filename", "HeatCore_4_toolhead_front_ABS_0.2mm.gcode");
    a.show("Home", false);
    render("long");
    a.tuningSheet();
    renderSheet("tuning");
    a.dismissSheet();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    a.show("Camera", false);
    render("paused-camera");
    a.obj("print_stats").put("state", "standby");
    a.seen = 0;
    a.show("Home", false);
    render("connecting");
    a.lastError = "Network unavailable";
    a.show("Home", false);
    render("offline");
    a.localAccessDenied = true;
    a.updateViews();
    render("permission");
    Assert.assertTrue(find(a.actionRow, "App settings").performClick());
    Intent settings = Shadows.shadowOf(a).getNextStartedActivity();
    Assert.assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings.getAction());
    Assert.assertEquals("package:" + a.getPackageName(), settings.getDataString());
    a.refreshLocalAccess();
    Assert.assertFalse(a.localAccessDenied);
    Assert.assertEquals("unavailable:connecting", a.homeMode);
    a.lastError = "";
    a.seen = SystemClock.elapsedRealtime();
    a.prepareTab = "Move";
    for (String page : new String[] {"Prepare", "Files", "More", "Camera", "Connection"}) {
      a.show(page, false);
      if (page.equals("Prepare")) Assert.assertNotNull(find(a.workspace, "Home axes"));
      render(page);
    }
    a.show("Prepare", false);
    Assert.assertTrue(find(a.workspace, "Z move distance").performClick());
    renderSheet("step-picker");
    View step = a.activeDialog.getWindow().getDecorView();
    SeekBar zSlider = (SeekBar) find(step, "Z move distance slider");
    tap(zSlider, zSlider.getWidth() / 2f, zSlider.getHeight() / 2f,
        zSlider.getWidth() - 1, zSlider.getHeight() / 2f);
    Assert.assertFalse(find(step, "+0.01").isEnabled());
    Assert.assertNotNull(find(step, "Apply 10 mm"));
    Assert.assertTrue(find(step, "−0.01").performClick());
    Assert.assertTrue(find(step, "+0.01").isEnabled());
    Assert.assertNotNull(find(step, "Apply 9.99 mm"));
    Assert.assertTrue(find(a.activeDialog.getWindow().getDecorView(), "Use 1 mm").performClick());
    Assert.assertEquals(1, a.zStep, 0);
    Assert.assertEquals(10, a.xyStep, 0);
    Assert.assertEquals(5, a.extrudeStep, 0);
    a.zStep = .1;
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Assert.assertTrue(find(a.workspace, "E movement speed").performClick());
    View speed = a.activeDialog.getWindow().getDecorView();
    Assert.assertNotNull(find(speed, "Apply 3 mm/s"));
    Assert.assertTrue(find(speed, "Use 4 mm/s").performClick());
    Assert.assertEquals(4, a.extrudeSpeed, 0);
    a.extrudeSpeed = 3;
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Assert.assertTrue(find(a.workspace, "Set X position").performClick());
    View position = a.activeDialog.getWindow().getDecorView();
    Assert.assertTrue(find(position, "Use 80 mm").performClick());
    Assert.assertNotNull(find(position, "Move to 80 mm"));
    Assert.assertFalse(a.commandBusy);
    Assert.assertTrue(find(position, "Cancel").performClick());
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Assert.assertEquals(60, a.obj("toolhead").getJSONArray("position").getDouble(0), 0);
    a.tell("Response not confirmed. Check printer status before retrying.", PanelUi.DANGER);
    a.updateViews();
    render("move-warning");
    a.notice = "";
    a.filamentTemperature = 200;
    a.prepareTab = "Filament";
    a.show("Prepare", false);
    render("filament");
    Rect target = bounds(find(a.workspace, "Filament temperature"));
    Assert.assertTrue(target.contains(bounds(find(a.workspace, "Heats before loading or unloading."))));
    Assert.assertEquals(1, ((TextView) find(a.workspace,
        "Heats before loading or unloading.")).getLineCount());
    a.obj("extruder").put("temperature", 120).put("target", 200);
    a.filamentOperation = a.filamentWaiting = true;
    a.tell("Heating the nozzle for a filament change", PanelUi.AMBER);
    a.updateViews();
    render("cancelling");
    Assert.assertFalse(find(a.actionRow, "Load filament").isEnabled());
    Assert.assertTrue(find(a.workspace, "Cancel heating").isEnabled());
    a.filamentOperation = a.filamentWaiting = false;
    a.obj("extruder").put("temperature", 240).put("target", 240);
    a.notice = "";
    a.prepareTab = "Bed setup";
    a.show("Prepare", false);
    render("calibration");
    a.obj("manual_probe").put("is_active", true).put("z_position", .125);
    a.obj("y_axis_z_offset").put("calibration_point", 1);
    a.show("Prepare", false);
    render("paper");
    a.obj("manual_probe").put("is_active", false);
    a.show("Home", false);
    View root = a.findViewById(android.R.id.content);
    java.util.ArrayList<View> matches = new java.util.ArrayList<>();
    root.findViewsWithText(
        matches, "Set nozzle temperature", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
    Assert.assertEquals(1, matches.size());
    Assert.assertTrue(matches.get(0).performClick());
    Assert.assertTrue(a.activeDialog.isShowing());
    renderSheet("editor");
    View picker = a.activeDialog.getWindow().getDecorView();
    SeekBar slider = (SeekBar) find(picker, "Nozzle temperature slider");
    Assert.assertTrue(slider.getHeight() >= a.p.dp(48));
    tap(slider, slider.getWidth() * .25f, slider.getHeight() / 2f,
        slider.getWidth() / 2f, slider.getHeight() / 2f);
    Assert.assertEquals(200, slider.getProgress());
    Assert.assertNotNull(find(picker, "Set 200°"));
    Assert.assertEquals(240, a.obj("extruder").getDouble("target"), 0);
    Assert.assertTrue(find(picker, "Off").performClick());
    Assert.assertNotNull(find(picker, "Set 0°"));
    Assert.assertFalse(find(picker, "−1°").isEnabled());
    Assert.assertTrue(find(picker, "200°").performClick());
    Assert.assertNotNull(find(picker, "Set 200°"));
    Assert.assertTrue(find(picker, "+1°").performClick());
    Assert.assertNotNull(find(picker, "Set 201°"));
    Assert.assertFalse(a.commandBusy);
    Assert.assertTrue(find(picker, "Custom target").performClick());
    Assert.assertTrue(find(a.activeDialog.getWindow().getDecorView(), "Cancel").performClick());
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Assert.assertNotNull(find(a.activeDialog.getWindow().getDecorView(), "Set 201°"));
    for (int right : new int[] {132, 106}) {
      WindowInsets insets = new WindowInsets.Builder()
          .setInsets(WindowInsets.Type.systemBars(), Insets.of(238 - right, 0, right, 48)).build();
      a.getWindow().getDecorView().dispatchApplyWindowInsets(insets);
      WindowManager.LayoutParams params = a.activeDialog.getWindow().getAttributes();
      int gap = a.p.dp(PanelUi.GUTTER);
      int safe = a.getWindowManager().getCurrentWindowMetrics().getBounds().width() - 2 * (132 + gap);
      Assert.assertEquals(132 + gap + Math.round((safe + gap) / 5f), params.x);
      Assert.assertTrue(params.x + params.width <= a.getWindowManager().getCurrentWindowMetrics()
          .getBounds().width() - (238 - right));
    }
    View decor = a.getWindow().getDecorView();
    int bottom = a.getWindowManager().getCurrentWindowMetrics().getBounds().height();
    for (Rect bounds : new Rect[] {null, new Rect(0, bottom - 142, 132, bottom - 10)}) {
      decor.dispatchApplyWindowInsets(new WindowInsets.Builder()
          .setDisplayCutout(new DisplayCutout(Insets.of(132, 0, 0, 0), bounds, null, null, null))
          .setInsets(WindowInsets.Type.displayCutout(), Insets.of(132, 0, 0, 0))
          .build());
      Assert.assertEquals("Camera " + bounds + " at height " + bottom, 132, decor.getPaddingLeft());
      Assert.assertEquals(132, decor.getPaddingRight());
    }
    testWheel();
  }

  void testWheel() {
    int[] taps = new int[5];
    Button[] keys = new Button[5];
    for (int i = 0; i < keys.length; i++) {
      int slot = i;
      keys[i] = a.p.quietButton("test", null, () -> taps[slot]++);
    }
    View pad = a.p.motionPad(keys[0], keys[1], keys[2], keys[3], keys[4]);
    pad.layout(0, 0, 320, 320);
    // Home to right, across a diagonal and on the separator itself must do nothing.
    tap(pad, 215, 160, 232, 160);
    tap(pad, 230, 100, 220, 90);
    tap(pad, 222, 160, 222, 160);
    Assert.assertArrayEquals(new int[5], taps);
    tap(pad, 160, 160, 160, 160);
    tap(pad, 260, 160, 260, 160);
    Assert.assertArrayEquals(new int[] {0, 1, 0, 0, 1}, taps);
  }

  void tap(View pad, float x, float y, float endX, float endY) {
    MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0);
    MotionEvent up = MotionEvent.obtain(0, 50, MotionEvent.ACTION_UP, endX, endY, 0);
    if (pad.dispatchTouchEvent(down)) pad.dispatchTouchEvent(up);
    down.recycle();
    up.recycle();
  }

  void layoutPage() {
    a.panel.measure(View.MeasureSpec.makeMeasureSpec(1582, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(774, View.MeasureSpec.EXACTLY));
    a.panel.layout(0, 0, 1582, 774);
  }

  // Sample the native animator and view layers without a device or wall-clock timing.
  float selectedCenter() {
    for (int i = 0; i < a.navigationRail.getChildCount(); i++) {
      View item = a.navigationRail.getChildAt(i);
      if (item.isSelected()) return (item.getTop() + item.getBottom()) / 2f;
    }
    throw new AssertionError("No active tab");
  }

  void sampleMotion(String name, Runnable navigate) throws Exception {
    layoutPage();
    View old = a.panel.body;
    View rail = a.navigationRail, status = a.panel.status, stop = a.emergencyButton;
    View nozzle = find(status, "Set nozzle temperature"), bed = find(status, "Set bed temperature");
    Rect nozzleStart = bounds(nozzle), bedStart = bounds(bed);
    float origin = selectedCenter();
    View shared = old.findViewWithTag("manual-feed");
    Rect start = shared == null ? null : bounds(shared);
    navigate.run();
    layoutPage();
    PanelPage page = a.panel;
    Assert.assertTrue(name + " did not animate", page.moving());
    Assert.assertTrue(name + " started=" + page.motion.isStarted() + " width=" + page.body.getWidth(),
        page.body.getTranslationX() != 0 || page.body.getTranslationY() != 0);
    Assert.assertEquals(1f, old.getAlpha(), 0f);
    Assert.assertSame(rail, a.navigationRail);
    Assert.assertSame(status, page.status);
    Assert.assertSame(stop, a.emergencyButton);
    Assert.assertSame(nozzle, find(status, "Set nozzle temperature"));
    Assert.assertSame(bed, find(status, "Set bed temperature"));
    float delta = selectedCenter() - origin;
    View destination = page.body.findViewWithTag("manual-feed");
    if (delta == 0) {
      Assert.assertNotNull(shared);
      Assert.assertNotNull(destination);
      Assert.assertEquals(View.INVISIBLE, destination.getVisibility());
    }
    Files.createDirectories(Paths.get("motion"));
    Bitmap frame = Bitmap.createBitmap(1212, 540, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(frame);
    Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    for (int i = 0; i <= 15; i++) {
      page.motion.setCurrentFraction(i / 15f);
      Assert.assertEquals(nozzleStart, bounds(nozzle));
      Assert.assertEquals(bedStart, bounds(bed));
      Assert.assertEquals(firstStop, bounds(stop));
      Assert.assertEquals(firstNavigation, bounds(rail));
      Assert.assertTrue(a.emergencyButton.isEnabled());
      Assert.assertEquals(1f, page.status.getAlpha(), 0f);
      Assert.assertEquals(0f, a.actionRow.getTranslationY(), 0f);
      Assert.assertEquals(0f, a.actionRow.getTranslationX(), 0f);
      float t = (Float) page.motion.getAnimatedValue();
      float marker = page.indicator.getTranslationY() + page.indicator.getHeight() / 2f;
      Assert.assertEquals(name + " marker", origin + delta * t, marker, .01f);
      if (delta != 0) {
        // The page enters from the same side as the selected tab.
        float travel = -Math.signum(delta) * (page.deck.getHeight() + a.p.dp(PanelUi.GUTTER));
        Assert.assertEquals(name + " outgoing", travel * t, old.getTranslationY(), .01f);
        Assert.assertEquals(name + " incoming", travel * (t - 1), page.body.getTranslationY(), .01f);
        Assert.assertEquals(0f, old.getTranslationX(), 0f);
        Assert.assertEquals(0f, page.body.getTranslationX(), 0f);
      } else {
        Assert.assertEquals(0f, old.getTranslationY(), 0f);
        Assert.assertEquals(0f, page.body.getTranslationY(), 0f);
        Rect end = bounds(destination);
        Assert.assertEquals(start.left - page.deck.getLeft() - page.getPaddingLeft()
            + (end.left - start.left) * t, shared.getLeft(), 1f);
        Assert.assertEquals(start.width() + (end.width() - start.width()) * t, shared.getWidth(), 1f);
        Assert.assertEquals(start.left + old.getTranslationX(), end.left + page.body.getTranslationX(), 1f);
        Assert.assertEquals(1f, shared.getAlpha(), 0f);
        Assert.assertTrue(Math.min(page.body.getAlpha(), old.getAlpha()) < .15f);
      }
      frame.eraseColor(Color.TRANSPARENT);
      pen.setColor(Color.BLACK);
      canvas.drawRoundRect(0, 0, 1212, 540, 69, 69, pen);
      canvas.save();
      canvas.translate(87, 0);
      canvas.scale(.65625f, .65625f);
      page.draw(canvas);
      canvas.restore();
      int visible = 0;
      for (int y = 25; y < 485; y += 6)
        for (int x = 185; x < 895; x += 6)
          if (Color.red(frame.getPixel(x, y)) > 12) visible++;
      Assert.assertTrue(name + " blank center at frame " + i, visible > 150);
      pen.setColor(0xffbbbbbb);
      canvas.drawRoundRect(535, 522, 677, 527, 3, 3, pen);
      try (FileOutputStream out = new FileOutputStream("motion/" + name + i + ".png")) {
        frame.compress(Bitmap.CompressFormat.PNG, 100, out);
      }
    }
    frame.recycle();
    page.motion.end();
    Assert.assertFalse(page.moving());
    Assert.assertNull(old.getParent());
    Assert.assertEquals(1, page.deck.getChildCount());
    if (destination != null) Assert.assertEquals(View.VISIBLE, destination.getVisibility());
    Assert.assertEquals(1f, page.body.getAlpha(), 0f);
    Assert.assertEquals(0f, page.body.getTranslationX(), 0f);
    Assert.assertEquals(0f, page.body.getTranslationY(), 0f);
  }

  void checkMotion() throws Exception {
    // Only enable the activity's navigation path. Do not call onResume or start polling.
    a.resumed = true;
    sampleMotion("load", () -> find(a.actionRow, "Filament").performClick());
    sampleMotion("move", () -> find(a.workspace, "Move").performClick());
    sampleMotion("home", () -> find(a.navigationRail, "Open Home").performClick());
    sampleMotion("prepare", () -> find(a.navigationRail, "Open Prepare").performClick());
    sampleMotion("material", () -> find(a.workspace, "Filament").performClick());
    sampleMotion("return", () -> find(a.navigationRail, "Open Home").performClick());
    sampleMotion("more", () -> find(a.navigationRail, "Open More").performClick());
    sampleMotion("camera", () -> find(a.navigationRail, "Open Camera").performClick());
    sampleMotion("files", () -> find(a.navigationRail, "Open Files").performClick());
    sampleMotion("top", () -> find(a.navigationRail, "Open Home").performClick());
    a.show("Files");
    layoutPage();
    View interrupted = a.panel.body;
    Assert.assertTrue(a.panel.moving());
    a.show("More");
    layoutPage();
    Assert.assertTrue(a.panel.moving());
    a.panel.finishMotion();
    Assert.assertNull(interrupted.getParent());
    java.lang.reflect.Method scale = android.animation.ValueAnimator.class
        .getDeclaredMethod("setDurationScale", float.class);
    float prior = android.animation.ValueAnimator.getDurationScale();
    try {
      scale.invoke(null, 0f);
      a.show("Home");
      layoutPage();
      Assert.assertFalse(a.panel.moving());
      Assert.assertEquals(1f, a.panel.body.getAlpha(), 0f);
    } finally {
      scale.invoke(null, prior);
      a.resumed = false;
    }
  }

  void renderSheet(String name) throws Exception {
    View view = ((ViewGroup) a.activeDialog.findViewById(android.R.id.content)).getChildAt(0);
    int width = a.p.dp(Math.min(a.sheetWidthDp, 520));
    view.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(792, View.MeasureSpec.AT_MOST));
    view.layout(0, 0, width, view.getMeasuredHeight());
    scan(view, name);
    Bitmap b = Bitmap.createBitmap(width, view.getHeight(), Bitmap.Config.ARGB_8888);
    b.eraseColor(PanelUi.SURFACE);
    view.draw(new Canvas(b));
    try (FileOutputStream out = new FileOutputStream(name + ".png")) {
      b.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
  }
}
