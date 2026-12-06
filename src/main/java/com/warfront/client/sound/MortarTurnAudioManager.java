package com.warfront.client.sound;

import com.warfront.block.entity.MortarAudioSource;
import com.warfront.sound.WarfrontSounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundSource;

import java.util.HashMap;
import java.util.Map;

/**
 * Client-side state machine managing mortar start -> loop -> end turning audio per BlockPos.
 */
public final class MortarTurnAudioManager {

    private enum Phase {
        IDLE,
        STARTING,
        LOOPING
    }

    private static final class TurnState {
        Phase phase = Phase.IDLE;
        MortarTurnSoundInstance activeSound = null;
        int phaseTicks = 0;
        int stillTicks = 0;
    }

    private static final int START_HANDOFF_TICKS = 60;
    private static final int START_ACTIVE_GRACE_TICKS = 5;
    private static final int STOP_DEBOUNCE_TICKS = 5;

    private static final Map<BlockPos, TurnState> STATES = new HashMap<>();

    private MortarTurnAudioManager() {
    }

    public static void tick(MortarAudioSource source) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        SoundManager soundManager = mc.getSoundManager();
        BlockPos pos = source.asBlockEntity().getBlockPos();

        if (!source.isAudioActive()) {
            stopSilentlyAndRemove(pos, soundManager);
            return;
        }

        TurnState state = STATES.computeIfAbsent(pos.immutable(), k -> new TurnState());

        if (source.isRotationLockedForAudio()) {
            if (state.phase == Phase.STARTING || state.phase == Phase.LOOPING) {
                finishTurningWithEndSound(pos, state, soundManager);
            }
            return;
        }

        boolean turning = source.isTurningForAudio();

        switch (state.phase) {
            case IDLE -> {
                if (turning) {
                    MortarTurnSoundInstance startSound = new MortarTurnSoundInstance(
                            source, WarfrontSounds.MORTAR_TURN_START.get(), false, 1.0F);
                    soundManager.play(startSound);
                    state.activeSound = startSound;
                    state.phase = Phase.STARTING;
                    state.phaseTicks = 0;
                    state.stillTicks = 0;
                }
            }
            case STARTING -> {
                if (turning) {
                    state.stillTicks = 0;
                    state.phaseTicks++;
                    if (state.phaseTicks >= START_HANDOFF_TICKS
                            || state.activeSound == null
                            || (state.phaseTicks >= START_ACTIVE_GRACE_TICKS && !soundManager.isActive(state.activeSound))) {
                        startLooping(source, state, soundManager);
                    }
                } else {
                    state.stillTicks++;
                    state.phaseTicks++;
                    if (state.stillTicks >= STOP_DEBOUNCE_TICKS) {
                        finishTurningWithEndSound(pos, state, soundManager);
                    }
                }
            }
            case LOOPING -> {
                if (turning) {
                    state.stillTicks = 0;
                    if (state.activeSound == null || !soundManager.isActive(state.activeSound)) {
                        startLooping(source, state, soundManager);
                    }
                } else {
                    state.stillTicks++;
                    if (state.stillTicks >= STOP_DEBOUNCE_TICKS) {
                        finishTurningWithEndSound(pos, state, soundManager);
                    }
                }
            }
        }
    }

    public static void onRemoved(MortarAudioSource source) {
        Minecraft mc = Minecraft.getInstance();
        SoundManager soundManager = mc.getSoundManager();
        BlockPos pos = source.asBlockEntity().getBlockPos();
        stopSilentlyAndRemove(pos, soundManager);
    }

    public static void clear() {
        Minecraft mc = Minecraft.getInstance();
        SoundManager soundManager = mc.getSoundManager();
        for (TurnState state : STATES.values()) {
            stopActiveSound(state, soundManager);
        }
        STATES.clear();
    }

    private static void startLooping(MortarAudioSource source, TurnState state, SoundManager soundManager) {
        stopActiveSound(state, soundManager);
        MortarTurnSoundInstance loopSound = new MortarTurnSoundInstance(
                source, WarfrontSounds.MORTAR_TURN_LOOP.get(), true, 1.0F);
        soundManager.play(loopSound);
        state.activeSound = loopSound;
        state.phase = Phase.LOOPING;
        state.phaseTicks = 0;
        state.stillTicks = 0;
    }

    private static void finishTurningWithEndSound(BlockPos pos, TurnState state, SoundManager soundManager) {
        stopActiveSound(state, soundManager);
        soundManager.play(new SimpleSoundInstance(
                WarfrontSounds.MORTAR_TURN_END.get(),
                SoundSource.BLOCKS,
                1.0F,
                1.0F,
                SoundInstance.createUnseededRandom(),
                pos.getX() + 0.5D,
                pos.getY() + 1.0D,
                pos.getZ() + 0.5D
        ));
        state.phase = Phase.IDLE;
        state.phaseTicks = 0;
        state.stillTicks = 0;
    }

    private static void stopSilentlyAndRemove(BlockPos pos, SoundManager soundManager) {
        TurnState state = STATES.remove(pos);
        if (state != null) {
            stopActiveSound(state, soundManager);
        }
    }

    private static void stopActiveSound(TurnState state, SoundManager soundManager) {
        if (state.activeSound != null) {
            state.activeSound.stopImmediately();
            soundManager.stop(state.activeSound);
            state.activeSound = null;
        }
    }
}
