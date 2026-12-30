package com.skyride.game;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

public final class MainActivity extends Activity {
    private final Game game = new Game();
    private GLSurfaceView gl;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        gl = new GLSurfaceView(this);
        gl.setEGLContextClientVersion(2);
        gl.setPreserveEGLContextOnPause(true);
        gl.setRenderer(new Render(this, game));
        FrameLayout root = new FrameLayout(this);
        root.addView(gl);
        root.addView(new Hud(this));
        setContentView(root);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    protected void onPause() {
        if (game.state == Game.PLAY) game.state = Game.PAUSE;
        gl.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        gl.onResume();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (game.state == Game.PLAY) game.state = Game.PAUSE;
        else if (game.state == Game.MENU) super.onBackPressed();
        else game.state = Game.MENU;
    }

    /** Menu, score and multitouch buttons, drawn over the 3D view. */
    private final class Hud extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF left = new RectF(), right = new RectF(), brake = new RectF(), gas = new RectF(), jump = new RectF(), pause = new RectF();
        private final RectF[] rows = {new RectF(), new RectF(), new RectF()};

        Hud(Context context) { super(context); }

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            float u = w / 100f, bottom = h - 4 * u, top = bottom - 19 * u;
            left.set(3 * u, top, 24 * u, bottom);
            right.set(26 * u, top, 47 * u, bottom);
            brake.set(53 * u, top, 74 * u, bottom);
            gas.set(76 * u, top, 97 * u, bottom);
            jump.set(76 * u, top - 15 * u, 97 * u, top - 2 * u);
            pause.set(83 * u, 8 * u, 97 * u, 20 * u);
            for (int i = 0; i < 3; i++) rows[i].set(10 * u, h * .34f + i * 19 * u, 90 * u, h * .34f + i * 19 * u + 15 * u);
        }

        private void button(Canvas c, RectF r, String label, boolean on) {
            paint.setColor(on ? 0xffffd21f : 0x99000000);
            c.drawRoundRect(r, 24, 24, paint);
            paint.setColor(on ? 0xff14263d : 0xffffffff);
            paint.setTextSize(Math.min(r.height() * .34f, r.width() * 1.6f / Math.max(4, label.length())));
            c.drawText(label, r.centerX(), r.centerY() + paint.getTextSize() * .35f, paint);
        }

        @Override
        protected void onDraw(Canvas c) {
            float u = getWidth() / 100f;
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(true);
            paint.setShadowLayer(6, 0, 2, 0xaa000000);
            if (game.state == Game.PLAY) {
                paint.setColor(0xffffffff);
                paint.setTextSize(4.6f * u);
                c.drawText((int) (game.v * 3.6f) + " km/h", 13 * u, 14 * u, paint);
                c.drawText((int) game.s + " / " + (int) Game.LENGTH[game.map] + " m", 39 * u, 14 * u, paint);
                c.drawText("♥ " + game.lives, 57 * u, 14 * u, paint);
                c.drawText("#" + game.place + " / 5", 72 * u, 14 * u, paint);
                paint.setTextSize(7 * u);
                c.drawText(game.message, 50 * u, getHeight() * .28f, paint);
                button(c, left, "LEFT", game.left);
                button(c, right, "RIGHT", game.right);
                button(c, brake, "BRAKE", game.brake);
                button(c, gas, "ACCELERATE", game.gas);
                button(c, jump, "JUMP", false);
                button(c, pause, "II", false);
            } else {
                c.drawColor(0xaa14263d);
                paint.setColor(0xffffffff);
                paint.setTextSize(11 * u);
                c.drawText(game.state == Game.MENU ? "SKYRIDE 3D" : game.state == Game.PAUSE ? "PAUSED" : game.result, 50 * u, getHeight() * .24f, paint);
                if (game.state == Game.MENU) {
                    for (int i = 0; i < 3; i++) button(c, rows[i], Game.NAMES[i] + " · " + (int) Game.LENGTH[i] + " m", false);
                } else {
                    button(c, rows[0], game.state == Game.PAUSE ? "RESUME" : "RESTART", true);
                    button(c, rows[1], game.state == Game.PAUSE ? "RESTART" : "MENU", false);
                    if (game.state == Game.PAUSE) button(c, rows[2], "MENU", false);
                }
            }
            postInvalidateOnAnimation();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked(), index = e.getActionIndex();
            boolean down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN;
            float x = e.getX(index), y = e.getY(index);
            if (game.state == Game.PLAY) {
                boolean l = false, r = false, b = false, g = false;
                for (int i = 0; i < e.getPointerCount(); i++) {
                    boolean lifting = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && i == index;
                    if (lifting || action == MotionEvent.ACTION_CANCEL) continue;
                    float px = e.getX(i), py = e.getY(i);
                    l |= left.contains(px, py);
                    r |= right.contains(px, py);
                    b |= brake.contains(px, py);
                    g |= gas.contains(px, py);
                }
                game.left = l; game.right = r; game.brake = b; game.gas = g;
                if (down && jump.contains(x, y)) game.jump = true;
                if (down && pause.contains(x, y)) game.state = Game.PAUSE;
            } else if (down) {
                final int screen = game.state;
                for (int i = 0; i < 3; i++) {
                    if (!rows[i].contains(x, y)) continue;
                    final int row = i;
                    gl.queueEvent(() -> {
                        if (game.state != screen) return;
                        if (screen == Game.MENU) { game.map = row; game.start(); }
                        else if (screen == Game.PAUSE && row == 0) game.state = Game.PLAY;
                        else if ((screen == Game.PAUSE && row == 1) || (screen == Game.OVER && row == 0)) game.start();
                        else if ((screen == Game.PAUSE && row == 2) || (screen == Game.OVER && row == 1)) game.state = Game.MENU;
                    });
                }
            }
            return true;
        }
    }
}
