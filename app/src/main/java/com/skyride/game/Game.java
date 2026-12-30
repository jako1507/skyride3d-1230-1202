package com.skyride.game;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Pure game logic: track, physics, rivals. Distance s runs downhill; world z = -s. */
final class Game {
    static final int MENU = 0, PLAY = 1, PAUSE = 2, OVER = 3;
    static final float LEN = 60;
    static final String[] NAMES = {"Meadow Run", "Amber Ridge", "Frost Peak"};
    static final float[] LENGTH = {1500, 2200, 3000}, SLOPE = {.17f, .21f, .25f}, AMP = {13, 17, 19}, FREQ = {.018f, .024f, .028f};

    static final class Obstacle { float s, off; int type; Obstacle(float s, float off, int type) { this.s = s; this.off = off; this.type = type; } }
    static final class Rival { float s, o, vo, v, y, vy, lane, down, safe; boolean air, done; }

    volatile int state = MENU, map = 0;
    volatile boolean left, right, brake, gas, jump;
    float s, x, y, vy, v, h, steer, safe, crash, msgTime;
    boolean air;
    int lives, place = 5;
    volatile String message = "", result = "";
    final Rival[] rivals = new Rival[4];

    Game() { reset(); }

    static float sin(double a) { return (float) Math.sin(a); }
    static float clamp(float a, float lo, float hi) { return Math.max(lo, Math.min(hi, a)); }
    float track(float d) { return AMP[map] * sin(d * FREQ[map]) + AMP[map] * .4f * sin(d * FREQ[map] * 2.3) + 2 * sin(d * .011); }
    float base(float d) { return -d * SLOPE[map] + 1.2f * sin(d * .045) + .8f * sin(d * .019); }
    float height(float px, float d) {
        float o = px - track(d), a = Math.abs(o), r = base(d);
        if (a > 5) {
            float e = a - 5, k = e * e / (e + 8);
            r += o > 0 ? 26 * (1 - (float) Math.exp(-k / 45)) : -28 * (1 - (float) Math.exp(-k / 55));
        }
        return r;
    }

    /** Deterministic, so the renderer and the physics see the same obstacles. */
    List<Obstacle> obstacles(int n) {
        List<Obstacle> list = new ArrayList<>();
        if (n <= 0 || (n + 1) * LEN >= LENGTH[map]) return list;
        Random r = new Random(n * 9301L + map * 777L);
        for (int i = 0; i <= map; i++) list.add(new Obstacle(n * LEN + 8 + i * 15 + r.nextFloat() * 6, r.nextFloat() * 5 - 2.5f, 0));
        if (n % 3 == 2) list.add(new Obstacle(n * LEN + 52, 0, 1));
        if (n % 3 == 0) list.add(new Obstacle(n * LEN + 52, 0, 2));
        return list;
    }

    void reset() {
        s = 2; x = track(s); y = height(x, s); vy = 0; v = 4; steer = 0; safe = 2; crash = 0; air = false; lives = 3; place = 5;
        h = (float) Math.atan((track(s + 2) - track(s - 2)) / 4);
        float[] lanes = {-2.6f, 2.6f, -1.2f, 1.4f};
        for (int i = 0; i < 4; i++) {
            Rival r = new Rival();
            r.s = 6 + i * 3; r.o = r.lane = lanes[i]; r.v = 4; r.safe = 3;
            r.y = height(track(r.s) + r.o, r.s);
            rivals[i] = r;
        }
        message = "";
    }

    void start() { reset(); left = right = brake = gas = jump = false; state = PLAY; say("GO!"); }
    private void say(String t) { message = t; msgTime = 1.6f; }

    private void fall(String why) {
        if (crash > 0 || safe > 0) return;
        crash = 1.8f; lives--; v = 0; say(why);
    }

    private void finish(boolean won) {
        result = won ? (place == 1 ? "YOU WIN!" : "PLACE " + place + " / 5") : "GAME OVER";
        state = OVER;
    }

    void update(float dt) {
        if (state != PLAY) return;
        if (msgTime > 0 && (msgTime -= dt) <= 0) message = "";
        updateRivals(dt);
        boolean wantJump = jump; jump = false;
        if (crash > 0) {
            crash -= dt;
            if (crash <= 0) {
                if (lives <= 0) { finish(false); return; }
                crash = 0; x = track(s); y = height(x, s); air = false; v = 4; safe = 2;
                h = (float) Math.atan((track(s + 3) - x) / 3);
            }
            return;
        }
        safe -= dt;
        steer += ((right ? 1 : 0) - (left ? 1 : 0) - steer) * Math.min(1, dt * 9);
        h = clamp(h + steer * dt * (air ? .7f : 1.9f) / (1 + v * .025f), -1.25f, 1.25f);
        if (wantJump && !air) { air = true; vy = -SLOPE[map] * v + 5.2f + v * .05f; }
        if (!air) {
            float a = 9.8f * SLOPE[map] * (float) Math.cos(h) - .4f - .003f * v * v - (Math.abs(x - track(s)) > 4.8f ? 1.1f : 0);
            if (gas) a += 6 * Math.max(0, 1 - v / 27);
            if (brake) a -= Math.min(11, 4 + v * .4f);
            v = clamp(v + a * dt, brake ? 0 : 2.5f, 33);
        }
        float old = s;
        x += sin(h) * v * dt;
        s = Math.max(0, s + (float) Math.cos(h) * v * dt);
        float g = height(x, s);
        if (air) {
            vy -= 12 * dt; y += vy * dt;
            if (y <= g) { y = g; air = false; }
        } else y = g;
        int n = (int) (s / LEN);
        for (int i = n - 1; i <= n + 1; i++)
            for (Obstacle o : obstacles(i)) {
                if (!(old < o.s && s >= o.s)) continue;
                float ox = track(o.s) + o.off, dx = Math.abs(x - ox), above = y - height(ox, o.s);
                if (o.type == 0 && dx < .9f && above < .6f) fall("ROCK!");
                if (o.type == 1 && dx < 2.2f && above < .45f) fall("LOG! JUMP EARLIER");
                if (o.type == 2 && dx < 1.6f && !air) { air = true; vy = -SLOPE[map] * v + 4 + v * .18f; say("BIG AIR"); }
            }
        if (Math.abs(x - track(s)) > 14) fall("OFF THE MOUNTAIN");
        if (s >= LENGTH[map]) finish(true);
    }

    private void updateRivals(float dt) {
        float me = x - track(s);
        float[] speed = {13.4f, 14.2f, 15, 15.8f};
        for (int i = 0; i < 4; i++) {
            Rival r = rivals[i];
            float want = speed[i] * (1 + (SLOPE[map] - .17f) * 2);
            if (r.s - s > 40) want *= .82f; else if (r.s - s < -40) want *= 1.25f;
            if (r.done) want = 0;
            r.safe -= dt;
            if (r.down > 0) {
                r.down -= dt; r.v = Math.max(0, r.v - 14 * dt); r.s += r.v * dt;
                r.y = height(track(r.s) + r.o, r.s); r.air = false;
                if (r.down <= 0) r.safe = 2;
                continue;
            }
            float to = r.lane;
            for (int k = 0; k <= 4; k++) {
                if (k == i) continue;
                float qs = k < 4 ? rivals[k].s : s, qo = k < 4 ? rivals[k].o : me, qv = k < 4 ? rivals[k].v : v;
                float d = qs - r.s, l = r.o - qo;
                if (d > -1.6f && d < 4 + r.v * .5f && Math.abs(l) < 1.5f) {
                    float side = l >= 0 ? 1 : -1;
                    if (Math.abs(qo + side * 1.7f) > 3.8f) side = -side;
                    to = qo + side * 1.7f;
                    if (d > 0 && d < 5 && Math.abs(l) < .9f) want = Math.min(want, qv * .92f);
                }
            }
            int n = (int) (r.s / LEN);
            for (int c = n; c <= n + 1; c++)
                for (Obstacle o : obstacles(c)) {
                    float d = o.s - r.s;
                    if (o.type == 0 && d > 0 && d < 6 + r.v * .5f && Math.abs(o.off - to) < 1.5f) to = o.off > 0 ? o.off - 1.8f : o.off + 1.8f;
                    if (o.type == 1 && d > 0 && d < r.v * .18f + .5f && !r.air) { r.air = true; r.vy = -SLOPE[map] * r.v + 5.5f; }
                }
            r.v += clamp(want - r.v, -9 * dt, 3.5f * dt);
            r.vo += clamp(clamp((to - r.o) * 3, -3, 3) - r.vo, -9 * dt, 9 * dt);
            r.o = clamp(r.o + r.vo * dt, -4, 4);
            r.s += r.v * dt;
            float g = height(track(r.s) + r.o, r.s);
            if (r.air) { r.vy -= 12 * dt; r.y += r.vy * dt; if (r.y <= g) { r.y = g; r.air = false; } } else r.y = g;
            if (r.s >= LENGTH[map]) r.done = true;
            if (crash <= 0 && safe <= 0 && r.safe <= 0 && touching(s - r.s, me - r.o, y - r.y)) { r.down = 2.4f; fall("CRASH WITH RIVAL!"); }
        }
        for (int i = 0; i < 4; i++)
            for (int k = i + 1; k < 4; k++) {
                Rival a = rivals[i], b = rivals[k];
                if (a.down <= 0 && b.down <= 0 && a.safe <= 0 && b.safe <= 0 && !a.done && !b.done && touching(a.s - b.s, a.o - b.o, a.y - b.y)) a.down = b.down = 2.4f;
            }
        place = 1;
        for (Rival r : rivals) if (s >= LENGTH[map] ? r.done : r.s > s) place++;
    }

    private static boolean touching(float ds, float dx, float dy) { return Math.abs(ds) < 1.45f && Math.abs(dx) < .62f && Math.abs(dy) < 1.2f; }
}
