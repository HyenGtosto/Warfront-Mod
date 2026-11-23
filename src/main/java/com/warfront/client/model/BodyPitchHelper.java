package com.warfront.client.model;

import net.minecraft.Util;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import software.bernie.geckolib.animatable.GeoAnimatable;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.constant.DataTickets;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.model.data.EntityModelData;

import java.util.Optional;
import java.util.WeakHashMap;

/**
 * Applies smooth, world-plane vertical pitch tracking onto a GeckoLib model's {@code "body"} bone
 * on top of existing keyframed animations (preserving waist twist, lean, and firing recoil).
 */
public final class BodyPitchHelper {

    private static final float BLEND_RATE_PER_SEC = 12.0F;
    private static final float MAX_DT_SECONDS = 0.10F;
    private static final float EPSILON_DEGREES = 0.05F;

    private final float maxPitchDegrees;
    private final WeakHashMap<LivingEntity, PitchState> entityStates = new WeakHashMap<>();
    private final Quaternionf animQuat = new Quaternionf();
    private final Quaternionf pitchQuat = new Quaternionf();
    private final Vector3f eulerZYX = new Vector3f();

    public BodyPitchHelper(float maxPitchDegrees) {
        this.maxPitchDegrees = maxPitchDegrees;
    }

    /**
     * Smoothly blends vertical look pitch toward the target when {@code active} is true (and back toward
     * upright {@code 0} when false) and stacks it in entity space onto the evaluated {@code "body"} bone.
     */
    public <T extends LivingEntity & GeoAnimatable> void apply(
            GeoModel<T> model,
            T animatable,
            AnimationState<T> animationState,
            boolean active
    ) {
        if (animatable == null) return;

        EntityModelData modelData = animationState.getData(DataTickets.ENTITY_MODEL_DATA);
        float rawPitchDeg = modelData != null
                ? modelData.headPitch()
                : -Mth.lerp(animationState.getPartialTick(), animatable.xRotO, animatable.getXRot());

        float targetPitchDeg = (active && animatable.isAlive())
                ? Mth.clamp(rawPitchDeg, -this.maxPitchDegrees, this.maxPitchDegrees)
                : 0.0F;

        long nowNs = Util.getNanos();
        PitchState state = this.entityStates.get(animatable);
        if (state == null) {
            state = new PitchState(targetPitchDeg, nowNs);
            this.entityStates.put(animatable, state);
        } else {
            float dt = Math.max(0.0F, Math.min(MAX_DT_SECONDS, (nowNs - state.lastNanos) * 1.0E-9F));
            state.lastNanos = nowNs;
            if (dt > 0.0F) {
                float alpha = 1.0F - (float) Math.exp(-BLEND_RATE_PER_SEC * dt);
                state.currentPitchDeg = Mth.lerp(alpha, state.currentPitchDeg, targetPitchDeg);
            }
        }

        if (Math.abs(state.currentPitchDeg) < EPSILON_DEGREES && targetPitchDeg == 0.0F) {
            state.currentPitchDeg = 0.0F;
            return;
        }

        Optional<GeoBone> bodyOpt = model.getBone("body");
        if (bodyOpt.isEmpty()) return;

        GeoBone body = bodyOpt.get();
        float extraPitchRad = state.currentPitchDeg * Mth.DEG_TO_RAD;

        // GeckoLib applies bone Euler rotations in Z -> Y -> X order (Rz * Ry * Rx);
        // pre-multiplying Rx in entity space keeps vertical aim aligned even on twisted aiming torsos.
        this.animQuat.rotationZYX(body.getRotZ(), body.getRotY(), body.getRotX());
        this.pitchQuat.rotationX(extraPitchRad).mul(this.animQuat).getEulerAnglesZYX(this.eulerZYX);

        body.setRotX(this.eulerZYX.x);
        body.setRotY(this.eulerZYX.y);
        body.setRotZ(this.eulerZYX.z);
    }

    private static final class PitchState {
        float currentPitchDeg;
        long lastNanos;

        PitchState(float initialPitchDeg, long lastNanos) {
            this.currentPitchDeg = initialPitchDeg;
            this.lastNanos = lastNanos;
        }
    }
}
