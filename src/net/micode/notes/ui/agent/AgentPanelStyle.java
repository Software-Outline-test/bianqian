package net.micode.notes.ui.agent;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

/** Shared paper colors and controls for the assistant panel and diagram previews. */
public final class AgentPanelStyle {
    public static final int INK = 0xff513426;
    public static final int MUTED_INK = 0xff80654c;
    public static final int PAPER_EDGE = 0xffc8ab77;
    private final Context context;

    public AgentPanelStyle(Context context) { this.context = context; }

    public int dp(int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + .5f);
    }

    public Button button(int text) {
        Button button = new Button(context);
        button.setText(text);
        button.setTextSize(13);
        button.setTextColor(new ColorStateList(
                new int[][] {{-android.R.attr.state_enabled}, {}},
                new int[] {MUTED_INK, INK}));
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(6), dp(4), dp(6), dp(4));
        button.setBackground(buttonSurface(0xfff7e9b2));
        return button;
    }

    public GradientDrawable paperSurface(int fill, int radius) {
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(fill);
        surface.setCornerRadius(dp(radius));
        surface.setStroke(dp(1), PAPER_EDGE);
        return surface;
    }

    public RippleDrawable buttonSurface(int fill) {
        int ripple = fill == INK ? 0x38fff0ce : 0x24513426;
        return new RippleDrawable(ColorStateList.valueOf(ripple), paperSurface(fill, 10), null);
    }

    public ImageButton iconButton(int icon, int description, int fill) {
        ImageButton button = new ImageButton(context);
        button.setImageResource(icon);
        button.setContentDescription(context.getString(description));
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setBackground(buttonSurface(fill));
        return button;
    }

    public LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

}
