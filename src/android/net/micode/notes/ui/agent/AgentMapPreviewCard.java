package net.micode.notes.ui.agent;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.view.View;
import android.view.Window;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import net.micode.notes.R;
import net.micode.notes.ai.AgentSession;
import net.micode.notes.model.MindMap;
import net.micode.notes.ui.MindMapView;

/** Graphical preview and insertion choices. Saving is delegated to the session. */
public final class AgentMapPreviewCard extends LinearLayout {
    private final Activity activity;
    private final AgentPanelStyle style;
    private final AgentSession.Line line;
    private Dialog expandedDialog;

    public AgentMapPreviewCard(Activity activity, AgentSession session, AgentSession.Line line, int previewHeight) {
        super(activity);
        this.activity = activity;
        this.line = line;
        style = new AgentPanelStyle(activity);
        setOrientation(VERTICAL);
        setPadding(style.dp(10), style.dp(10), style.dp(10), style.dp(10));
        setBackground(style.paperSurface(0xfffffaf0, 12));
        addView(title(15));

        MindMapView preview = diagram();
        preview.setId(R.id.agent_map_preview);
        addView(diagramArea(preview), new LayoutParams(-1, previewHeight));

        LinearLayout actions = new LinearLayout(activity);
        Button expand = style.button(R.string.agent_expand_map);
        actions.addView(expand, new LayoutParams(0, style.dp(42), 1));
        expand.setOnClickListener(view -> showExpanded());

        Button insert = style.button(R.string.agent_insert_map);
        insert.setId(R.id.agent_insert_map);
        insert.setEnabled(!session.running && session.question() == null && !line.inserted);
        LayoutParams insertLayout = new LayoutParams(0, style.dp(42), 1);
        insertLayout.setMarginStart(style.dp(6));
        actions.addView(insert, insertLayout);
        insert.setOnClickListener(view -> {
            String[] destinations = line.mapPreview.targetId > 0
                    ? new String[] {activity.getString(R.string.agent_insert_map_target,
                            line.mapPreview.targetTitle.isEmpty()
                                    ? activity.getString(R.string.agent_target_untitled)
                                    : net.micode.notes.tool.NotePreview.excerpt(line.mapPreview.targetTitle, 40)),
                            "另存为新便签"}
                    : new String[] {"另存为新便签"};
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.agent_insert_map)
                    .setItems(destinations, (dialog, which) -> session.insertMapPreview(line,
                            line.mapPreview.targetId <= 0 || which == 1))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
        addView(actions);
    }

    private TextView title(int size) {
        TextView title = new TextView(activity);
        title.setText(line.text);
        title.setTextColor(AgentPanelStyle.INK);
        title.setTextSize(size);
        return title;
    }

    private View diagramArea(MindMapView diagram) {
        FrameLayout area = new FrameLayout(activity);
        area.addView(diagram, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout controls = new LinearLayout(activity);
        controls.setOrientation(VERTICAL);
        Button out = style.button(R.string.agent_map_zoom_out);
        out.setContentDescription(activity.getString(R.string.agent_map_zoom_out_description));
        out.setOnClickListener(view -> diagram.zoomBy(.8f));
        out.setTextSize(20);
        out.setPadding(0, 0, 0, 0);
        controls.addView(out, new LayoutParams(style.dp(36), style.dp(36)));
        Button in = style.button(R.string.agent_map_zoom_in);
        in.setContentDescription(activity.getString(R.string.agent_map_zoom_in_description));
        in.setOnClickListener(view -> diagram.zoomBy(1.25f));
        in.setTextSize(20);
        in.setPadding(0, 0, 0, 0);
        LayoutParams lower = new LayoutParams(style.dp(36), style.dp(36));
        lower.topMargin = style.dp(6);
        controls.addView(in, lower);
        FrameLayout.LayoutParams overlay = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        overlay.setMarginEnd(style.dp(8));
        overlay.bottomMargin = style.dp(8);
        area.addView(controls, overlay);
        return area;
    }

    private MindMapView diagram() {
        MindMapView diagram = new MindMapView(activity);
        diagram.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        diagram.setReadOnly(true);
        diagram.setMap(MindMap.parse(line.mapPreview.mapJson));
        return diagram;
    }

    private void showExpanded() {
        if (expandedDialog != null) expandedDialog.dismiss();
        expandedDialog = new Dialog(activity);
        expandedDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout content = style.column();
        content.setPadding(style.dp(12), style.dp(12), style.dp(12), style.dp(12));
        content.setBackground(style.paperSurface(0xfffffaf0, 12));
        content.addView(title(18), new LayoutParams(-1, style.dp(48)));
        MindMapView diagram = diagram();
        diagram.setId(R.id.agent_map_large);
        content.addView(diagramArea(diagram), new LayoutParams(-1, 0, 1));
        Button close = style.button(android.R.string.ok);
        content.addView(close, new LayoutParams(-1, style.dp(44)));
        close.setOnClickListener(view -> expandedDialog.dismiss());
        expandedDialog.setContentView(content);
        expandedDialog.show();
        expandedDialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        expandedDialog.getWindow().setLayout(
                getResources().getDisplayMetrics().widthPixels - style.dp(12),
                getResources().getDisplayMetrics().heightPixels - style.dp(64));
    }

    @Override
    protected void onDetachedFromWindow() {
        if (expandedDialog != null) expandedDialog.dismiss();
        super.onDetachedFromWindow();
    }
}
