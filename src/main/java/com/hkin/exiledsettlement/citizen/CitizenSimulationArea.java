package com.hkin.exiledsettlement.citizen;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

/** A terrain-loaded chunk need not simulate entities. Route searches and
 * physical movement must agree about which side of the border is active.
 * This never adds tickets, moves a resident back or restricts an entire town. */
final class CitizenSimulationArea {
    private CitizenSimulationArea() {}

    static boolean canEnter(Mob body, BlockPos at) {
        if (!(body.level() instanceof ServerLevel level) || !body.isAddedToLevel()) return true;
        var source = body.chunkPosition();
        return source.x == (at.getX() >> 4) && source.z == (at.getZ() >> 4)
                || level.isPositionEntityTicking(at);
    }

    /** Clip before vanilla does collision resolution. A wall can cancel one
     * component of diagonal motion, so allow the slide only through live
     * chunks, even where four of them meet. Inside a chunk this is a no-op. */
    static Vec3 displacement(Mob body, Vec3 request) {
        if (!(body.level() instanceof ServerLevel) || !body.isAddedToLevel()) return request;
        var from = body.chunkPosition();
        int xEnd = chunk(body.getX() + request.x), zEnd = chunk(body.getZ() + request.z);
        if (from.x == xEnd && from.z == zEnd) return request;
        double dx = request.x, dz = request.z;
        if (Math.abs(dx) >= Math.abs(dz)) {
            dx = limit(body, true, dx, from.x, xEnd, from.z, from.z);
            dz = limit(body, false, dz, from.z, zEnd, from.x, chunk(body.getX() + dx));
        } else {
            dz = limit(body, false, dz, from.z, zEnd, from.x, from.x);
            dx = limit(body, true, dx, from.x, xEnd, from.z, chunk(body.getZ() + dz));
        }
        return dx == request.x && dz == request.z ? request : new Vec3(dx, request.y, dz);
    }

    private static int chunk(double coordinate) { return Mth.floor(coordinate) >> 4; }

    private static double limit(Mob body, boolean xAxis, double delta, int from, int to, int a, int b) {
        if (from == to) return delta;
        int step = Integer.signum(to - from);
        for (int section = from; section != to;) {
            section += step;
            for (int side = Math.min(a,b); side <= Math.max(a,b); side++) {
                var point = new BlockPos((xAxis ? section : side) << 4,
                        body.getBlockY(), (xAxis ? side : section) << 4);
                if (canEnter(body, point)) continue;
                double boundary = (section + (step < 0 ? 1 : 0)) * 16.0;
                double center = xAxis ? body.getX() : body.getZ();
                // Keep the center just inside despite floating-point roundoff
                // and never displace a stationary resident away from a border.
                return step * Math.max(0.0, (boundary - center) * step - 1.0E-7);
            }
        }
        return delta;
    }
}
