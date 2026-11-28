#ifndef AXISCAM_QUATERNION_MATH_H
#define AXISCAM_QUATERNION_MATH_H

#include <cmath>

namespace axiscam {

struct Vec3 {
    double x;
    double y;
    double z;
};

struct Quat {
    double w;
    double x;
    double y;
    double z;

    static Quat identity() {
        return {1.0, 0.0, 0.0, 0.0};
    }

    Quat normalized() const {
        const double n = std::sqrt(w * w + x * x + y * y + z * z);
        if (n < 1e-12) {
            return identity();
        }
        const double inv = 1.0 / n;
        return {w * inv, x * inv, y * inv, z * inv};
    }

    Quat conjugate() const {
        return {w, -x, -y, -z};
    }

    static Quat multiply(const Quat& a, const Quat& b) {
        return {
            a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
            a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
            a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
            a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w
        };
    }

    static Quat fromAxisAngle(double ax, double ay, double az, double angleRad) {
        const double len = std::sqrt(ax * ax + ay * ay + az * az);
        if (len < 1e-12 || std::fabs(angleRad) < 1e-12) {
            return identity();
        }
        const double half = 0.5 * angleRad;
        const double s = std::sin(half) / len;
        return {std::cos(half), ax * s, ay * s, az * s};
    }

    static Quat fromAngularVelocity(double wx, double wy, double wz, double dtSec) {
        const double omega = std::sqrt(wx * wx + wy * wy + wz * wz);
        const double angle = omega * dtSec;
        if (angle < 1e-12) {
            return identity();
        }
        const double half = 0.5 * angle;
        const double s = std::sin(half) / omega;
        return {std::cos(half), wx * s, wy * s, wz * s};
    }

    static Quat slerp(const Quat& qa, const Quat& qb, double t) {
        if (t <= 0.0) return qa.normalized();
        if (t >= 1.0) return qb.normalized();

        Quat b = qb;
        double dot = qa.w * b.w + qa.x * b.x + qa.y * b.y + qa.z * b.z;
        if (dot < 0.0) {
            dot = -dot;
            b = {-b.w, -b.x, -b.y, -b.z};
        }
        if (dot > 0.9995) {
            Quat r = {
                qa.w + t * (b.w - qa.w),
                qa.x + t * (b.x - qa.x),
                qa.y + t * (b.y - qa.y),
                qa.z + t * (b.z - qa.z)
            };
            return r.normalized();
        }
        const double theta0 = std::acos(dot);
        const double theta = theta0 * t;
        const double sinTheta = std::sin(theta);
        const double sinTheta0 = std::sin(theta0);
        const double s0 = std::cos(theta) - dot * sinTheta / sinTheta0;
        const double s1 = sinTheta / sinTheta0;
        return {
            s0 * qa.w + s1 * b.w,
            s0 * qa.x + s1 * b.x,
            s0 * qa.y + s1 * b.y,
            s0 * qa.z + s1 * b.z
        };
    }

    Vec3 rotate(const Vec3& v) const {
        // q * (0, v) * q^-1
        const double tx = 2.0 * (y * v.z - z * v.y);
        const double ty = 2.0 * (z * v.x - x * v.z);
        const double tz = 2.0 * (x * v.y - y * v.x);
        return {
            v.x + w * tx + (y * tz - z * ty),
            v.y + w * ty + (z * tx - x * tz),
            v.z + w * tz + (x * ty - y * tx)
        };
    }
};

} // namespace axiscam

#endif // AXISCAM_QUATERNION_MATH_H
