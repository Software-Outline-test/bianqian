package net.micode.notes.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import net.micode.notes.model.MindMap;

import java.util.ArrayList;
import java.util.LinkedHashMap;

/**
 * Offline native tree renderer. No WebView, remote scripts, or model-generated executable markup.
 */
public class MindMapView extends android.widget.FrameLayout {
    public interface Selection {
        void selected(String id);
    }

    public interface NodeEditor {
        boolean edit(String id, String text);
    }

    public interface ContextListener {
        void show(String id, View anchor);
    }

    private NodeEditor editorListener;
    private ContextListener contextListener;
    private final android.widget.EditText editor;
    private final android.widget.TextView more;
    private final android.view.GestureDetector gestures;
    private final android.os.Handler editHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable commit = this::flushEditor;
    private String editing;
    private boolean settingText, longPressed;
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener keepNodeVisible =
            this::ensureEditingVisible;

    private static class Box {
        MindMap.Node node;
        RectF rect;
        ArrayList<String> lines = new ArrayList<>();
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LinkedHashMap<String, Box> boxes = new LinkedHashMap<>();
    private final ArrayList<Path> edges = new ArrayList<>();
    private final ScaleGestureDetector pinch;
    private MindMap map;
    private Selection listener;
    private String selected;
    private float zoom = 1, offsetX, offsetY, lastX, lastY, downX, downY, mapWidth, mapHeight;
    private boolean moved, needsFit;
    private boolean readOnly;

    public MindMapView(Context context) {
        this(context, null);
    }

    public MindMapView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
        setBackgroundColor(Color.rgb(255, 252, 244));
        setContentDescription("思维导图，拖动平移，双指缩放，点击选择节点");
        setFocusable(true);
        setFocusableInTouchMode(true);
        editor = new android.widget.EditText(context);
        editor.setId(net.micode.notes.R.id.mind_map_node_text);
        editor.setContentDescription("直接编辑节点文字");
        editor.setTextColor(Color.rgb(57, 49, 39));
        editor.setPadding((int) dp(8), (int) dp(2), (int) dp(8), (int) dp(2));
        editor.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(80)});
        editor.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setMaxLines(3);
        editor.setGravity(android.view.Gravity.CENTER_VERTICAL);
        editor.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        android.graphics.drawable.GradientDrawable background =
                new android.graphics.drawable.GradientDrawable();
        background.setColor(Color.rgb(255, 252, 244));
        background.setCornerRadius(dp(9));
        background.setStroke((int) dp(2), Color.rgb(49, 123, 153));
        editor.setBackground(background);
        addView(editor, new LayoutParams(1, 1));
        editor.setVisibility(GONE);
        editor.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        if (!settingText && editing != null) {
                            editHandler.removeCallbacks(commit);
                            editHandler.postDelayed(commit, 400);
                        }
                    }

                    public void afterTextChanged(android.text.Editable value) {}
                });
        editor.setOnEditorActionListener(
                (v, action, event) -> {
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                        finishEditing();
                        return true;
                    }
                    return false;
                });
        editor.setOnFocusChangeListener(
                (v, focus) -> {
                    if (!focus) flushEditor();
                });
        more = new android.widget.TextView(context);
        more.setId(net.micode.notes.R.id.mind_map_menu);
        more.setText("⋯");
        more.setTextSize(20);
        more.setGravity(android.view.Gravity.CENTER);
        more.setContentDescription("节点操作");
        more.setBackgroundColor(Color.rgb(255, 252, 244));
        addView(more, new LayoutParams((int) dp(36), (int) dp(32)));
        more.setVisibility(GONE);
        more.setOnClickListener(
                v -> {
                    if (contextListener != null && flushEditor())
                        contextListener.show(selected, more);
                });
        gestures =
                new android.view.GestureDetector(
                        context,
                        new android.view.GestureDetector.SimpleOnGestureListener() {
                            @Override
                            public boolean onDown(MotionEvent event) {
                                return true;
                            }

                            @Override
                            public void onLongPress(MotionEvent event) {
                                longPressed = true;
                                if (!finishEditing()) return;
                                String id = hit(event.getX(), event.getY());
                                if (id != null) {
                                    selected = id;
                                    positionMenu();
                                    more.setVisibility(VISIBLE);
                                }
                                if (contextListener != null)
                                    contextListener.show(id, id == null ? MindMapView.this : more);
                            }
                        });
        pinch =
                new ScaleGestureDetector(
                        context,
                        new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                            @Override
                            public boolean onScale(ScaleGestureDetector detector) {
                                zoomAt(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                                return true;
                            }
                        });
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    public void setSelectionListener(Selection listener) {
        this.listener = listener;
    }

    public void setNodeEditor(NodeEditor listener) {
        editorListener = listener;
    }

    public void setContextListener(ContextListener listener) {
        contextListener = listener;
    }

    public boolean flushEditor() {
        editHandler.removeCallbacks(commit);
        if (editing == null || settingText) return true;
        String text = editor.getText().toString();
        if (text.trim().isEmpty()) {
            editor.setError("请输入节点文字");
            return false;
        }
        return editorListener == null || editorListener.edit(editing, text);
    }

    public boolean finishEditing() {
        if (!flushEditor()) return false;
        editing = null;
        editor.clearFocus();
        editor.setVisibility(GONE);
        more.setVisibility(GONE);
        ((android.view.inputmethod.InputMethodManager)
                        getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(getWindowToken(), 0);
        invalidate();
        return true;
    }

    public void closeEditor() {
        editHandler.removeCallbacks(commit);
        editing = null;
        editor.setVisibility(GONE);
        more.setVisibility(GONE);
    }

    public void editNode(String id) {
        if (readOnly) return;
        if (!flushEditor() || map == null) return;
        Box box = boxes.get(id);
        if (box == null) return;
        selected = id;
        editing = id;
        if (zoom < .85f) zoom = 1;
        float cx = box.rect.centerX() * zoom + offsetX, cy = box.rect.centerY() * zoom + offsetY;
        offsetX += Math.max(dp(90), Math.min(getWidth() - dp(90), cx)) - cx;
        offsetY += Math.max(dp(50), Math.min(getHeight() - dp(50), cy)) - cy;
        settingText = true;
        editor.setText(map.node(id).text);
        settingText = false;
        positionEditor();
        editor.setVisibility(VISIBLE);
        more.setVisibility(VISIBLE);
        editor.requestFocus();
        editor.selectAll();
        editor.post(this::ensureEditingVisible);
        ((android.view.inputmethod.InputMethodManager)
                        getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                .showSoftInput(editor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        invalidate();
    }

    /** The map can be taller than the viewport after the IME opens; pan the active node into it. */
    private void ensureEditingVisible() {
        if (editing == null) return;
        Box box = boxes.get(editing);
        android.graphics.Rect visible = new android.graphics.Rect();
        if (box == null || !getLocalVisibleRect(visible) || visible.height() < dp(70)) return;
        float top = box.rect.top * zoom + offsetY, bottom = box.rect.bottom * zoom + offsetY;
        float lower = visible.bottom - dp(6), upper = visible.top + dp(28), delta = 0;
        if (bottom > lower) delta = lower - bottom;
        if (top + delta < upper) delta = upper - top;
        if (Math.abs(delta) > .5f) {
            offsetY += delta;
            positionEditor();
            invalidate();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(keepNodeVisible);
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(keepNodeVisible);
        editHandler.removeCallbacks(commit);
        super.onDetachedFromWindow();
    }

    private String hit(float x, float y) {
        if (map == null) return null;
        x = (x - offsetX) / zoom;
        y = (y - offsetY) / zoom;
        for (Box box : boxes.values()) if (box.rect.contains(x, y)) return box.node.id;
        return null;
    }

    private void positionMenu() {
        Box box = boxes.get(selected);
        if (box == null) return;
        more.setX(
                Math.max(
                        0,
                        Math.min(getWidth() - dp(36), box.rect.right * zoom + offsetX - dp(20))));
        more.setY(Math.max(0, box.rect.top * zoom + offsetY - dp(24)));
    }

    private void positionEditor() {
        if (editing == null) return;
        Box box = boxes.get(editing);
        if (box == null) {
            closeEditor();
            return;
        }
        int width = (int) Math.max(dp(110), box.rect.width() * zoom),
                height = (int) Math.max(dp(52), box.rect.height() * zoom);
        LayoutParams params = (LayoutParams) editor.getLayoutParams();
        if (params.width != width || params.height != height) {
            params.width = width;
            params.height = height;
            editor.setLayoutParams(params);
        }
        editor.setX(Math.max(0, Math.min(getWidth() - width, box.rect.left * zoom + offsetX)));
        editor.setY(Math.max(0, Math.min(getHeight() - height, box.rect.top * zoom + offsetY)));
        editor.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX, Math.max(dp(14), dp(13) * zoom));
        positionMenu();
    }

    public void setMap(MindMap value) {
        setMap(value, true);
    }

    public void setReadOnly(boolean value) {
        finishEditing();
        readOnly = value;
    }

    public void setMap(MindMap value, boolean fit) {
        map = value.copy();
        boxes.clear();
        edges.clear();
        paint.setTextSize(dp(13));
        mapHeight = place(map.root(), 0, 0);
        mapWidth = dp(190);
        for (Box box : boxes.values()) {
            mapWidth = Math.max(mapWidth, box.rect.right);
            if (box.node.parent != null) {
                Box parent = boxes.get(box.node.parent);
                Path edge = new Path();
                edge.moveTo(parent.rect.right, parent.rect.centerY());
                edge.cubicTo(
                        parent.rect.right + dp(25),
                        parent.rect.centerY(),
                        box.rect.left - dp(25),
                        box.rect.centerY(),
                        box.rect.left,
                        box.rect.centerY());
                edges.add(edge);
            }
        }
        selected = map.root().id;
        needsFit = fit;
        if (fit) {
            fit();
        }
        positionEditor();
        invalidate();
    }

    private float place(MindMap.Node node, int depth, float top) {
        Box box = new Box();
        box.node = node;
        boxes.put(node.id, box);
        float cursor = top;
        for (MindMap.Node child : map.children(node.id)) {
            cursor += place(child, depth + 1, cursor);
        }
        float height = Math.max(dp(86), cursor - top);
        float left = dp(12 + depth * 190), cy = top + height / 2;
        box.rect = new RectF(left, cy - dp(32), left + dp(145), cy + dp(32));
        String text = node.text;
        while (!text.isEmpty() && box.lines.size() < 3) {
            int count = paint.breakText(text, true, dp(129), null);
            if (count == 0) {
                break;
            }
            box.lines.add(text.substring(0, count));
            text = text.substring(count);
        }
        if (!text.isEmpty() && !box.lines.isEmpty()) {
            int last = box.lines.size() - 1;
            String line = box.lines.get(last);
            box.lines.set(last, line.substring(0, Math.max(0, line.length() - 1)) + "…");
        }
        return height;
    }

    public void select(String id) {
        if (map != null) {
            map.node(id);
            selected = id;
            positionEditor();
            invalidate();
        }
    }

    public void fit() {
        if (map == null || getWidth() == 0 || getHeight() == 0) {
            needsFit = true;
            return;
        }
        zoom = fittedZoom();
        offsetX = (getWidth() - mapWidth * zoom) / 2;
        offsetY = (getHeight() - mapHeight * zoom) / 2;
        needsFit = false;
        positionEditor();
        invalidate();
    }

    private float fittedZoom() {
        return Math.min(1.15f, Math.min(Math.max(1f, getWidth() - dp(12)) / mapWidth,
                Math.max(1f, getHeight() - dp(12)) / mapHeight));
    }

    /** Zoom around the viewport center without changing any node data. */
    public void zoomBy(float factor) {
        zoomAt(factor, getWidth() / 2f, getHeight() / 2f);
    }

    private void zoomAt(float factor, float x, float y) {
        if (map == null || getWidth() <= 0 || getHeight() <= 0 || factor <= 0
                || Float.isNaN(factor) || Float.isInfinite(factor)) { return; }
        float old = zoom;
        // Very large maps must still be able to reach their full-map fit scale.
        zoom = Math.max(Math.min(.05f, fittedZoom()), Math.min(2.5f, zoom * factor));
        float ratio = zoom / old;
        offsetX = x - (x - offsetX) * ratio;
        offsetY = y - (y - offsetY) * ratio;
        needsFit = false;
        positionEditor();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (needsFit) {
            fit();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (map == null) {
            return;
        }
        canvas.save();
        canvas.translate(offsetX, offsetY);
        canvas.scale(zoom, zoom);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2));
        paint.setColor(Color.rgb(163, 146, 113));
        for (Path edge : edges) {
            canvas.drawPath(edge, paint);
        }
        for (Box box : boxes.values()) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(
                    box.node.parent == null ? Color.rgb(246, 201, 98) : Color.rgb(255, 240, 193));
            canvas.drawRoundRect(box.rect, dp(9), dp(9), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(box.node.id.equals(selected) ? 3 : 1));
            paint.setColor(
                    box.node.id.equals(selected)
                            ? Color.rgb(49, 123, 153)
                            : Color.rgb(180, 151, 105));
            canvas.drawRoundRect(box.rect, dp(9), dp(9), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(dp(13));
            paint.setColor(Color.rgb(57, 49, 39));
            float y = box.rect.centerY() - dp(8) * (box.lines.size() - 1) + dp(4);
            for (String line : box.lines) {
                if (box.node.id.equals(editing)) break;
                canvas.drawText(line, box.rect.left + dp(8), y, paint);
                y += dp(16);
            }
        }
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        gestures.onTouchEvent(event);
        pinch.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = event.getX();
                downY = lastY = event.getY();
                moved = false;
                longPressed = false;
                if (!finishEditing()) return true;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pinch.isInProgress()
                        || Math.abs(event.getX() - downX) + Math.abs(event.getY() - downY)
                                > dp(5)) {
                    moved = true;
                }
                if (!pinch.isInProgress()) {
                    offsetX += event.getX() - lastX;
                    offsetY += event.getY() - lastY;
                    positionEditor();
                    invalidate();
                }
                lastX = event.getX();
                lastY = event.getY();
                return true;
            case MotionEvent.ACTION_UP:
                if (!moved && !longPressed && map != null) {
                    float x = (event.getX() - offsetX) / zoom, y = (event.getY() - offsetY) / zoom;
                    for (Box box : boxes.values()) {
                        if (box.rect.contains(x, y)) {
                            selected = box.node.id;
                            invalidate();
                            if (listener != null) {
                                listener.selected(selected);
                            }
                            editNode(selected);
                            break;
                        }
                    }
                    performClick();
                }
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}
