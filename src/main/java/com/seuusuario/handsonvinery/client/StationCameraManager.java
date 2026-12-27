package com.seuusuario.handsonvinery.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.Optional;

/** Transição suave da câmera, raycast do mouse e projeção 3D → tela. */
public final class StationCameraManager {
    private static final double DURATION_NANOS = 350_000_000.0;

    public record Pose(Vec3d pos, float yaw, float pitch) {}

    private static StationFocus focus;
    private static boolean closing;
    private static long start;
    private static double startBlend;

    private StationCameraManager() {}

    public static void open(StationFocus next) {
        startBlend = focus == null ? 0 : blend();
        focus = next;
        closing = false;
        start = System.nanoTime();
    }

    public static void close() {
        if (focus == null || closing) return;
        startBlend = blend();
        closing = true;
        start = System.nanoTime();
    }

    public static void reset() {
        focus = null;
        closing = false;
    }

    public static boolean isActive() {
        return focus != null;
    }

    private static double blend() {
        double t = MathHelper.clamp((System.nanoTime() - start) / DURATION_NANOS, 0, 1);
        double eased = 1 - Math.pow(1 - t, 3);
        return MathHelper.lerp(eased, startBlend, closing ? 0.0 : 1.0);
    }

    public static Pose apply(Vec3d pos, float yaw, float pitch) {
        if (focus == null) return null;
        if (closing && System.nanoTime() - start >= DURATION_NANOS) {
            focus = null;
            return null;
        }
        float t = (float) blend();
        return new Pose(pos.lerp(focus.cameraPos(), t),
                MathHelper.lerpAngleDegrees(t, yaw, focus.yaw()),
                MathHelper.lerp(t, pitch, focus.pitch()));
    }

    public static double fov(double original) {
        return focus == null ? original : MathHelper.lerp(blend(), original, focus.fov());
    }

    private static Vec3d forward() {
        return Vec3d.fromPolar(focus.pitch(), focus.yaw());
    }

    private static Vec3d right() {
        return Vec3d.fromPolar(0, focus.yaw() + 90);
    }

    /** Direção do raio que sai da câmera e passa pelo cursor. */
    private static Vec3d ray(double mouseX, double mouseY) {
        var window = MinecraftClient.getInstance().getWindow();
        double nx = 2 * mouseX / window.getScaledWidth() - 1;
        double ny = 1 - 2 * mouseY / window.getScaledHeight();
        double tan = Math.tan(Math.toRadians(focus.fov()) / 2);
        double aspect = (double) window.getFramebufferWidth() / window.getFramebufferHeight();
        Vec3d forward = forward(), right = right(), up = right.crossProduct(forward);
        return forward.add(right.multiply(nx * tan * aspect)).add(up.multiply(ny * tan)).normalize();
    }

    /** Distância até a caixa ao longo do raio do cursor, ou vazio. */
    public static Optional<Double> raycast(double mouseX, double mouseY, Box box) {
        if (focus == null) return Optional.empty();
        Vec3d from = focus.cameraPos();
        return box.raycast(from, from.add(ray(mouseX, mouseY).multiply(8))).map(from::distanceTo);
    }

    /** Ponto em que o raio do cursor cruza a altura dada, ou vazio. */
    public static Optional<Vec3d> hitPlane(double mouseX, double mouseY, double height) {
        if (focus == null) return Optional.empty();
        Vec3d from = focus.cameraPos(), dir = ray(mouseX, mouseY);
        if (Math.abs(dir.y) < 1.0e-4) return Optional.empty();
        double t = (height - from.y) / dir.y;
        return t > 0 ? Optional.of(from.add(dir.multiply(t))) : Optional.empty();
    }

    /** Coordenadas de tela (escaladas) de um ponto do mundo; null se atrás da câmera. */
    public static double[] projectToScreen(Vec3d point) {
        if (focus == null) return null;
        var window = MinecraftClient.getInstance().getWindow();
        Vec3d forward = forward(), right = right(), up = right.crossProduct(forward);
        Vec3d v = point.subtract(focus.cameraPos());
        double z = v.dotProduct(forward);
        if (z <= 0.01) return null;
        double tan = Math.tan(Math.toRadians(focus.fov()) / 2);
        double aspect = (double) window.getFramebufferWidth() / window.getFramebufferHeight();
        double nx = v.dotProduct(right) / (z * tan * aspect);
        double ny = v.dotProduct(up) / (z * tan);
        return new double[]{(nx + 1) / 2 * window.getScaledWidth(), (1 - ny) / 2 * window.getScaledHeight()};
    }
}
