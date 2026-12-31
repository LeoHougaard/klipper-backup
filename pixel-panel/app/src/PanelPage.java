package dev.leo.voronpanel;

import android.animation.*;
import android.graphics.Rect;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

/** The rails live for the activity's lifetime. Only the center and its actions change. */
final class PanelPage extends FrameLayout {
  final FrameLayout deck;
  private final PanelUi ui;
  private final View indicator;
  private LinearLayout tabs;
  private int tab;
  private float startY;
  private int direction;
  private boolean horizontal;
  View status, body;
  private View outgoing;
  ValueAnimator motion;
  private View shared, destination;
  private final Rect from = new Rect(), to = new Rect();

  PanelPage(MainActivity activity, PanelUi ui) {
    super(activity);
    this.ui = ui;
    setBackgroundColor(PanelUi.BG);
    setFocusableInTouchMode(true);
    ui.pad(this, PanelUi.GUTTER, PanelUi.GUTTER);
    deck = new FrameLayout(activity) {
      @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return moving() || super.dispatchTouchEvent(event);
      }
    };
    indicator = new View(activity);
    indicator.setBackgroundColor(PanelUi.ACCENT);
    indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  void install(LinearLayout navigation, View readings, Button stop) {
    tabs = navigation;
    status = readings;
    FrameLayout left = new FrameLayout(getContext());
    left.addView(tabs, new LayoutParams(-1, -1));
    left.addView(indicator, new LayoutParams(ui.dp(2), ui.dp(28)));
    LinearLayout right = ui.col();
    right.addView(status, new LinearLayout.LayoutParams(-1, 0, 1));
    ui.gap(right, PanelUi.GUTTER);
    right.addView(stop, new LinearLayout.LayoutParams(-1, ui.dp(MainActivity.ACTION_HEIGHT)));
    LinearLayout grid = ui.grid(1, 7, 2);
    grid.addView(left);
    grid.addView(deck);
    grid.addView(right);
    addView(grid);
  }

  private float targetY() {
    View item = tabs.getChildAt(tab);
    return (item.getTop() + item.getBottom() - indicator.getHeight()) / 2f;
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    super.onLayout(changed, l, t, r, b);
    if (moving() && (outgoing.getWidth() != deck.getWidth() || outgoing.getHeight() != deck.getHeight()))
      finishMotion();
    if (!moving()) indicator.setTranslationY(targetY());
    else if (!motion.isStarted()) {
      if (shared != null) bounds(body, destination, to);
      motion.start();
    } else progress((float) motion.getAnimatedValue());
  }

  boolean moving() { return motion != null; }

  void display(View next, int index, boolean back, boolean animate) {
    finishMotion();
    View previous = body;
    startY = indicator.getTranslationY();
    horizontal = tab == index;
    direction = horizontal ? (back ? -1 : 1) : Integer.signum(index - tab);
    tab = index;
    ui.selectTab(tabs, tab);
    body = next;
    deck.addView(body, 0, new LayoutParams(-1, -1));
    if (previous == null) return;
    if (!animate || !previous.isLaidOut() || !PanelUi.motionEnabled()) {
      deck.removeView(previous);
      return;
    }
    outgoing = previous;
    outgoing.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    ((ViewGroup) outgoing).setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
    pairControls();
    motion = ValueAnimator.ofFloat(0f, 1f);
    motion.setDuration(260);
    motion.setInterpolator(new PathInterpolator(.32f, 0, .22f, 1));
    motion.addUpdateListener(a -> progress((float) a.getAnimatedValue()));
    motion.addListener(new AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(Animator a) { finishMotion(); }
    });
    requestLayout();
  }

  // The outgoing hierarchy is visual only. Lift a matching control out of it
  // and interpolate its actual bounds so labels and icons are never stretched.
  private void pairControls() {
    for (String name : new String[] {"manual-feed", "filament"}) {
      View start = outgoing.findViewWithTag(name), end = body.findViewWithTag(name);
      if (start == null || end == null) continue;
      shared = start;
      destination = end;
      bounds(outgoing, start, from);
      destination.setVisibility(INVISIBLE);
      ViewGroup parent = (ViewGroup) start.getParent();
      int slot = parent.indexOfChild(start);
      ViewGroup.LayoutParams size = start.getLayoutParams();
      parent.removeView(start);
      parent.addView(new Space(getContext()), slot, size);
      shared.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
      deck.addView(shared, new LayoutParams(from.width(), from.height()));
      break;
    }
  }

  private static void bounds(View root, View child, Rect out) {
    out.set(0, 0, child.getWidth(), child.getHeight());
    ((ViewGroup) root).offsetDescendantRectToMyCoords(child, out);
  }

  private void progress(float t) {
    indicator.setTranslationY(startY + (targetY() - startY) * t);
    // The actions belong to the same layout as their tools. Both move together.
    if (shared == null) {
      int distance = (horizontal ? deck.getWidth() : deck.getHeight()) + ui.dp(PanelUi.GUTTER);
      shift(outgoing, -direction * t * distance);
      shift(body, direction * (1 - t) * distance);
      return;
    }
    // Derive both pages' offsets from the same edge. No adjacent button can
    // drift underneath the shared control, even when it changes columns.
    int travel = to.left - from.left;
    outgoing.setTranslationX(Math.round(t * travel));
    body.setTranslationX(Math.round((t - 1) * travel));
    // Exchange labels at peak velocity. Shared controls remain fully opaque.
    outgoing.setAlpha(clamp((.47f - t) / .36f));
    body.setAlpha(clamp((t - .38f) / .34f));
    int x = Math.round(from.left + t * (to.left - from.left));
    int y = Math.round(from.top + t * (to.top - from.top));
    int w = Math.round(from.width() + t * (to.width() - from.width()));
    int h = Math.round(from.height() + t * (to.height() - from.height()));
    shared.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
    shared.layout(x, y, x + w, y + h);
  }

  private static float clamp(float alpha) {
    return Math.max(0f, Math.min(1f, alpha));
  }

  private void shift(View page, float distance) {
    if (horizontal) page.setTranslationX(distance);
    else page.setTranslationY(distance);
  }

  void finishMotion() {
    if (!moving()) return;
    motion.removeAllListeners();
    motion.removeAllUpdateListeners();
    motion.cancel();
    motion = null;
    if (shared != null) {
      deck.removeView(shared);
      destination.setVisibility(VISIBLE);
      shared = destination = null;
    }
    deck.removeView(outgoing);
    outgoing = null;
    body.setTranslationX(0);
    body.setTranslationY(0);
    body.setAlpha(1f);
    indicator.setTranslationY(targetY());
  }

  @Override protected void onDetachedFromWindow() {
    finishMotion();
    super.onDetachedFromWindow();
  }
}
