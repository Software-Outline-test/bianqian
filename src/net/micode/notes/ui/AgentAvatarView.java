package net.micode.notes.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import net.micode.notes.R;

/** Code-native paper robot mascot: crisp at any density, with no bitmap or external asset. */
public final class AgentAvatarView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF paper = new RectF(9, 8, 55, 55),
            face = new RectF(16, 22, 48, 42),
            smile = new RectF(25, 30, 39, 38),
            label = new RectF(24, 46, 40, 49);
    private final Path corner = new Path();
    private boolean busy;

    public AgentAvatarView(Context context) {
        super(context);
        corner.moveTo(43, 8);
        corner.lineTo(55, 20);
        corner.lineTo(43, 20);
        corner.close();
        setContentDescription(context.getString(R.string.agent_avatar_description));
        setFocusable(true);
        setClickable(true);
    }

    public void setBusy(boolean busy) {
        this.busy = busy;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.save();
        canvas.scale(getWidth() / 64f, getHeight() / 64f);
        paint.setColor(Color.rgb(101, 76, 48));
        canvas.drawCircle(32, 33, 30, paint);
        paint.setColor(Color.rgb(255, 233, 157));
        canvas.drawRoundRect(paper, 10, 10, paint);
        paint.setColor(Color.rgb(246, 196, 88));
        canvas.drawPath(corner, paint);
        paint.setColor(Color.rgb(68, 89, 106));
        canvas.drawRoundRect(face, 7, 7, paint);
        paint.setColor(Color.rgb(204, 239, 255));
        canvas.drawCircle(24, 30, 3, paint);
        canvas.drawCircle(40, 30, 3, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2);
        canvas.drawArc(smile, 15, 150, false, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(128, 91, 54));
        canvas.drawRoundRect(label, 1.5f, 1.5f, paint);
        paint.setColor(busy ? Color.rgb(61, 160, 213) : Color.rgb(88, 168, 107));
        canvas.drawCircle(53, 51, 7, paint);
        paint.setColor(Color.WHITE);
        canvas.drawCircle(53, 51, 2.5f, paint);
        canvas.restore();
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}
