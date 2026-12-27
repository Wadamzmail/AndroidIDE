package dev.mutwakil.androidide.layouteditor.editor.palette.containers;

import android.content.Context;
import android.graphics.Canvas;

import androidx.annotation.Nullable;

import com.google.android.material.tabs.TabItem;
import com.google.android.material.tabs.TabLayout;

import dev.mutwakil.androidide.layouteditor.utils.Constants;
import dev.mutwakil.androidide.layouteditor.utils.Utils;

public class TabItemDesign extends TabItem {
  
  private boolean drawStrokeEnabled;
  private boolean isBlueprint;

  /** The tab that the TabLayout made of this item, which shows its text. */
  @Nullable private TabLayout.Tab tab;

  public TabItemDesign(Context context) {
    super(context);
  }

  @Nullable
  public TabLayout.Tab getTab() {
    return tab;
  }

  public void setTab(@Nullable TabLayout.Tab tab) {
    this.tab = tab;
  }

  @Override
  protected void dispatchDraw(Canvas canvas) {
    super.dispatchDraw(canvas);

    if (drawStrokeEnabled)
      Utils.drawDashPathStroke(
          this, canvas, isBlueprint ? Constants.BLUEPRINT_DASH_COLOR : Constants.DESIGN_DASH_COLOR);
  }

  public void setStrokeEnabled(boolean enabled) {
    drawStrokeEnabled = enabled;
    invalidate();
  }
  
  @Override
  public void draw(Canvas canvas) {
    if (isBlueprint) Utils.drawDashPathStroke(this, canvas, Constants.BLUEPRINT_DASH_COLOR);
    else super.draw(canvas);
  }

  public void setBlueprint(boolean isBlueprint) {
    this.isBlueprint = isBlueprint;
    invalidate();
  }
}
