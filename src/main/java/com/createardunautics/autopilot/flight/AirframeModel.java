package com.createardunautics.autopilot.flight;

import java.util.ArrayList;
import java.util.List;

/**
 * The aircraft worked out from its sails while it stands on the ground
 */
public final class AirframeModel {

    /**
     * One sail block where it stands now in world space with Sable's three scalars for it
     */
    public record Sail(double x, double y, double z, double nx, double ny, double nz,
            double normal, double lift, double drag) {
    }

    /**
     * The aircraft's axes and centre of mass in world space with its mass and inertia
     */
    public record Frame(double[] fwd, double[] right, double[] up, double[] com, double mass, double[] inertia) {
    }

    /** Force and moment about the centre of mass in world space at unit air pressure */
    public static final class Loads {
        public final double[] force = new double[3];
        public final double[] moment = new double[3];
    }

    // probing speed m/s and turn rate rad/s and incidence rad
    private static final double SPEED = 20.0, TURNING = 0.1, INCIDENCE = 0.06;
    // a channel weaker than this per unit of pressure times airspeed does nothing
    private static final double MIN_POWER = 0.001;
    private static final double CROSSED = 3.0;

    private AirframeModel() {
    }

    public static Loads airLoad(List<Sail> sails, double[] com, double[] v, double[] w, AeroLaw law) {
        Loads out = new Loads();
        for (Sail s : sails) {
            double rx = s.x() - com[0], ry = s.y() - com[1], rz = s.z() - com[2];
            double ux = v[0] + w[1] * rz - w[2] * ry;
            double uy = v[1] + w[2] * rx - w[0] * rz;
            double uz = v[2] + w[0] * ry - w[1] * rx;
            double along = s.nx() * ux + s.ny() * uy + s.nz() * uz;
            double speed = Math.sqrt(ux * ux + uy * uy + uz * uz);
            double k = -(s.normal() * along + s.lift() * speed);
            double drag = s.drag();
            if (law.square()) {
                k = -(s.normal() * law.normalTune() * law.normal(along) + s.lift() * law.liftTune() * law.lift(speed));
                drag = s.drag() * law.dragTune() * speed;
            }
            double fx = s.nx() * k - drag * ux;
            double fy = s.ny() * k - drag * uy;
            double fz = s.nz() * k - drag * uz;
            out.force[0] += fx;
            out.force[1] += fy;
            out.force[2] += fz;
            out.moment[0] += ry * fz - rz * fy;
            out.moment[1] += rz * fx - rx * fz;
            out.moment[2] += rx * fy - ry * fx;
        }
        return out;
    }

    // deflected holds roll then pitch then yaw with null for a channel not moved
    public static AxisCheck assess(Frame frame, List<Sail> neutral, List<List<Sail>> deflected, double travel, AeroLaw law) {
        double[] fwd = frame.fwd(), right = frame.right(), up = frame.up();
        // roll right about the nose and pitch up about the right wing and yaw right about down
        double[][] axis = {fwd, right, {-up[0], -up[1], -up[2]}};
        double[] still = new double[3];
        Loads level = airLoad(neutral, frame.com(), scale(fwd, SPEED), still, law);
        // under the lift fix an edge-on sail gives no slope so probe at a little incidence
        double[] v = law.square() ? nosedAt(fwd, up, INCIDENCE) : scale(fwd, SPEED);
        Loads rest = airLoad(neutral, frame.com(), v, still, law);
        double control = law.control(SPEED);

        double[] sign = new double[3];
        double[] power = new double[3];
        double[] damping = new double[3];
        boolean[] crossed = new boolean[3];
        double rudRoll = Double.NaN;
        for (int c = 0; c < 3; c++) {
            double inertia = Math.max(frame.inertia()[c], 1.0E-6);
            Loads turning = airLoad(neutral, frame.com(), v, scale(axis[c], TURNING), law);
            damping[c] = Math.max(0.0, -dot(sub(turning.moment, rest.moment), axis[c]) / inertia / TURNING / law.damping(SPEED));
            List<Sail> moved = c < deflected.size() ? deflected.get(c) : null;
            if (moved == null || travel == 0.0) {
                continue;
            }
            double[] change = sub(airLoad(moved, frame.com(), v, still, law).moment, rest.moment);
            double own = 0.0, other = 0.0, rolls = 0.0;
            for (int j = 0; j < 3; j++) {
                double acc = dot(change, axis[j]) / Math.max(frame.inertia()[j], 1.0E-6) / (travel * control);
                if (j == c) {
                    own = acc;
                } else {
                    other = Math.max(other, Math.abs(acc));
                }
                if (j == 0) {
                    rolls = Math.abs(acc);
                }
            }
            power[c] = own;
            // the same angular acceleration at the probing speed whatever the law's units
            double least = MIN_POWER * SPEED / control;
            if (Math.abs(own) >= least) {
                sign[c] = Math.signum(own);
            }
            crossed[c] = other >= least && other > CROSSED * Math.abs(own);
            if (c == 2 && (Math.abs(own) >= least || rolls >= least)) {
                rudRoll = Math.min(rolls / Math.max(Math.abs(own), 1.0E-9), 99.0);
            }
        }

        double pitchInertia = Math.max(frame.inertia()[1], 1.0E-6);
        double mass = Math.max(frame.mass(), 1.0E-6);
        Loads nosed = airLoad(neutral, frame.com(), nosedAt(fwd, up, INCIDENCE), still, law);
        double pitchM;
        double trimAoa;
        if (law.square()) {
            // the moment is no straight line here so its slope where it flies and trim by search
            Loads more = airLoad(neutral, frame.com(), nosedAt(fwd, up, 2.0 * INCIDENCE), still, law);
            pitchM = dot(sub(more.moment, nosed.moment), right) / pitchInertia / (INCIDENCE * control);
            trimAoa = Double.NaN;
            double before = Double.NaN;
            for (double a = -0.26; a <= 0.36; a += 0.01) {
                double m = dot(airLoad(neutral, frame.com(), nosedAt(fwd, up, a), still, law).moment, right);
                if (!Double.isNaN(before) && before > 0.0 && m <= 0.0) {
                    trimAoa = a - 0.01 * m / (m - before) - 0.01;
                    break;
                }
                before = m;
            }
        } else {
            pitchM = dot(sub(nosed.moment, rest.moment), right) / pitchInertia / (INCIDENCE * SPEED);
            double atRest = dot(rest.moment, right) / pitchInertia / SPEED;
            trimAoa = pitchM < -1.0E-6 ? -atRest / pitchM : Double.NaN;
        }
        double liftC0 = dot(level.force, up) / (mass * law.lift(SPEED));
        double liftC1 = (dot(nosed.force, up) - dot(level.force, up)) / (mass * law.normal(SPEED * Math.sin(INCIDENCE)));
        double liftC2 = 0.0;
        if (law.square()) {
            Loads more = airLoad(neutral, frame.com(), nosedAt(fwd, up, 2.0 * INCIDENCE), still, law);
            double d1 = (dot(nosed.force, up) - dot(level.force, up)) / mass;
            double d2 = (dot(more.force, up) - dot(level.force, up)) / mass;
            double n1 = law.normal(SPEED * Math.sin(INCIDENCE)), n2 = law.normal(SPEED * Math.sin(2.0 * INCIDENCE));
            double s1 = SPEED * SPEED * Math.sin(INCIDENCE), s2 = SPEED * SPEED * Math.sin(2.0 * INCIDENCE);
            double det = n1 * s2 - n2 * s1;
            if (Math.abs(det) > 1.0E-9) {
                liftC1 = Math.max(0.0, (d1 * s2 - d2 * s1) / det);
                liftC2 = Math.max(0.0, (n1 * d2 - n2 * d1) / det);
            }
        }
        double[] balance = balance(frame, neutral, deflected.size() > 1 ? deflected.get(1) : null, law);
        return new AxisCheck(sign, power, damping, crossed, pitchM, trimAoa, liftC0, liftC1, liftC2, neutral.size(),
                balance[0], balance[1], balance[2], travel, SPEED, law.square() ? INCIDENCE : 0.0, rudRoll);
    }

    // Returns a and b for TrimIdent and 1 for a tail or -1 for a canard
    private static double[] balance(Frame frame, List<Sail> neutral, List<Sail> pitched, AeroLaw law) {
        double[] none = {Double.NaN, Double.NaN, 1.0};
        if (pitched == null || pitched.size() != neutral.size()) {
            return none;
        }
        List<Sail> moving = new ArrayList<>();
        List<Sail> fixed = new ArrayList<>();
        for (int i = 0; i < neutral.size(); i++) {
            Sail at = neutral.get(i), then = pitched.get(i);
            double dx = at.nx() - then.nx(), dy = at.ny() - then.ny(), dz = at.nz() - then.nz();
            (dx * dx + dy * dy + dz * dz > 1.0E-6 ? moving : fixed).add(at);
        }
        if (moving.isEmpty()) {
            return none;
        }
        double[] fwd = frame.fwd(), right = frame.right(), up = frame.up();
        double[] still = new double[3];
        double probe = 2.0 * INCIDENCE;
        double[] level = scale(fwd, SPEED);
        double[] nosed = nosedAt(fwd, up, probe);
        double fixedLevel = dot(airLoad(fixed, frame.com(), level, still, law).moment, right);
        double fixedNosed = dot(airLoad(fixed, frame.com(), nosed, still, law).moment, right);
        double movingLevel = dot(airLoad(moving, frame.com(), level, still, law).moment, right);
        double movingNosed = dot(airLoad(moving, frame.com(), nosed, still, law).moment, right);
        double across = law.normal(SPEED * Math.sin(probe));
        double own = law.lift(SPEED);
        double weight = (movingNosed - movingLevel) / across;
        if (!(Math.abs(weight) > 1.0E-9) || !(own > 0.0)) {
            return none;
        }
        double a = -((fixedLevel + movingLevel) / own) / weight;
        double b = -((fixedNosed - fixedLevel) / across) / weight;
        return new double[] {a, b, weight < 0.0 ? 1.0 : -1.0};
    }

    private static double[] nosedAt(double[] fwd, double[] up, double incidence) {
        return new double[] {
                SPEED * (Math.cos(incidence) * fwd[0] - Math.sin(incidence) * up[0]),
                SPEED * (Math.cos(incidence) * fwd[1] - Math.sin(incidence) * up[1]),
                SPEED * (Math.cos(incidence) * fwd[2] - Math.sin(incidence) * up[2])};
    }

    private static double[] scale(double[] a, double k) {
        return new double[] {a[0] * k, a[1] * k, a[2] * k};
    }

    private static double[] sub(double[] a, double[] b) {
        return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }
}
