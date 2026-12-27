package com.seuusuario.handsonvinery.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Física simples dos ingredientes dentro do barril ou do cesto: caem, quicam nas paredes,
 * boiam, giram com a correnteza e são empurrados pelo graveto.
 * Coordenadas em blocos, relativas ao centro: x para a direita da câmera, z para a câmera.
 */
final class ItemPhysics {
    private static final double STEP = 1.0 / 120;
    private static final double GRAVITY = 6.0;
    private static final double STICK_RADIUS = 0.035;

    static final class Body {
        /** Slot do inventário. */
        final int slot;
        final Object item;
        double x, y, z, vx, vy, vz;
        double yaw, spin, tilt, tiltSpeed;
        /** Raio horizontal e meia altura. */
        double radius = 0.075, half = 0.02;
        /** Segundos até ser jogado; enquanto isso não aparece. */
        double delay;
        double squash = 1;
        boolean wet, upright;
        /** Pedacinho que se soltou de um ingrediente. */
        boolean crumb;
        /** Escolhe o pedaço da textura mostrado. */
        int seed;
        /** 0 a 1: quanto está destacado pelo mouse. */
        double hover;

        Body(int slot, Object item) {
            this.slot = slot;
            this.item = item;
        }
    }

    final List<Body> bodies = new ArrayList<>();
    /** Posições onde algo acabou de cair na água. */
    final List<double[]> splashes = new ArrayList<>();
    private final Random random = new Random();
    private final double wallX, wallZ, rim;
    double floor;
    /** Altura da superfície, ou negativo se não há líquido. */
    double liquid = -1;
    /** Parte de baixo da tampa da prensa. */
    double ceiling = 10;
    /** Velocidade da correnteza, em radianos por segundo. */
    double swirl;
    boolean stick;
    double stickX, stickZ, stickVX, stickVZ;
    private double pending;

    ItemPhysics(double wallX, double wallZ, double floor, double rim) {
        this.wallX = wallX;
        this.wallZ = wallZ;
        this.floor = floor;
        this.rim = rim;
    }

    private double between(double a, double b) {
        return a + random.nextDouble() * (b - a);
    }

    /** Novo item jogado de cima, vindo do lado da câmera. */
    Body drop(Body body) {
        body.x = between(-0.1, 0.1);
        body.z = between(0.1, 0.2);
        body.y = rim + between(0.35, 0.5);
        body.vx = between(-0.25, 0.25);
        body.vz = between(-0.5, -0.2);
        body.vy = between(0.2, 0.7);
        body.spin = between(-6, 6);
        body.tiltSpeed = between(4, 9);
        body.wet = false;
        bodies.add(body);
        return body;
    }

    /** Item que já estava lá quando a estação foi aberta. */
    /** Solta um pedacinho ao lado de um ingrediente. */
    Body crumble(Body from) {
        Body crumb = new Body(from.slot, from.item);
        crumb.crumb = true;
        crumb.radius = 0.028;
        crumb.half = 0.012;
        crumb.seed = random.nextInt(1 << 20);
        // solta perto do ingrediente e é arremessado para um lado qualquer
        double away = between(0, Math.PI * 2), speed = between(0.35, 0.7);
        crumb.x = Math.max(-wallX + 0.03, Math.min(wallX - 0.03, from.x + Math.cos(away) * 0.08));
        crumb.y = from.y + 0.01;
        crumb.z = Math.max(-wallZ + 0.03, Math.min(wallZ - 0.03, from.z + Math.sin(away) * 0.08));
        crumb.vx = Math.cos(away) * speed;
        crumb.vz = Math.sin(away) * speed;
        crumb.vy = between(0, 0.3);
        crumb.spin = between(-5, 5);
        crumb.wet = from.wet;
        bodies.add(crumb);
        return crumb;
    }

    Body rest(Body body) {
        // em roda, como no barril do Hands-On Delight
        double angle = bodies.size() * 2.4;
        body.x = Math.cos(angle) * Math.min(0.2, wallX - body.radius);
        body.z = Math.sin(angle) * Math.min(0.2, wallZ - body.radius);
        body.y = liquid > 0 ? liquid : floor + body.half;
        body.yaw = between(0, Math.PI * 2);
        body.tilt = body.upright ? 0 : Math.PI / 2;
        body.wet = liquid > 0;
        bodies.add(body);
        return body;
    }

    void update(double seconds) {
        pending += Math.min(seconds, 0.1);
        while (pending >= STEP) {
            pending -= STEP;
            step(STEP);
        }
    }

    private void step(double dt) {
        for (Body b : bodies) {
            if (b.delay > 0) {
                b.delay -= dt;
                continue;
            }
            boolean inLiquid = liquid > 0 && b.y <= liquid + 0.02;
            if (inLiquid && !b.wet) {
                b.wet = true;
                splashes.add(new double[]{b.x, liquid, b.z});
                b.vy *= 0.3;
                b.spin *= 0.4;
            }
            if (inLiquid) {
                double target = liquid - 0.005;
                b.vy += ((target - b.y) * 55 - b.vy * 6) * dt;
                double blend = Math.min(1, 3.5 * dt);
                b.vx += (b.z * swirl - b.vx) * blend;
                b.vz += (-b.x * swirl - b.vz) * blend;
                b.spin += (swirl * 0.6 - b.spin) * blend;
                if (b.crumb) { // a agitação espalha os pedacinhos
                    double shake = (0.6 + Math.abs(swirl) * 0.5) * dt;
                    b.vx += between(-1, 1) * shake * 4;
                    b.vz += between(-1, 1) * shake * 4;
                }
            } else {
                b.vy -= GRAVITY * dt;
            }
            b.x += b.vx * dt;
            b.y += b.vy * dt;
            b.z += b.vz * dt;
            b.yaw += b.spin * dt;

            boolean grounded = false;
            double half = b.half * b.squash;
            if (b.y - half <= floor) {
                b.y = floor + half;
                grounded = true;
                b.vy = b.vy < -0.5 ? -b.vy * 0.35 : 0;
                double friction = Math.exp(-9 * dt);
                b.vx *= friction;
                b.vz *= friction;
                b.spin *= friction;
            }
            // a tampa da prensa esmaga o que estiver embaixo
            double room = (ceiling - floor) / (2 * b.half);
            b.squash = Math.max(0.3, Math.min(1, room));
            if (b.y + b.half * b.squash > ceiling) {
                b.y = Math.max(floor + b.half * b.squash, ceiling - b.half * b.squash);
                b.vy = Math.min(b.vy, 0);
            }

            double rest = b.upright ? 0 : Math.PI / 2;
            if (inLiquid || grounded) { // assenta deitado (ou em pé, na prensa)
                double turns = Math.round((b.tilt - rest) / (Math.PI * 2)) * Math.PI * 2;
                b.tilt += (rest + turns - b.tilt) * Math.min(1, 6 * dt);
                b.tiltSpeed = 0;
            } else {
                b.tilt += b.tiltSpeed * dt;
            }

            if (b.y < rim + 0.05) collideWalls(b);
        }
        separate();
        pushWithStick();
    }

    private void collideWalls(Body b) {
        double limit = wallX - b.radius;
        if (b.x > limit) {
            b.x = limit;
            b.vx = -Math.abs(b.vx) * 0.5;
        } else if (b.x < -limit) {
            b.x = -limit;
            b.vx = Math.abs(b.vx) * 0.5;
        }
        limit = wallZ - b.radius;
        if (b.z > limit) {
            b.z = limit;
            b.vz = -Math.abs(b.vz) * 0.5;
        } else if (b.z < -limit) {
            b.z = -limit;
            b.vz = Math.abs(b.vz) * 0.5;
        }
    }

    /** Distância que os pedacinhos tentam manter uns dos outros. */
    private static final double CRUMB_SPACE = 0.13;

    private void separate() {
        for (int i = 0; i < bodies.size(); i++) {
            for (int j = i + 1; j < bodies.size(); j++) {
                Body a = bodies.get(i), b = bodies.get(j);
                if (a.delay > 0 || b.delay > 0) continue;
                boolean crumbs = a.crumb && b.crumb;
                double dx = b.x - a.x, dz = b.z - a.z;
                double distance = Math.sqrt(dx * dx + dz * dz);
                double overlap = (crumbs ? CRUMB_SPACE : a.radius + b.radius) - distance;
                if (overlap <= 0 || Math.abs(a.y - b.y) > a.half + b.half + 0.08) continue;
                if (distance < 1.0e-6) {
                    double any = between(0, Math.PI * 2);
                    dx = Math.cos(any);
                    dz = Math.sin(any);
                    distance = 1;
                }
                double nx = dx / distance, nz = dz / distance;
                // um pedacinho não empurra um ingrediente inteiro, só o contrário
                double shareA = a.crumb == b.crumb ? 0.5 : a.crumb ? 1 : 0;
                double push = overlap * (crumbs ? 0.12 : 0.5);
                move(a, -nx * push * shareA, -nz * push * shareA);
                move(b, nx * push * (1 - shareA), nz * push * (1 - shareA));
            }
        }
    }

    private void move(Body body, double dx, double dz) {
        body.x += dx;
        body.z += dz;
        body.vx += dx * 4;
        body.vz += dz * 4;
        if (body.y < rim) collideWalls(body);
    }

    private void pushWithStick() {
        if (!stick) return;
        for (Body b : bodies) {
            if (b.y > rim || b.delay > 0) continue;
            double dx = b.x - stickX, dz = b.z - stickZ;
            double distance = Math.sqrt(dx * dx + dz * dz);
            double reach = b.radius + STICK_RADIUS;
            if (distance < reach + 0.08) { // o que está por perto é arrastado junto
                b.vx += (stickVX - b.vx) * 0.035;
                b.vz += (stickVZ - b.vz) * 0.035;
            }
            if (distance >= reach || distance < 1.0e-6) continue;
            double push = reach - distance;
            b.x += dx / distance * push;
            b.z += dz / distance * push;
            b.vx += dx / distance * push * 8;
            b.vz += dz / distance * push * 8;
            b.spin += swirl * 0.05;
            collideWalls(b);
        }
    }
}
