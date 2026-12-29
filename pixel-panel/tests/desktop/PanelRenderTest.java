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

  void render(String name) throws Exception {
    View view = ((ViewGroup) a.findViewById(android.R.id.content)).getChildAt(0);
    view.measure(
        View.MeasureSpec.makeMeasureSpec(1580, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY));
    view.layout(0, 0, 1580, 824);
    Bitmap b = Bitmap.createBitmap(1580, 824, Bitmap.Config.ARGB_8888);
    view.draw(new Canvas(b));
    scan(view, name);
    try (FileOutputStream out = new FileOutputStream(name + ".png")) {
      b.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
  }

  void scan(View view, String name) {
    if (view.getVisibility() != View.VISIBLE) return;
    if (view instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) view;
      for (int j = 0; j < g.getChildCount(); j++) scan(g.getChildAt(j), name);
    }
    // A persistent rounded background must belong to a control, not a group or label.
    if (!view.isClickable()
        && view.getBackground() instanceof android.graphics.drawable.GradientDrawable)
      Assert.assertEquals(
          name + " passive card on " + view,
          0f,
          ((android.graphics.drawable.GradientDrawable) view.getBackground()).getCornerRadius(),
          0f);
    if (view instanceof Button) {
      Button button = (Button) view;
      int lines = button.getText().toString().split("\n", -1).length;
      if (button.getLineCount() > lines) Assert.fail(name + " wrapped " + button.getText());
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
    a.client = new PrinterClient("http://127.0.0.1:18725", "");
    a.filesFetching = true; // Suppress file network requests, including on the Files page.
    a.seen = SystemClock.elapsedRealtime();
    a.status = new JSONObject(Files.readString(Paths.get("fixture.json")));
    a.show("Home", false);
    render("empty");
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
    a.obj("extruder").put("target", 240).put("temperature", 165);
    a.obj("heater_bed").put("target", 100).put("temperature", 50);
    a.updateViews();
    render("heating");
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
    a.lastError = "";
    a.seen = SystemClock.elapsedRealtime();
    for (String page : new String[] {"Prepare", "Files", "More", "Camera", "Connection"}) {
      a.show(page, false);
      render(page);
    }
    a.prepareTab = "Filament";
    a.show("Prepare", false);
    render("filament");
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
  }

  void renderSheet(String name) throws Exception {
    View view = ((ViewGroup) a.activeDialog.findViewById(android.R.id.content)).getChildAt(0);
    view.measure(
        View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(792, View.MeasureSpec.AT_MOST));
    view.layout(0, 0, 720, view.getMeasuredHeight());
    scan(view, name);
    Bitmap b = Bitmap.createBitmap(720, view.getHeight(), Bitmap.Config.ARGB_8888);
    b.eraseColor(PanelUi.SURFACE);
    view.draw(new Canvas(b));
    try (FileOutputStream out = new FileOutputStream(name + ".png")) {
      b.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
  }
}
