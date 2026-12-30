package com.skyride.game;

import android.content.Context;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

final class Render implements GLSurfaceView.Renderer {
    private static final String VS = "uniform mat4 mvp,model;attribute vec3 p,n,c;varying vec3 col;varying float dist;"
            + "void main(){gl_Position=mvp*vec4(p,1.0);vec3 N=normalize(mat3(model)*n);"
            + "col=c*(vec3(0.45,0.49,0.58)+vec3(0.66,0.6,0.5)*max(dot(N,normalize(vec3(0.5,0.75,0.35))),0.0));dist=gl_Position.w;}";
    private static final String FS = "precision mediump float;uniform vec3 fog;uniform float far;varying vec3 col;varying float dist;"
            + "void main(){gl_FragColor=vec4(mix(col,fog,smoothstep(far*0.3,far,dist)),1.0);}";
    private static final float[][] SKY = {{.55f, .73f, .92f}, {.93f, .76f, .6f}, {.76f, .84f, .91f}};
    private static final int[] GRASS = {0x4f8a34, 0x9a7f34, 0xdde8ee};

    private final Context context;
    private final Game game;
    private final ExecutorService workers = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors() - 2));
    private final Map<Integer, Mesh> chunks = new HashMap<>();
    private final Map<Integer, Future<float[]>> pending = new HashMap<>();
    private final Mesh[] bike = new Mesh[3], riders = new Mesh[4];
    private Mesh hands, mountains;
    private int program, aP, aN, aC, uMvp, uModel, uFog, uFar, shownMap = -1;
    private final float[] proj = new float[16], view = new float[16], model = new float[16], tmp = new float[16], mvp = new float[16];
    private final float[] axle = new float[3];
    private long last;
    private float spin, camHeading, roll;

    Render(Context context, Game game) { this.context = context; this.game = game; }

    /** A vertex buffer on the GPU: position, normal, colour. */
    private static final class Mesh {
        final int id, count;
        Mesh(float[] data) {
            int[] ids = new int[1];
            GLES20.glGenBuffers(1, ids, 0);
            id = ids[0];
            count = data.length / 9;
            ByteBuffer b = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder());
            b.asFloatBuffer().put(data);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.length * 4, b, GLES20.GL_STATIC_DRAW);
        }
        void delete() { GLES20.glDeleteBuffers(1, new int[]{id}, 0); }
    }

    /** CPU-side geometry builder; safe to use on worker threads. */
    private static final class Builder {
        float[] d = new float[9000];
        int size;
        void vertex(float[] p, float nx, float ny, float nz, int rgb) {
            if (size + 9 > d.length) d = java.util.Arrays.copyOf(d, d.length * 2);
            d[size++] = p[0]; d[size++] = p[1]; d[size++] = p[2];
            d[size++] = nx; d[size++] = ny; d[size++] = nz;
            d[size++] = (rgb >> 16 & 255) / 255f; d[size++] = (rgb >> 8 & 255) / 255f; d[size++] = (rgb & 255) / 255f;
        }
        void tri(float[] a, float[] b, float[] c, int rgb) {
            float ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2], vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
            float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            float l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (l == 0) return;
            vertex(a, nx / l, ny / l, nz / l, rgb); vertex(b, nx / l, ny / l, nz / l, rgb); vertex(c, nx / l, ny / l, nz / l, rgb);
        }
        /** Tapered round limb or trunk between two points. */
        void tube(float[] a, float[] b, float ra, float rb, int sides, int rgb) {
            float dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
            float l = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            dx /= l; dy /= l; dz /= l;
            float ux = Math.abs(dy) < .9f ? -dz : 0, uy = Math.abs(dy) < .9f ? 0 : dz, uz = Math.abs(dy) < .9f ? dx : -dy;
            float m = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
            ux /= m; uy /= m; uz /= m;
            float wx = dy * uz - dz * uy, wy = dz * ux - dx * uz, wz = dx * uy - dy * ux;
            for (int i = 0; i < sides; i++) {
                double t = i * 2 * Math.PI / sides, u = (i + 1) * 2 * Math.PI / sides;
                float c1 = (float) Math.cos(t), s1 = (float) Math.sin(t), c2 = (float) Math.cos(u), s2 = (float) Math.sin(u);
                float[] n1 = {ux * c1 + wx * s1, uy * c1 + wy * s1, uz * c1 + wz * s1};
                float[] n2 = {ux * c2 + wx * s2, uy * c2 + wy * s2, uz * c2 + wz * s2};
                float[] p = add(a, n1, ra), q = add(a, n2, ra), r = add(b, n2, rb), o = add(b, n1, rb);
                tri(p, q, r, rgb); tri(p, r, o, rgb);
                tri(a, q, p, rgb); tri(b, o, r, rgb);
            }
        }
        static float[] add(float[] a, float[] n, float k) { return new float[]{a[0] + n[0] * k, a[1] + n[1] * k, a[2] + n[2] * k}; }
        float[] done() { return java.util.Arrays.copyOf(d, size); }
    }

    private static float[] v(float x, float y, float z) { return new float[]{x, y, z}; }

    private static int shade(int rgb, float k) {
        int r = Math.min(255, (int) ((rgb >> 16 & 255) * k)), g = Math.min(255, (int) ((rgb >> 8 & 255) * k)), b = Math.min(255, (int) ((rgb & 255) * k));
        return r << 16 | g << 8 | b;
    }

    /** One 60 m slice of mountain in a single draw call. Built off the render thread. */
    private float[] buildChunk(int n, int map) {
        Builder b = new Builder();
        Random r = new Random(n * 131L + map);
        float[] cols = {-120, -75, -45, -28, -16, -9, -5.5f, -4, -2.4f, -1, 1, 2.4f, 4, 5.5f, 9, 16, 28, 45, 75, 120};
        float len = Game.LEN, start = n * len;
        for (int i = 0; i < 30; i++) {
            float s0 = start + i * 2, s1 = s0 + 2;
            for (int j = 0; j < cols.length - 1; j++) {
                float o0 = cols[j], o1 = cols[j + 1];
                boolean road = o0 >= -4 && o1 <= 4;
                int color = shade(road ? (Math.abs(o0 + o1) / 2 > 1 && Math.abs(o0 + o1) / 2 < 2 ? 0x694529 : 0x8b603d) : GRASS[map], .86f + r.nextFloat() * .28f);
                float[] a = point(o0, s0), c = point(o1, s0), d = point(o0, s1), e = point(o1, s1);
                b.tri(a, c, d, color); b.tri(c, e, d, color);
            }
        }
        for (int i = 0; i < 150; i++) {
            float s = start + r.nextFloat() * len, o = r.nextFloat() * 7.6f - 3.8f, k = .03f + r.nextFloat() * .06f;
            float[] p = point(o, s);
            b.tube(v(p[0], p[1], p[2]), v(p[0], p[1] + k, p[2]), k * 1.8f, k * .6f, 5, shade(0x9a8f80, .7f + r.nextFloat() * .5f));
        }
        for (int i = 0; i < 90; i++) {
            float s = start + r.nextFloat() * len, o = (r.nextBoolean() ? 1 : -1) * (6.5f + r.nextFloat() * r.nextFloat() * 55), k = .7f + r.nextFloat() * .9f;
            float[] p = point(o, s);
            b.tube(p, v(p[0], p[1] + 1.8f * k, p[2]), .25f * k, .17f * k, 5, 0x5d4028);
            int green = shade(map == 1 && i % 2 == 0 ? 0xb5731f : map == 2 ? 0x3c6a62 : 0x2c6030, .8f + r.nextFloat() * .4f);
            for (int t = 0; t < 4; t++)
                b.tube(v(p[0], p[1] + (1.2f + t * 1.05f) * k, p[2]), v(p[0], p[1] + (2.9f + t * 1.05f) * k, p[2]), (1.6f - t * .32f) * k, .02f, 8, shade(green, 1 + t * .08f));
        }
        for (int i = 0; i < 260; i++) {
            float s = start + r.nextFloat() * len, o = (r.nextBoolean() ? 1 : -1) * (4.2f + r.nextFloat() * 8), k = .15f + r.nextFloat() * .3f;
            float[] p = point(o, s);
            b.tri(v(p[0] - .12f, p[1], p[2]), v(p[0] + .12f, p[1], p[2]), v(p[0], p[1] + k, p[2]), shade(GRASS[map], 1.25f));
        }
        for (Game.Obstacle o : game.obstacles(n)) {
            float[] p = point(o.off, o.s);
            if (o.type == 0) b.tube(v(p[0], p[1] - .2f, p[2]), v(p[0], p[1] + .65f, p[2]), .85f, .25f, 7, 0x807d78);
            if (o.type == 1) b.tube(v(p[0] - 2.2f, p[1] + .25f, p[2]), v(p[0] + 2.2f, p[1] + .25f, p[2]), .3f, .3f, 10, 0x7a4f2a);
            if (o.type == 2) {
                float[] a = v(p[0] - 1.5f, p[1] + .02f, p[2] + 1.6f), c = v(p[0] + 1.5f, p[1] + .02f, p[2] + 1.6f);
                float[] d = v(p[0] - 1.5f, p[1] + .5f, p[2] - .6f), e = v(p[0] + 1.5f, p[1] + .5f, p[2] - .6f);
                b.tri(a, c, d, 0xc99a54); b.tri(c, e, d, 0xc99a54);
            }
        }
        if (n % 5 == 2) { // giant stone bridge with a true arch over the trail
            float z = -(start + 30), cx = game.track(start + 30), y = game.base(start + 30);
            for (int i = 0; i < 24; i++) {
                double t = i * Math.PI / 24, u = (i + 1) * Math.PI / 24;
                b.tube(v(cx + 22 * (float) Math.cos(t), y + 3 + 22 * (float) Math.sin(t), z), v(cx + 22 * (float) Math.cos(u), y + 3 + 22 * (float) Math.sin(u), z), 1.8f, 1.8f, 8, 0xb5ab98);
            }
            for (float px : new float[]{-80, -52, -22, 22, 52, 80}) b.tube(v(cx + px, y - 40, z), v(cx + px, y + 28, z), 3, 2.6f, 10, 0xaaa08e);
            b.tube(v(cx - 100, y + 28, z), v(cx + 100, y + 28, z), 2.2f, 2.2f, 4, 0xc3baa7);
        }
        float end = game.track(Game.LENGTH[map]);
        if ((int) (Game.LENGTH[map] / len) == n) {
            float z = -Game.LENGTH[map], y = game.base(Game.LENGTH[map]);
            for (float side : new float[]{-5, 5}) b.tube(v(end + side, y - 1, z), v(end + side, y + 5, z), .25f, .25f, 8, 0xffd21f);
            b.tube(v(end - 5, y + 4.6f, z), v(end + 5, y + 4.6f, z), .45f, .45f, 4, 0xd93a2b);
        }
        return b.done();
    }

    private float[] point(float offset, float s) {
        float x = game.track(s) + offset;
        return v(x, game.height(x, s), -s);
    }

    private static float[] buildMountains() {
        Builder b = new Builder();
        int a = 120, rings = 10;
        float[][][] p = new float[a + 1][rings + 1][];
        for (int i = 0; i <= a; i++)
            for (int j = 0; j <= rings; j++) {
                double t = i % a * 2 * Math.PI / a, m = Math.sin(Math.PI * j / rings);
                double h = m * (150 + 65 * Math.sin(t * 5 + 1) + 40 * Math.sin(t * 11 + j * .7) + 18 * Math.sin(t * 29 + j * 2));
                float rad = 420 + j * 30;
                p[i][j] = v(rad * (float) Math.sin(t), (float) h - 140, rad * (float) Math.cos(t));
            }
        for (int i = 0; i < a; i++)
            for (int j = 0; j < rings; j++) {
                float h = (p[i][j][1] + p[i + 1][j + 1][1]) / 2;
                int c = h > 15 ? 0xe9eef5 : h > -60 ? 0x7d7a7c : 0x54705c;
                b.tri(p[i][j], p[i][j + 1], p[i + 1][j], c); b.tri(p[i][j + 1], p[i + 1][j + 1], p[i + 1][j], c);
            }
        return b.done();
    }

    private static float[] buildRider(int jersey) {
        Builder b = new Builder();
        int dark = 0x1c1e24, skin = 0xd9a17c, frame = shade(jersey, .8f);
        for (float z : new float[]{-.55f, .52f})
            for (int i = 0; i < 20; i++) {
                double t = i * Math.PI / 10, u = (i + 1) * Math.PI / 10;
                b.tube(v(0, .36f + .31f * (float) Math.sin(t), z + .31f * (float) Math.cos(t)), v(0, .36f + .31f * (float) Math.sin(u), z + .31f * (float) Math.cos(u)), .048f, .048f, 6, dark);
                if (i % 4 == 0) b.tube(v(0, .36f, z), v(0, .36f + .3f * (float) Math.sin(t), z + .3f * (float) Math.cos(t)), .006f, .006f, 3, 0xb9c0c9);
            }
        float[][] frameLines = {{0, .36f, .52f, 0, .42f, .08f}, {0, .42f, .08f, 0, .86f, -.3f}, {0, .42f, .08f, 0, .85f, .22f}, {0, .8f, .2f, 0, .88f, -.3f}, {0, .36f, .52f, 0, .8f, .2f}, {0, .98f, -.32f, 0, .36f, -.55f}};
        for (float[] f : frameLines) b.tube(v(f[0], f[1], f[2]), v(f[3], f[4], f[5]), .03f, .03f, 7, frame);
        b.tube(v(-.34f, 1.02f, -.3f), v(.34f, 1.02f, -.3f), .02f, .02f, 6, dark);
        for (float k : new float[]{-1, 1}) {
            float[] hip = v(k * .1f, 1.02f, .21f), knee = v(k * .14f, .75f, -.1f + k * .04f), foot = v(k * .14f, .42f, .08f + k * .1f);
            b.tube(hip, knee, .095f, .06f, 10, 0x232c40);
            b.tube(knee, foot, .062f, .035f, 10, skin);
            b.tube(v(foot[0], foot[1], foot[2] + .05f), v(foot[0], foot[1] - .01f, foot[2] - .15f), .055f, .045f, 8, dark);
            b.tube(v(k * .2f, 1.43f, -.09f), v(k * .32f, 1.21f, -.12f), .075f, .05f, 10, jersey);
            b.tube(v(k * .32f, 1.21f, -.12f), v(k * .29f, 1.04f, -.29f), .05f, .03f, 10, skin);
            b.tube(v(k * .29f, 1.05f, -.27f), v(k * .29f, 1.02f, -.33f), .045f, .045f, 8, dark);
        }
        b.tube(v(0, .98f, .23f), v(0, 1.2f, .08f), .13f, .15f, 12, jersey);
        b.tube(v(0, 1.2f, .08f), v(0, 1.46f, -.11f), .15f, .22f, 12, jersey);
        b.tube(v(0, 1.45f, -.11f), v(0, 1.6f, -.18f), .055f, .05f, 8, skin);
        b.tube(v(0, 1.57f, -.2f), v(0, 1.7f, -.21f), .07f, .1f, 12, skin);
        b.tube(v(0, 1.69f, -.19f), v(0, 1.8f, -.19f), .125f, .06f, 14, jersey);
        return b.done();
    }

    private static float[] buildHands() {
        Builder b = new Builder();
        for (float k : new float[]{-1, 1}) {
            float x = k * .28f;
            for (int i = 0; i < 4; i++) {
                float fx = x + (i - 1.5f) * .022f;
                b.tube(v(fx, -.392f, -.775f), v(fx, -.385f, -.815f), .011f, .011f, 7, 0x3a3e48);
                b.tube(v(fx, -.385f, -.815f), v(fx, -.43f, -.842f), .011f, .01f, 7, 0x2b2e36);
            }
            b.tube(v(x, -.4f, -.78f), v(x + k * .008f, -.405f, -.71f), .046f, .032f, 10, 0x2b2e36);
            b.tube(v(x - k * .035f, -.41f, -.755f), v(x - k * .045f, -.45f, -.815f), .016f, .012f, 8, 0x2b2e36);
            b.tube(v(x + k * .008f, -.405f, -.72f), v(k * .31f, -.56f, -.6f), .03f, .047f, 12, 0xd9a17c);
            b.tube(v(k * .31f, -.56f, -.6f), v(k * .33f, -.72f, -.45f), .055f, .062f, 12, 0x1d4f86);
        }
        return b.done();
    }

    private void loadBike() {
        try (DataInputStream in = new DataInputStream(context.getAssets().open("bike.bin"))) {
            for (int i = 0; i < 3; i++) axle[i] = in.readFloat();
            for (int group = 0; group < 3; group++) {
                byte[] raw = new byte[in.readInt() * 4];
                in.readFully(raw);
                float[] data = new float[raw.length / 4];
                ByteBuffer.wrap(raw).asFloatBuffer().get(data);
                bike[group] = new Mesh(data);
            }
        } catch (IOException e) {
            throw new IllegalStateException("bike.bin is missing from assets", e);
        }
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, VS));
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, FS));
        GLES20.glLinkProgram(program);
        aP = GLES20.glGetAttribLocation(program, "p");
        aN = GLES20.glGetAttribLocation(program, "n");
        aC = GLES20.glGetAttribLocation(program, "c");
        uMvp = GLES20.glGetUniformLocation(program, "mvp");
        uModel = GLES20.glGetUniformLocation(program, "model");
        uFog = GLES20.glGetUniformLocation(program, "fog");
        uFar = GLES20.glGetUniformLocation(program, "far");
        chunks.clear();
        pending.clear();
        loadBike();
        hands = new Mesh(buildHands());
        mountains = new Mesh(buildMountains());
        int[] colors = {0xd92b2b, 0xf2b600, 0x23a455, 0x8b46c9};
        for (int i = 0; i < 4; i++) riders[i] = new Mesh(buildRider(colors[i]));
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        last = System.nanoTime();
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
        float aspect = (float) width / height;
        Matrix.perspectiveM(proj, 0, aspect < 1 ? 85 : 70, aspect, .1f, 1200);
    }

    private void stream() {
        if (shownMap != game.map) {
            for (Mesh m : chunks.values()) m.delete();
            chunks.clear();
            pending.clear();
            shownMap = game.map;
        }
        final int map = shownMap, n = (int) (game.s / Game.LEN);
        for (Iterator<Map.Entry<Integer, Mesh>> it = chunks.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, Mesh> e = it.next();
            if (e.getKey() < n - 1 || e.getKey() > n + 6) { e.getValue().delete(); it.remove(); }
        }
        for (int i = Math.max(0, n - 1); i <= n + 6; i++) {
            if (chunks.containsKey(i)) continue;
            final int index = i;
            Future<float[]> job = pending.get(i);
            if (job == null) pending.put(i, workers.submit(() -> buildChunk(index, map)));
            else if (job.isDone()) {
                try { chunks.put(i, new Mesh(job.get())); } catch (Exception e) { throw new IllegalStateException(e); }
                pending.remove(i);
            }
        }
    }

    private void draw(Mesh mesh, float[] viewProjection, float far) {
        Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0);
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
        GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0);
        GLES20.glUniform1f(uFar, far);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh.id);
        int[] attributes = {aP, aN, aC};
        for (int i = 0; i < 3; i++) {
            GLES20.glEnableVertexAttribArray(attributes[i]);
            GLES20.glVertexAttribPointer(attributes[i], 3, GLES20.GL_FLOAT, false, 36, i * 12);
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.count);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        long now = System.nanoTime();
        float dt = Math.min((now - last) / 1e9f, .05f);
        last = now;
        for (int i = 0; i < 2; i++) game.update(dt / 2);
        stream();

        float[] sky = SKY[game.map];
        GLES20.glClearColor(sky[0], sky[1], sky[2], 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        GLES20.glUseProgram(program);
        GLES20.glUniform3f(uFog, sky[0], sky[1], sky[2]);

        float fallen = game.crash > 0 ? Math.min(1, (1.8f - game.crash) * 1.8f) : 0;
        float k = Math.min(1, 9 * dt), slope = Game.SLOPE[game.map];
        camHeading += (game.h - camHeading) * k;
        roll += ((game.state == Game.PLAY ? -game.steer * .2f * Math.min(1, game.v / 14) : 0) - roll) * k;
        float pitch = -(float) Math.atan(slope) * .8f - .08f, camY = game.y + 1.7f - fallen * .85f;
        float[] vp = new float[16];
        Matrix.setIdentityM(view, 0);
        Matrix.rotateM(view, 0, (float) Math.toDegrees(-roll - fallen * 1.1f), 0, 0, 1);
        Matrix.rotateM(view, 0, (float) Math.toDegrees(-pitch), 1, 0, 0);
        Matrix.rotateM(view, 0, (float) Math.toDegrees(camHeading), 0, 1, 0);
        Matrix.translateM(view, 0, -game.x, -camY, game.s);
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0);

        Matrix.setIdentityM(model, 0);
        Matrix.translateM(model, 0, game.x, camY, -game.s);
        draw(mountains, vp, 5000);
        Matrix.setIdentityM(model, 0);
        for (Mesh m : chunks.values()) draw(m, vp, 340);

        for (int i = 0; i < 4; i++) {
            Game.Rival r = game.rivals[i];
            if (r.s < game.s - 20 || r.s > game.s + 300) continue;
            float rx = game.track(r.s) + r.o;
            float yaw = (float) Math.atan((game.track(r.s + 2) - game.track(r.s - 2)) / 4);
            float tilt = (float) Math.atan2(game.height(rx, r.s + .55f) - game.height(rx, r.s - .52f), 1.07);
            float down = r.down > 0 ? Math.max(0, Math.min(1, Math.min((2.4f - r.down) * 3.5f, r.down * 2.5f))) : 0;
            Matrix.setIdentityM(model, 0);
            Matrix.translateM(model, 0, rx + down * .45f, r.y + .03f + down * .4f, -r.s);
            Matrix.rotateM(model, 0, (float) Math.toDegrees(-yaw), 0, 1, 0);
            Matrix.rotateM(model, 0, (float) Math.toDegrees(r.air ? -Math.atan(slope) : tilt), 1, 0, 0);
            Matrix.rotateM(model, 0, down * 80, 0, 0, 1);
            draw(riders[i], vp, 340);
        }

        // The player's bike is drawn last in camera space, so it can never sink into the ground.
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT);
        spin = (spin - (game.state == Game.PLAY ? game.v * dt / .337f : 0)) % 6.2832f;
        float lift = .16f - fallen * .3f;
        Matrix.setIdentityM(model, 0);
        Matrix.translateM(model, 0, 0, lift, 0);
        draw(bike[2], proj, 5000);
        Matrix.translateM(model, 0, 0, -.45f, -.86f);
        Matrix.rotateM(model, 0, -game.steer * 13, 0, 1, 0);
        Matrix.translateM(model, 0, 0, .45f, .86f);
        draw(bike[0], proj, 5000);
        draw(hands, proj, 5000);
        System.arraycopy(model, 0, tmp, 0, 16);
        Matrix.translateM(model, 0, axle[0], axle[1], axle[2]);
        Matrix.rotateM(model, 0, (float) Math.toDegrees(spin), 1, 0, 0);
        draw(bike[1], proj, 5000);
        System.arraycopy(tmp, 0, model, 0, 16);
    }
}
