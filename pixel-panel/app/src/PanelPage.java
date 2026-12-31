package dev.leo.voronpanel;

import android.animation.*;
import android.graphics.Rect;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

/** One live touch hierarchy. The departing page only draws in the overlay. */
final class PanelPage extends FrameLayout {
  private final PanelUi ui;
  private final View indicator;
  private FrameLayout tabs;
  private PanelPage outgoing;
  ValueAnimator motion;
  private float startY;
  private final Rect crop = new Rect();
  private int direction;
  private boolean horizontal;
  int tab;
  View body, status;
  LinearLayout footer;

  PanelPage(MainActivity activity, PanelUi ui) {
    super(activity);
    this.ui = ui;
    indicator = new View(activity);
    indicator.setBackgroundColor(PanelUi.ACCENT);
    indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  View navigation(LinearLayout rail) {
    tabs = new FrameLayout(getContext());
    tabs.addView(rail, new LayoutParams(-1, -1));
    tabs.addView(indicator, new LayoutParams(ui.dp(2), ui.dp(28)));
    return tabs;
  }

  private float targetY() {
    return (tab + .5f) * tabs.getHeight() / 5f - ui.dp(14);
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    super.onLayout(changed, l, t, r, b);
    if (outgoing != null && (outgoing.getWidth() != getWidth() || outgoing.getHeight() != getHeight()))
      finishMotion();
    if (!moving()) indicator.setTranslationY(targetY());
    else if (!motion.isStarted()) {
      indicator.setTranslationY(startY);
      motion.start();
    }
  }

  boolean moving() { return motion != null; }

  void transitionFrom(PanelPage old, boolean back) {
    if (old == null || old.getWidth() == 0 || old.getHeight() == 0 || !PanelUi.motionEnabled()) return;
    horizontal = old.tab == tab && old.status != null && status != null;
    direction = horizontal ? (back ? -1 : 1) : Integer.signum(tab - old.tab);
    startY = old.indicator.getTranslationY();
    outgoing = old;
    old.setBackground(null);
    old.tabs.setVisibility(INVISIBLE);
    old.footer.getChildAt(old.footer.getChildCount() - 1).setVisibility(INVISIBLE);
    if (old.status != null && status != null) old.status.setVisibility(INVISIBLE);
    old.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    getOverlay().add(old);
    motion = ValueAnimator.ofFloat(0f, 1f);
    motion.setDuration(280);
    motion.setInterpolator(new PathInterpolator(.3f, 0, .2f, 1));
    motion.addUpdateListener(a -> progress((float) a.getAnimatedValue()));
    motion.addListener(new AnimatorListenerAdapter() {
      @Override public void onAnimationEnd(Animator a) { finishMotion(); }
    });
    progress(0);
    requestLayout();
  }

  // E-stop, navigation and shared live readings remain stationary.
  private void progress(float t) {
    indicator.setTranslationY(startY + (targetY() - startY) * t);
    slide(outgoing, -direction * t, status == null);
    slide(this, direction * (1 - t), outgoing.status == null);
  }

  private void slide(PanelPage page, float offset, boolean changeStatus) {
    // Sibling tabs travel vertically with the selection bar. Inside one tab,
    // move the workspace horizontally between the two stationary rails.
    int gap = ui.dp(PanelUi.GUTTER);
    View main = page.body;
    int dx = horizontal ? Math.round((main.getWidth() + gap) * offset) : 0;
    int dy = horizontal ? 0 : Math.round((main.getHeight() + gap) * offset);
    float alpha = 1 - .4f * Math.abs(offset);
    main.setAlpha(alpha);
    main.setTranslationX(dx);
    main.setTranslationY(dy);
    if (dx == 0) main.setClipBounds(null);
    else {
      crop.set(Math.max(0, -dx), 0, Math.min(main.getWidth(), main.getWidth() - dx), main.getHeight());
      main.setClipBounds(crop);
    }
    if (changeStatus && page.status != null) {
      page.status.setAlpha(alpha);
      page.status.setTranslationY(dy);
    }
    // Footer actions exchange within a single clipped strip. E-stop never moves.
    LinearLayout bar = page.footer;
    int shift = Math.round(offset * (bar.getHeight() + gap));
    for (int i = 0; i < bar.getChildCount() - 1; i++)
      bar.getChildAt(i).setTranslationY(shift);
  }

  void finishMotion() {
    if (motion == null) return;
    motion.removeAllListeners();
    motion.removeAllUpdateListeners();
    motion.cancel();
    motion = null;
    getOverlay().remove(outgoing);
    outgoing = null;
    slide(this, 0, true);
    indicator.setTranslationY(targetY());
  }

  @Override protected void onDetachedFromWindow() {
    finishMotion();
    super.onDetachedFromWindow();
  }
}
