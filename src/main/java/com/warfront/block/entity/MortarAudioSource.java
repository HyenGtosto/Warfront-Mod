package com.warfront.block.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Server-safe interface exposing mortar turning and lock state for client audio playback.
 */
public interface MortarAudioSource {

    float TURN_THRESHOLD_DEG = 0.02F;

    BlockEntity asBlockEntity();

    boolean isTurningForAudio();

    boolean isRotationLockedForAudio();

    boolean isAudioActive();

    static boolean hasAngularDelta(float prevYaw, float currentYaw, float prevPitch, float currentPitch) {
        return Math.abs(Mth.degreesDifference(prevYaw, currentYaw)) > TURN_THRESHOLD_DEG
                || Math.abs(currentPitch - prevPitch) > TURN_THRESHOLD_DEG;
    }
}
