package dev.leo.voronpanel;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.util.Random;

/** Static model stage. No animation loop or work on printer status updates. */
final class PlateView extends View {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final RectF destination = new RectF();
  private final float dp = getResources().getDisplayMetrics().density;
  private final Random stars = new Random();
  private Bitmap model;
  private Shader sky;

  PlateView(Context context) {
    super(context);
    setContentDescription("Model preview");
  }

  void setModel(Bitmap bitmap) {
    model = bitmap;
    invalidate();
  }

  // Retain shading under the contour lines. File details use the original bitmap.
  // Called on the file worker only for the plate visible on Home.
  static Bitmap contours(Bitmap source) {
    int w = source.getWidth(), h = source.getHeight();
    if (w < 3 || h < 3 || (long) w * h > 512 * 512) return source;
    int[] pixels = new int[w * h];
    source.getPixels(pixels, 0, w, 0, 0, w, h);
    int corner = pixels[0];
    boolean flat =
        corner == pixels[w - 1] && corner == pixels[w * (h - 1)] && corner == pixels[w * h - 1];
    int[] tones = new int[pixels.length];
    int visible = 0;
    for (int i = 0; i < pixels.length; i++) {
      int c = pixels[i];
      if (Color.alpha(c) < 24 || (flat && c == corner)) continue;
      tones[i] = 22 + (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 48;
      visible++;
    }
    if (visible == 0) return source;
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        int i = y * w + x, tone = tones[i];
        if (tone == 0) {
          pixels[i] = Color.TRANSPARENT;
          continue;
        }
        int dx = tones[Math.min(x + 1, w - 1) + y * w] - tones[Math.max(0, x - 1) + y * w];
        int dy = tones[x + Math.min(y + 1, h - 1) * w] - tones[x + Math.max(0, y - 1) * w];
        int ink = Math.min(248, tone + 10 * (Math.abs(dx) + Math.abs(dy)));
        pixels[i] = Color.argb(Color.alpha(pixels[i]), ink, ink + 2, ink + 5);
      }
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldW, int oldH) {
    if (w > 0 && h > 0)
      sky =
          new RadialGradient(
              .47f * w,
              .55f * h,
              .62f * Math.max(w, h),
              0xff202328,
              0xff090a0c,
              Shader.TileMode.CLAMP);
  }

  @Override
  protected void onDraw(Canvas canvas) {
    float w = getWidth(), h = getHeight();
    if (w == 0 || h == 0) return;
    paint.setColor(Color.WHITE);
    paint.setShader(sky);
    canvas.drawPaint(paint);
    paint.setShader(null);
    stars.setSeed(42);
    for (int i = 0; i < 145; i++) {
      float x = stars.nextFloat() * w, y = stars.nextFloat() * h;
      float r = stars.nextFloat();
      paint.setColor(0x38ffffff);
      if (r > .965f) canvas.drawCircle(x, y, 2 * dp, paint);
      paint.setColor(Color.argb((int) (40 + 170 * r), 240, 245, 255));
      canvas.drawCircle(x, y, dp * (.2f + .5f * r * r), paint);
    }
    // Orthographic grid, independent of the real machine coordinates.
    float span = Math.min(w * .46f, h * .43f);
    canvas.save();
    canvas.translate(w / 2, h * .74f);
    paint.setStrokeWidth(.5f * dp);
    for (int i = -6; i <= 6; i++) {
      paint.setColor(Math.abs(i) == 6 ? 0x68ffffff : 0x2effffff);
      float a = span * (i - 6) / 12, b = span * (i + 6) / 12;
      canvas.drawLine(a, b * .4f, b, a * .4f, paint);
      canvas.drawLine(a, -b * .4f, b, -a * .4f, paint);
    }
    canvas.restore();
    if (model != null) {
      float scale = Math.min(w * .88f / model.getWidth(), h * .76f / model.getHeight());
      float x = model.getWidth() * scale / 2, y = model.getHeight() * scale / 2;
      destination.set(w / 2 - x, h * .5f - y, w / 2 + x, h * .5f + y);
      paint.setColor(Color.WHITE);
      canvas.drawBitmap(model, null, destination, paint);
    } else {
      drawPrinter(canvas, w / 2, h * .74f, span);
    }
  }

  // Empty printer when the slicer provided no preview.
  private void drawPrinter(Canvas canvas, float x, float y, float span) {
    canvas.save();
    canvas.translate(x, y);
    canvas.scale(span / 100, span / 100);
    paint.setStrokeWidth(1);
    paint.setColor(0xffa7afb8);
    for (int i = -1; i <= 1; i++) {
      float top = i == 0 ? -34 : 0;
      canvas.drawLine(i * 85, top, i * 85, top - 103, paint);
      canvas.drawLine(i * 81, top, i * 81, top - 103, paint);
    }
    for (int level : new int[] {-103, -99, -13, -8, 0}) {
      canvas.drawLine(-85, level, 0, level + 34, paint);
      canvas.drawLine(85, level, 0, level + 34, paint);
      canvas.drawLine(-85, level, 0, level - 34, paint);
      canvas.drawLine(85, level, 0, level - 34, paint);
    }
    canvas.drawLine(0, 34, 0, -69, paint);
    canvas.drawLine(4, 32, 4, -71, paint);
    canvas.drawLine(-42, -114, 42, -80, paint);
    canvas.drawLine(-42, -110, 42, -76, paint);
    paint.setColor(0xffe6eaef);
    paint.setStyle(Paint.Style.STROKE);
    canvas.drawRect(-12, -103, 12, -80, paint);
    canvas.drawCircle(0, -92, 8, paint);
    canvas.drawLine(0, -80, 0, -72, paint);
    paint.setStyle(Paint.Style.FILL);
    canvas.restore();
  }
}
