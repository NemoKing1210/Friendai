package dev.friendai.perception.resource;

import dev.friendai.entity.CompanionEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Geometry and candidate selection for a 90-degree cone around the companion's head. */
final class VisionCone {
    private static final double COS_HALF_ANGLE = Math.sqrt(0.5);
    private static final double GOLDEN_ANGLE = Math.PI * (3 - Math.sqrt(5));
    private static final int FAN_RAYS = 8;
    private static final int LEVEL_RAYS = 4;
    private static final int ENTITY_LIMIT = 8;
    private static final double EPSILON = 1.0e-5;
    private static final EntityTypeTest<Entity, LivingEntity> LIVING = EntityTypeTest.forClass(LivingEntity.class);

    private VisionCone() {}

    static Vec3 look(CompanionEntity companion) {
        return Vec3.directionFromRotation(companion.getXRot(), companion.getYHeadRot())
                .normalize();
    }

    static boolean contains(Vec3 forward, Vec3 offset, double reach) {
        double distanceSquared = offset.lengthSqr();
        return distanceSquared <= reach * reach + EPSILON
                && forward.dot(offset) >= COS_HALF_ANGLE * Math.sqrt(distanceSquared) - EPSILON;
    }

    static List<Vec3> endpoints(CompanionEntity companion, Vec3 eye, double reach, long sweep) {
        Vec3 forward = look(companion);
        Vec3 right = Vec3.directionFromRotation(0, companion.getYHeadRot() + 90).normalize();
        Vec3 up = right.cross(forward);
        List<Vec3> ends = new ArrayList<>(1 + LEVEL_RAYS + FAN_RAYS);
        ends.add(eye.add(forward.scale(reach)));
        // Stagger the rays near the eye line across sweeps so narrow trunks have a better chance of being seen.
        double phase = sweep * 0.6180339887498949 % 1;
        for (int i = 0; i < LEVEL_RAYS; i++) {
            double lateral = 2 * (i + phase) / LEVEL_RAYS - 1;
            ends.add(eye.add(forward.add(right.scale(lateral)).normalize().scale(reach)));
        }
        for (int i = 0; i < FAN_RAYS; i++) {
            double angle = (sweep * FAN_RAYS + i) * GOLDEN_ANGLE;
            double spread = Math.sqrt((i + phase) / FAN_RAYS);
            Vec3 offset = right.scale(Math.cos(angle) * spread).add(up.scale(Math.sin(angle) * spread));
            ends.add(eye.add(forward.add(offset).normalize().scale(reach)));
        }
        return ends;
    }

    static List<LivingEntity> entities(
            ServerLevel level, CompanionEntity companion, Vec3 eye, double reach, Predicate<LivingEntity> wanted) {
        Vec3 forward = look(companion);
        List<LivingEntity> candidates = new ArrayList<>(ENTITY_LIMIT);
        level.getEntities(
                LIVING,
                new AABB(eye, eye).inflate(reach),
                entity -> entity != companion
                        && entity.isAlive()
                        && !entity.isInvisible()
                        && contains(forward, entity.getBoundingBox().getCenter().subtract(eye), reach)
                        && wanted.test(entity),
                candidates,
                ENTITY_LIMIT);
        return candidates;
    }
}
