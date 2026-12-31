package dev.leo.voronpanel;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Small native component system for the landscape printer console. */
final class PanelUi {
  // Mint marks primary actions and selection. The black edge blends into the camera cutout.
  static final int BG = 0xff000000,
      SURFACE = 0xff121417,
      RAISED = 0xff202327,
      EDGE = 0xff303338,
      LINE = 0xff474b52,
      TEXT = 0xfff7f8fa,
      MUTED = 0xffb1b6bf,
      ACCENT = 0xff7ee6be,
      ACCENT_BG = 0xff32363c,
      ACCENT_LINE = 0xff8d939b,
      GOOD = ACCENT,
      DANGER = 0xffff9996,
      DANGER_BG = 0xff361316,
      DANGER_LINE = 0xffa64547,
      AMBER = 0xffffc67c,
      DISABLED = 0xff81868e;
  static final int RIPPLE = 0x33a8b9cf;
  static final int SETTING = 5;
  static final int GUTTER = 8,
      CONTROL_RADIUS = 12,
      CARD_INSET = 12,
      SHEET_INSET = 16,
      SHEET_RADIUS = CONTROL_RADIUS + SHEET_INSET;
  final Context context;

  PanelUi(Context c) {
    context = c;
  }

  static boolean motionEnabled() {
    return android.animation.ValueAnimator.areAnimatorsEnabled();
  }

  int dp(float n) {
    return Math.round(n * context.getResources().getDisplayMetrics().density);
  }

  LinearLayout col() {
    LinearLayout v = new LinearLayout(context);
    v.setOrientation(LinearLayout.VERTICAL);
    return v;
  }

  LinearLayout row() {
    LinearLayout v = new LinearLayout(context);
    v.setOrientation(LinearLayout.HORIZONTAL);
    // Centered rows do not use baseline alignment. Avoid the extra speculative
    // measurement pass, which multiplies through nested weighted controls.
    v.setBaselineAligned(false);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  // Adjacent spans share one gutter. Round cumulative edges, never individual
  // column widths, so the outer edges stay flush even at fractional densities.
  static int boundary(int width, int gap, int span, int total) {
    return Math.round((width + gap) * (float) span / total);
  }

  LinearLayout grid(int... spans) {
    int gap = dp(GUTTER);
    LinearLayout row = new LinearLayout(context) {
      @Override protected void onMeasure(int width, int height) {
        int total = 0, used = 0, start = 0;
        for (int span : spans) total += span;
        for (int i = 0; i < getChildCount(); i++) {
          used += spans[i];
          int end = boundary(MeasureSpec.getSize(width), gap, used, total);
          LayoutParams lp = (LayoutParams) getChildAt(i).getLayoutParams();
          lp.height = LayoutParams.MATCH_PARENT;
          lp.leftMargin = i == 0 ? 0 : gap;
          lp.width = end - start - gap;
          start = end;
        }
        super.onMeasure(width, height);
      }
    };
    row.setBaselineAligned(false);
    row.setOrientation(LinearLayout.HORIZONTAL);
    return row;
  }

  // Software bitmap renders do not implement Android's hardware outline clip.
  LinearLayout roundedColumn() {
    LinearLayout v = new LinearLayout(context) {
      final Path clip = new Path();
      @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        clip.reset();
        clip.addRoundRect(0, 0, w, h, dp(CONTROL_RADIUS), dp(CONTROL_RADIUS), Path.Direction.CW);
      }
      @Override protected void dispatchDraw(Canvas canvas) {
        int save = canvas.save();
        if (!canvas.isHardwareAccelerated()) canvas.clipPath(clip);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(save);
      }
    };
    v.setOrientation(LinearLayout.VERTICAL);
    v.setBackground(shape(SURFACE, CONTROL_RADIUS));
    v.setClipToOutline(true);
    return v;
  }

  TextView text(String value, int size, int color) {
    TextView v = new QuietText(context);
    v.setText(value);
    v.setTextSize(size);
    v.setTextColor(color);
    v.setGravity(Gravity.CENTER_VERTICAL);
    v.setIncludeFontPadding(false);
    v.setFontFeatureSettings("tnum");
    return v;
  }

  TextView label(String value) {
    TextView v = text(value, 12, MUTED);
    v.setLetterSpacing(.07f);
    v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    return v;
  }

  TextView heading(String value) {
    TextView v = text(value, 20, TEXT);
    v.setLetterSpacing(-.025f);
    v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    return v;
  }

  GradientDrawable shape(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  GradientDrawable outline(int color) {
    GradientDrawable d = shape(color, CONTROL_RADIUS);
    d.setStroke(dp(1), LINE);
    return d;
  }

  void pad(View v, int x, int y) {
    v.setPadding(dp(x), dp(y), dp(x), dp(y));
  }

  void gap(LinearLayout parent, int n) {
    View v = new View(context);
    parent.addView(v, new LinearLayout.LayoutParams(dp(n), dp(n)));
  }

  // A hairline in the existing gutter keeps the touch geometry unchanged.
  void divider(LinearLayout parent, int gap, int inset) {
    View line = new View(context);
    line.setBackgroundColor(EDGE);
    int space = dp(gap) - 1;
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 1);
    lp.setMargins(dp(inset), space / 2, dp(inset), space - space / 2);
    parent.addView(line, lp);
  }

  void verticalRule(LinearLayout row, int gutter) {
    View line = new View(context);
    line.setBackgroundColor(EDGE);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(1, -1);
    lp.setMargins(dp(gutter), dp(10), dp(gutter), dp(10));
    row.addView(line, lp);
  }

  void rule(LinearLayout parent) {
    View v = new View(context);
    v.setBackgroundColor(LINE);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
    lp.setMargins(0, dp(10), 0, dp(10));
    parent.addView(v, lp);
  }

  Button button(String title, String icon, int style, Runnable click) {
    Button v = button(title, icon, style);
    v.setOnClickListener(view -> click.run());
    return v;
  }

  Button button(String title, String icon, int style) {
    Button v = new QuietButton(context);
    v.setAllCaps(false);
    v.setText(title);
    v.setTextSize(14);
    v.setIncludeFontPadding(false);
    v.setFontFeatureSettings("tnum");
    v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    v.setGravity(Gravity.CENTER);
    v.setMinWidth(0);
    v.setMinimumWidth(0);
    v.setMinHeight(dp(48));
    v.setMinimumHeight(dp(48));
    v.setStateListAnimator(null);
    v.setElevation(0);
    pad(v, 12, 8);
    int ink = style == 1 ? BG : style == 2 ? DANGER : style == 3 ? ACCENT : TEXT;
    v.setTextColor(ink(ink));
    v.setBackground(buttonBackground(style));
    if (icon != null) {
      Icon d = new Icon(context, icon, ink);
      d.setBounds(0, 0, dp(24), dp(24));
      v.setCompoundDrawables(d, null, null, null);
      v.setCompoundDrawablePadding(dp(8));
    }
    return v;
  }

  ColorStateList ink(int color) {
    return new ColorStateList(
        new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
        new int[] {DISABLED, color});
  }

  GradientDrawable controlShape(int fill, int border) {
    GradientDrawable d = shape(fill, CONTROL_RADIUS);
    if (border != 0) d.setStroke(dp(1), border);
    return d;
  }

  // The two halves of a distance/speed selector have independent ripples.
  Drawable pairedSetting(boolean first) {
    float outer = dp(CONTROL_RADIUS), inner = dp(3);
    float a = first ? outer : inner, b = first ? inner : outer;
    float[] corners = {a, a, b, b, b, b, a, a};
    GradientDrawable normal = outline(SURFACE);
    normal.setCornerRadii(corners);
    GradientDrawable focused = controlShape(SURFACE, ACCENT);
    focused.setCornerRadii(corners);
    StateListDrawable content = new StateListDrawable();
    content.addState(new int[] {android.R.attr.state_focused}, focused);
    content.addState(new int[] {}, normal);
    return new RippleDrawable(ColorStateList.valueOf(RIPPLE), content, null);
  }

  Drawable buttonBackground(int style) {
    int fill =
        style == 1 ? ACCENT : style == 2 ? DANGER_BG : style == 3 ? ACCENT_BG : style == 4 ? Color.TRANSPARENT : style == SETTING ? SURFACE : RAISED;
    int border =
        style == 2 ? DANGER_LINE : style == 3 ? ACCENT_LINE : style == SETTING ? LINE : style == 0 ? EDGE : 0;
    StateListDrawable content = new StateListDrawable();
    content.addState(new int[] {-android.R.attr.state_enabled},
        style == 4 ? controlShape(Color.TRANSPARENT, 0) : controlShape(SURFACE, EDGE));
    content.addState(new int[] {android.R.attr.state_focused}, controlShape(fill, ACCENT));
    content.addState(new int[] {}, controlShape(fill, border));
    return new RippleDrawable(
        ColorStateList.valueOf(RIPPLE), content, shape(Color.WHITE, CONTROL_RADIUS));
  }

  void weighted(LinearLayout parent, View v, int height) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height < 0 ? height : dp(height), 1);
    // Keep gutters between controls only.
    if (parent.getChildCount() > 0) lp.leftMargin = dp(GUTTER);
    parent.addView(v, lp);
  }

  LinearLayout panel() {
    LinearLayout v = col();
    pad(v, CARD_INSET, CARD_INSET);
    return v;
  }

  View navigation(String title, String icon, Runnable action) {
    LinearLayout item = col();
    item.setGravity(Gravity.CENTER);
    item.setMinimumHeight(dp(56));
    item.setMinimumWidth(dp(48));
    item.setBackground(buttonBackground(4));
    ImageView image = new ImageView(context);
    image.setDuplicateParentStateEnabled(true);
    image.setImageDrawable(new Icon(context, icon, MUTED));
    image.setScaleType(ImageView.ScaleType.CENTER);
    item.addView(image, new LinearLayout.LayoutParams(dp(50), dp(32)));
    TextView label = text(title, 12, MUTED);
    label.setDuplicateParentStateEnabled(true);
    label.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(20));
    lp.topMargin = dp(2);
    item.addView(label, lp);
    item.setContentDescription("Open " + title);
    item.setOnClickListener(v -> action.run());
    return item;
  }

  void selectTab(LinearLayout rail, int index) {
    for (int i = 0; i < rail.getChildCount(); i++) {
      LinearLayout item = (LinearLayout) rail.getChildAt(i);
      boolean active = i == index;
      if (item.isSelected() == active) continue;
      item.setSelected(active);
      int color = active ? ACCENT : MUTED;
      ((Icon) ((ImageView) item.getChildAt(0)).getDrawable()).setInk(color);
      TextView label = (TextView) item.getChildAt(1);
      label.setTextColor(ink(color));
      label.setTypeface(Typeface.create("sans-serif", active ? Typeface.BOLD : Typeface.NORMAL));
    }
  }

  Button quietButton(String title, String icon, Runnable action) {
    return button(title, icon, 4, action);
  }

  Button parameterButton(String title, String icon, Runnable action) {
    Button button = quietButton(title, icon, action);
    pad(button, 4, 4);
    if (icon != null) {
      Icon mark = (Icon) button.getCompoundDrawables()[0];
      mark.setBounds(0, 0, dp(16), dp(16));
      mark.setInk(MUTED);
      if ("edit".equals(icon)) button.setCompoundDrawables(null, null, mark, null);
      else button.setCompoundDrawables(mark, null, null, null);
    }
    button.setTextSize(14);
    return button;
  }

  View motionPad(Button up, Button right, Button down, Button left, Button home) {
    FrameLayout wheel = new FrameLayout(context) {
      final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
      View touchTarget;
      float touchX, touchY;
      { setWillNotDraw(false); }
      @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight()), x = getWidth()/2f, y = getHeight()/2f;
        float radius = size/2f - dp(1), hub = size*.19f;
        // Radial divisions coincide with the four touch sectors below.
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 4; i++) {
          paint.setColor(getChildAt(i).isPressed() ? LINE : RAISED);
          canvas.drawArc(x-radius, y-radius, x+radius, y+radius, -134 + i*90, 88, true, paint);
        }
        paint.setColor(BG);
        canvas.drawCircle(x, y, hub + dp(2), paint);
        paint.setColor(home.isPressed() ? LINE : SURFACE);
        canvas.drawCircle(x, y, hub, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1, dp(.7f)));
        paint.setColor(ACCENT_LINE);
        canvas.drawCircle(x, y, hub, paint);
        paint.setColor(LINE);
        canvas.drawCircle(x, y, radius, paint);
      }
      @Override public boolean onInterceptTouchEvent(MotionEvent event) { return true; }
      View sector(MotionEvent event) {
        float x = event.getX()-getWidth()/2f, y = event.getY()-getHeight()/2f;
        float size = Math.min(getWidth(), getHeight()), distance = (float)Math.hypot(x,y);
        if (distance < size*.19f) return home;
        // The drawn separators are deliberately inactive.
        if (distance < size*.19f + dp(2) || distance > size/2f - dp(1)
            || Math.abs(Math.abs(x)-Math.abs(y)) < dp(2)) return null;
        return Math.abs(x) > Math.abs(y) ? (x > 0 ? right : left) : (y > 0 ? down : up);
      }
      @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
          touchTarget = sector(event);
          if (touchTarget == null || !touchTarget.isEnabled()) {
            touchTarget = null;
            return false;
          }
          touchX = event.getX(); touchY = event.getY();
          touchTarget.setPressed(true);
        } else if (touchTarget != null) {
          boolean cancel = action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1
              || touchTarget != sector(event) || !touchTarget.isEnabled()
              || Math.hypot(event.getX()-touchX,event.getY()-touchY) > dp(24);
          if (cancel || action == MotionEvent.ACTION_UP) {
            View target = touchTarget;
            touchTarget = null;
            target.setPressed(false);
            if (!cancel) target.performClick();
          }
        }
        invalidate();
        return true;
      }
      @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int size = Math.min(getWidth(), getHeight()), cx = getWidth()/2, cy = getHeight()/2;
        int target = Math.max(dp(48), (int)(size*.32f)), reach = (int)(size*.32f);
        int[][] centers = {{cx,cy-reach},{cx+reach,cy},{cx,cy+reach},{cx-reach,cy},{cx,cy}};
        for(int i=0;i<5;i++) {
          View child=getChildAt(i);
          child.layout(centers[i][0]-target/2,centers[i][1]-target/2,
              centers[i][0]+target/2,centers[i][1]+target/2);
        }
      }
    };
    for (Button button : new Button[] {up, right, down, left, home}) {
      pad(button, 2, 2);
      button.setTextSize(button == home ? 12 : 15);
      button.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
          shape(Color.TRANSPARENT, 100), shape(Color.WHITE, 100)));
      wheel.addView(button, new FrameLayout.LayoutParams(dp(64), dp(64)));
    }
    return wheel;
  }

  // Polling must not invalidate an unchanged accessibility tree or repaint idle text.
  static final class QuietText extends TextView {
    QuietText(Context context) {
      super(context);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
      if (!TextUtils.equals(getText(), text)) super.setText(text, type);
    }
  }

  static final class QuietButton extends Button {
    final Rect textInk = new Rect();
    QuietButton(Context context) {
      super(context);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
      if (!TextUtils.equals(getText(), text)) super.setText(text, type);
    }

    @Override protected void onDraw(Canvas canvas) {
      Drawable[] icons = getCompoundDrawables();
      Drawable icon = icons[0] != null ? icons[0] : icons[2] != null ? icons[2] : icons[1] != null ? icons[1] : icons[3];
      android.text.Layout layout = getLayout();
      if (icon == null || layout == null) { super.onDraw(canvas); return; }
      // Center visible artwork and the native text layout, not its padded SVG
      // viewport or TextView's independently centered compound drawable slot.
      RectF ink = icon instanceof Icon ? ((Icon) icon).inkBounds() : new RectF(icon.getBounds());
      boolean text = TextUtils.getTrimmedLength(getText()) > 0;
      float left = Float.MAX_VALUE, right = -Float.MAX_VALUE;
      if (text) for (int i=0;i<layout.getLineCount();i++) {
        left = Math.min(left, layout.getLineLeft(i));
        right = Math.max(right, layout.getLineRight(i));
      }
      float textTop = 0, textBottom = text ? layout.getHeight() : 0;
      if (text && !(getText() instanceof android.text.Spanned)) {
        textTop = Float.MAX_VALUE;
        textBottom = -Float.MAX_VALUE;
        for (int i = 0; i < layout.getLineCount(); i++) {
          getPaint().getTextBounds(getText(), layout.getLineStart(i), layout.getLineEnd(i), textInk);
          textTop = Math.min(textTop, layout.getLineBaseline(i) + textInk.top);
          textBottom = Math.max(textBottom, layout.getLineBaseline(i) + textInk.bottom);
        }
      }
      float tw = text ? right-left : 0, th = textBottom-textTop;
      float gap = text ? getCompoundDrawablePadding() : 0;
      float cx = (getPaddingLeft()+getWidth()-getPaddingRight())/2f;
      float cy = (getPaddingTop()+getHeight()-getPaddingBottom())/2f;
      float x, y, tx, ty;
      if (icons[0] != null || icons[2] != null) {
        float width = ink.width()+gap+tw;
        int align = Gravity.getAbsoluteGravity(getGravity(), getLayoutDirection())
            & Gravity.HORIZONTAL_GRAVITY_MASK;
        float start = align == Gravity.LEFT ? getPaddingLeft()
            : align == Gravity.RIGHT ? getWidth()-getPaddingRight()-width : cx-width/2f;
        x = icons[0] != null ? start : start+tw+gap;
        y = cy-ink.height()/2f;
        tx = icons[0] != null ? start+ink.width()+gap : start;
        ty = cy-th/2f-textTop;
      } else {
        x = cx-ink.width()/2f;
        y = cy-(ink.height()+gap+th)/2f;
        tx = cx-tw/2f;
        ty = y+ink.height()+gap-textTop;
        if (icons[3] != null) {
          ty = y - textTop;
          y += th + gap;
        }
      }
      canvas.save();
      canvas.translate(x-ink.left, y-ink.top);
      icon.draw(canvas);
      canvas.restore();
      if (text) {
        int color = getPaint().getColor();
        getPaint().setColor(getCurrentTextColor());
        canvas.save();
        canvas.translate(tx-left, ty);
        layout.draw(canvas);
        canvas.restore();
        getPaint().setColor(color);
      }
    }

  }

  static void selection(Button button, boolean selected, PanelUi ui) {
    if (Boolean.valueOf(selected).equals(button.getTag())) return;
    button.setTag(selected);
    button.setSelected(selected);
    int ink = selected ? ACCENT : MUTED;
    button.setTextColor(ui.ink(ink));
    button.setBackground(ui.buttonBackground(selected ? 3 : 0));
    for (Drawable drawable : button.getCompoundDrawables()) {
      if (drawable instanceof Icon) ((Icon) drawable).setInk(ink);
    }
  }

  /** Pinned Material Symbols; Android owns path rendering and state tinting. */
  static final class Icon extends Drawable {
    final Drawable vector;
    final int intrinsicSize;
    final float[] artwork;
    int baseColor;

    Icon(Context context, String name, int color) {
      int resource = context.getResources().getIdentifier("panel_" + name, "drawable", context.getPackageName());
      if (resource == 0) throw new IllegalArgumentException("Missing panel icon: " + name);
      vector = context.getDrawable(resource).mutate();
      artwork = IconMetrics.bounds(name);
      intrinsicSize = Math.round(24 * context.getResources().getDisplayMetrics().density);
      baseColor = color;
      vector.setTint(color);
    }

    RectF inkBounds() {
      Rect b = getBounds();
      return new RectF(b.left+artwork[0]*b.width(), b.top+artwork[1]*b.height(),
          b.left+artwork[2]*b.width(), b.top+artwork[3]*b.height());
    }
    @Override public boolean isStateful() { return true; }
    @Override protected boolean onStateChange(int[] states) {
      boolean enabled = states.length == 0;
      for (int state : states) if (state == android.R.attr.state_enabled) enabled = true;
      vector.setTint(enabled ? baseColor : DISABLED);
      invalidateSelf();
      return true;
    }
    void setInk(int color) { baseColor = color; onStateChange(getState()); }
    @Override protected void onBoundsChange(Rect bounds) { vector.setBounds(bounds); }
    @Override public void draw(Canvas canvas) { vector.draw(canvas); }
    @Override public void setAlpha(int alpha) { vector.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { vector.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return intrinsicSize; }
    @Override public int getIntrinsicHeight() { return intrinsicSize; }
  }
}
