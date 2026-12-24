package app.codexphonelite;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.RippleDrawable;
import android.widget.Button;

final class ChatIconButton extends Button {
    enum Icon { SESSIONS, NEW, PHONE, SEND, STOP, SHIELD, ATTACH, REMOVE }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final WorkTheme theme;
    private Icon icon;
    private final int color;
    private final boolean filled;

    ChatIconButton(Context context, WorkTheme theme, Icon icon, int color, boolean filled) {
        super(context);
        this.theme = theme;
        this.icon = icon;
        this.color = color;
        this.filled = filled;
        setStateListAnimator(null);
        setFilterTouchesWhenObscured(true);
        setBackground(new RippleDrawable(ColorStateList.valueOf(theme.border()), null,
                WorkTheme.shape(context, Color.WHITE, 14, 0)));
    }

    void show(Icon value, String label) {
        if (!label.contentEquals(getText())) {
            setText(label);
            setContentDescription(label);
        }
        if (icon != value) {
            icon = value;
            invalidate();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.save();
        canvas.translate(getWidth() * 0.5f, getHeight() * 0.5f);
        float scale = WorkTheme.dp(getContext(), 24) / 24f;
        canvas.scale(scale, scale);
        if (filled) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(isEnabled() ? theme.chatAccent() : theme.border());
            canvas.drawRoundRect(-19, -19, 19, 19, 13, 13, paint);
        }
        paint.setColor(isEnabled() ? (filled ? theme.chatOnAccent() : color) : theme.secondary());
        paint.setStrokeWidth(1.75f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        switch (icon) {
            case SESSIONS -> {
                canvas.drawRoundRect(-9, -7.5f, 9, 7.5f, 2.7f, 2.7f, paint);
                canvas.drawLine(-3.5f, -7, -3.5f, 7, paint);
                canvas.drawLine(0, -2, 5, -2, paint);
                canvas.drawLine(0, 2.5f, 3, 2.5f, paint);
            }
            case NEW -> {
                canvas.drawRoundRect(-8, -8, 8, 8, 3.2f, 3.2f, paint);
                canvas.drawLine(-3.5f, 0, 3.5f, 0, paint);
                canvas.drawLine(0, -3.5f, 0, 3.5f, paint);
            }
            case PHONE -> {
                canvas.drawRoundRect(-5.5f, -8.5f, 5.5f, 8.5f, 2.5f, 2.5f, paint);
                canvas.drawLine(-1, 5.5f, 1, 5.5f, paint);
            }
            case SEND -> {
                canvas.drawLine(0, 6.5f, 0, -6.5f, paint);
                canvas.drawLine(0, -6.5f, -5, -1.5f, paint);
                canvas.drawLine(0, -6.5f, 5, -1.5f, paint);
            }
            case STOP -> {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(-5, -5, 5, 5, 1.8f, 1.8f, paint);
            }
            case SHIELD -> {
                canvas.drawRoundRect(-8, -8, 8, 8, 4, 4, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(-3, -3, 3, 3, 1, 1, paint);
            }
            case ATTACH -> {
                var clip = new android.graphics.Path();
                clip.moveTo(2, 6);
                clip.lineTo(7.5f, 0);
                clip.cubicTo(13, -6, 6, -11, 1.5f, -6);
                clip.lineTo(-6, 2.5f);
                clip.cubicTo(-10, 7, -5, 12, -1, 7.5f);
                clip.lineTo(4.8f, 1);
                clip.cubicTo(6.4f, -1, 4, -3, 2.5f, -1.4f);
                clip.lineTo(-3, 4.7f);
                canvas.drawPath(clip, paint);
            }
            case REMOVE -> {
                canvas.drawLine(-4.5f, -4.5f, 4.5f, 4.5f, paint);
                canvas.drawLine(-4.5f, 4.5f, 4.5f, -4.5f, paint);
            }
        }
        canvas.restore();
    }
}
