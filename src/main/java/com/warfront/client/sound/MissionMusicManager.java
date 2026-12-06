package com.warfront.client.sound;

import com.warfront.client.hud.ActiveMissionHudOverlay;
import com.warfront.network.ActiveMissionHudPayload;
import com.warfront.region.Faction;
import com.warfront.sound.WarfrontSounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.RandomSource;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.List;
import java.util.function.Supplier;

/**
 * Client-side state machine playing multi-track Pillager mission OSTs (start -> loop -> end).
 * Uses a 25-tick exit grace window so finishing one mission while another is active or
 * border-hopping between missions does not interrupt or reset the soundtrack.
 */
public final class MissionMusicManager {

    private enum Phase {
        IDLE,
        STARTING,
        LOOPING,
        ENDING
    }

    private record MissionTrack(
            Supplier<SoundEvent> start,
            Supplier<SoundEvent> loop,
            Supplier<SoundEvent> end,
            int startMaxTicks
    ) {
    }

    private static final List<MissionTrack> PILLAGER_TRACKS = List.of(
            new MissionTrack(
                    WarfrontSounds.MUSIC_PILLAGER_MISSION_1_START,
                    WarfrontSounds.MUSIC_PILLAGER_MISSION_1_LOOP,
                    WarfrontSounds.MUSIC_PILLAGER_MISSION_1_END,
                    302
            )
    );

    private static final int START_ACTIVE_GRACE_TICKS = 10;
    private static final int END_ACTIVE_GRACE_TICKS = 10;
    private static final int EXIT_GRACE_TICKS = 25;
    private static final RandomSource RANDOM = RandomSource.create();

    private static Phase phase = Phase.IDLE;
    private static MissionTrack activeTrack = null;
    private static MissionMusicSoundInstance activeSound = null;
    private static int phaseTicks = 0;
    private static int exitGraceTicks = 0;
    private static int lastPillagerTrackIndex = -1;

    private MissionMusicManager() {
    }

    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            clear();
            return;
        }
        if (mc.isPaused()) {
            return;
        }

        ActiveMissionHudPayload payload = ActiveMissionHudOverlay.getCurrentPayload();
        boolean inPillagerMission = payload.hasActiveMission()
                && !payload.isFieldBattle()
                && payload.factionId() == Faction.PILLAGER_CONQUERORS.id();

        SoundManager soundManager = mc.getSoundManager();
        if (phase != Phase.IDLE) {
            mc.getMusicManager().stopPlaying();
        }

        switch (phase) {
            case IDLE -> {
                if (inPillagerMission) {
                    mc.getMusicManager().stopPlaying();
                    activeTrack = selectPillagerTrack();
                    startIntro(soundManager);
                }
            }
            case STARTING -> {
                if (activeTrack == null) {
                    clear();
                    return;
                }
                phaseTicks++;
                if (inPillagerMission) {
                    exitGraceTicks = 0;
                } else {
                    exitGraceTicks++;
                    if (exitGraceTicks >= EXIT_GRACE_TICKS) {
                        playEndAndStopCurrent(soundManager);
                        return;
                    }
                }
                if (shouldTransitionStartToLoop(soundManager)) {
                    startLooping(soundManager);
                }
            }
            case LOOPING -> {
                if (activeTrack == null) {
                    clear();
                    return;
                }
                if (inPillagerMission) {
                    exitGraceTicks = 0;
                    phaseTicks++;
                    if (activeSound == null
                            || (phaseTicks >= START_ACTIVE_GRACE_TICKS && !soundManager.isActive(activeSound))) {
                        startLooping(soundManager);
                    }
                } else {
                    exitGraceTicks++;
                    if (exitGraceTicks >= EXIT_GRACE_TICKS) {
                        playEndAndStopCurrent(soundManager);
                    }
                }
            }
            case ENDING -> {
                if (inPillagerMission) {
                    activeTrack = selectPillagerTrack();
                    startIntro(soundManager);
                } else {
                    phaseTicks++;
                    if (activeSound == null
                            || (phaseTicks >= END_ACTIVE_GRACE_TICKS && !soundManager.isActive(activeSound))) {
                        stopActive(soundManager);
                        activeTrack = null;
                        phase = Phase.IDLE;
                        phaseTicks = 0;
                        exitGraceTicks = 0;
                    }
                }
            }
        }
    }

    public static void clear() {
        Minecraft mc = Minecraft.getInstance();
        stopActive(mc.getSoundManager());
        activeTrack = null;
        phase = Phase.IDLE;
        phaseTicks = 0;
        exitGraceTicks = 0;
    }

    private static MissionTrack selectPillagerTrack() {
        int count = PILLAGER_TRACKS.size();
        if (count == 1) {
            lastPillagerTrackIndex = 0;
            return PILLAGER_TRACKS.get(0);
        }
        int index = RANDOM.nextInt(count);
        if (index == lastPillagerTrackIndex) {
            index = (index + 1 + RANDOM.nextInt(count - 1)) % count;
        }
        lastPillagerTrackIndex = index;
        return PILLAGER_TRACKS.get(index);
    }

    private static boolean shouldTransitionStartToLoop(SoundManager soundManager) {
        return phaseTicks >= activeTrack.startMaxTicks()
                || activeSound == null
                || (phaseTicks >= START_ACTIVE_GRACE_TICKS && !soundManager.isActive(activeSound));
    }

    private static void startIntro(SoundManager soundManager) {
        stopActive(soundManager);
        MissionMusicSoundInstance intro = new MissionMusicSoundInstance(
                activeTrack.start().get(), false, 1.0F);
        soundManager.play(intro);
        activeSound = intro;
        phase = Phase.STARTING;
        phaseTicks = 0;
        exitGraceTicks = 0;
    }

    private static void startLooping(SoundManager soundManager) {
        stopActive(soundManager);
        MissionMusicSoundInstance loop = new MissionMusicSoundInstance(
                activeTrack.loop().get(), true, 1.0F);
        soundManager.play(loop);
        activeSound = loop;
        phase = Phase.LOOPING;
        phaseTicks = 0;
    }

    private static void playEndAndStopCurrent(SoundManager soundManager) {
        stopActive(soundManager);
        MissionMusicSoundInstance outro = new MissionMusicSoundInstance(
                activeTrack.end().get(), false, 1.0F);
        soundManager.play(outro);
        activeSound = outro;
        phase = Phase.ENDING;
        phaseTicks = 0;
        exitGraceTicks = 0;
    }

    private static void stopActive(SoundManager soundManager) {
        if (activeSound != null) {
            activeSound.stopImmediately();
            soundManager.stop(activeSound);
            activeSound = null;
        }
    }
}
