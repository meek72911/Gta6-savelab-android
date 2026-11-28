package dev.savelab.android;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

final class NeonArt {
    enum Symbol { STACK, LINK, HOME, RESTORE, CONSOLE, FILE, DOWNLOAD, EDIT, CHECK, PENDING }

    static Drawable icon(Symbol symbol, int size, int color) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            @Override
            public void draw(Canvas canvas) {
                Rect bounds = getBounds();
                canvas.save();
                canvas.translate(bounds.left, bounds.top);
                canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
                paint.setColor(color);
                paint.setStrokeWidth(1.7f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setStyle(Paint.Style.STROKE);
                switch (symbol) {
                    case STACK:
                        line(canvas, 2, 7, 12, 2, 22, 7, 12, 12, 2, 7);
                        line(canvas, 2, 12, 12, 17, 22, 12);
                        line(canvas, 2, 17, 12, 22, 22, 17);
                        break;
                    case LINK:
                        canvas.rotate(-43, 12, 12);
                        canvas.drawRoundRect(2, 8, 11, 16, 4, 4, paint);
                        canvas.drawRoundRect(13, 8, 22, 16, 4, 4, paint);
                        canvas.drawLine(8, 12, 16, 12, paint);
                        break;
                    case HOME:
                        line(canvas, 2, 11, 12, 3, 22, 11);
                        line(canvas, 5, 10, 5, 21, 10, 21, 10, 15, 14, 15, 14, 21, 19, 21, 19, 10);
                        break;
                    case RESTORE:
                        canvas.drawArc(4, 4, 21, 21, -147, 312, false, paint);
                        line(canvas, 4, 4, 4, 10, 10, 10);
                        line(canvas, 12, 7, 12, 12, 16, 14);
                        break;
                    case CONSOLE:
                        line(canvas, 5, 3, 9, 6, 9, 21, 5, 23, 5, 3);
                        line(canvas, 9, 6, 18, 3, 19, 21, 9, 21);
                        canvas.drawLine(13, 17, 16, 17, paint);
                        break;
                    case FILE:
                        line(canvas, 5, 2, 14, 2, 20, 8, 20, 22, 5, 22, 5, 2);
                        line(canvas, 14, 2, 14, 8, 20, 8);
                        line(canvas, 8, 13, 16, 13);
                        line(canvas, 8, 17, 16, 17);
                        break;
                    case DOWNLOAD:
                        line(canvas, 12, 3, 12, 15, 7, 10);
                        line(canvas, 12, 15, 17, 10);
                        line(canvas, 4, 16, 4, 21, 20, 21, 20, 16);
                        break;
                    case EDIT:
                        line(canvas, 4, 15, 15, 4, 20, 9, 9, 20, 3, 21, 4, 15);
                        line(canvas, 13, 6, 18, 11);
                        break;
                    case CHECK:
                        canvas.drawCircle(12, 12, 9, paint);
                        line(canvas, 7, 12, 11, 16, 17, 9);
                        break;
                    case PENDING:
                        canvas.drawCircle(12, 12, 9, paint);
                        break;
                }
                canvas.restore();
            }

            private void line(Canvas canvas, float... points) {
                path.reset();
                path.moveTo(points[0], points[1]);
                for (int i = 2; i < points.length; i += 2) {
                    path.lineTo(points[i], points[i + 1]);
                }
                canvas.drawPath(path, paint);
            }

            @Override public int getIntrinsicWidth() { return size; }
            @Override public int getIntrinsicHeight() { return size; }
            @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
            @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
    }

    static Drawable backdrop() {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path curve = new Path();
            private Shader base;
            private Shader blue;
            private Shader teal;
            private Shader edge;

            @Override
            protected void onBoundsChange(Rect bounds) {
                float w = Math.max(1, bounds.width());
                float h = Math.max(1, bounds.height());
                base = new LinearGradient(0, 0, w, h, 0xff060d19, 0xff031820, Shader.TileMode.CLAMP);
                blue = new RadialGradient(w * 0.06f, h * 0.27f, w * 0.88f,
                        0x30265ad8, 0x00265ad8, Shader.TileMode.CLAMP);
                teal = new RadialGradient(w, h * 0.86f, w * 0.9f,
                        0x4032d8be, 0x0032d8be, Shader.TileMode.CLAMP);
                edge = new LinearGradient(0, 0, w, h * 0.1f,
                        new int[]{0x001a60ff, 0x902179de, 0xbb38ffcd}, null, Shader.TileMode.CLAMP);
            }

            @Override
            public void draw(Canvas canvas) {
                Rect bounds = getBounds();
                for (Shader shader : new Shader[]{base, blue, teal}) {
                    paint.setShader(shader);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawRect(bounds, paint);
                }
                float w = bounds.width(), h = bounds.height();
                curve.reset();
                curve.moveTo(-w * 0.15f, h * 0.98f);
                curve.cubicTo(w * 0.27f, h * 0.85f, w * 0.58f, h * 0.94f, w * 1.1f, h * 0.77f);
                paint.setShader(edge);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.5f);
                canvas.drawPath(curve, paint);
                canvas.save();
                canvas.translate(0, h * 0.012f);
                paint.setAlpha(90);
                canvas.drawPath(curve, paint);
                canvas.restore();
                paint.setAlpha(255);
                paint.setShader(null);
            }

            @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
            @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
            @Override public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }
}
