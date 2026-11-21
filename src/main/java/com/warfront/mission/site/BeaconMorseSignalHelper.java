package com.warfront.mission.site;

import net.minecraft.core.Direction;

/**
 * Deterministic Morse code schedule for the Summit Signal Beacon sideways searchlight.
 *
 * Emits a crisp SOS sequence (... --- ...) in the active cardinal direction, pauses,
 * rotates 90 degrees clockwise, and loops continuously across N -> E -> S -> W.
 */
public final class BeaconMorseSignalHelper {

    public static final int DIT_TICKS = 4;
    public static final int DAH_TICKS = 11;
    public static final int INTRA_GAP_TICKS = 3;
    public static final int LETTER_GAP_TICKS = 6;
    public static final int PAUSE_DWELL_TICKS = 33;

    private static final int[] PULSE_DURATIONS = {
            DIT_TICKS, DIT_TICKS, DIT_TICKS, // S
            DAH_TICKS, DAH_TICKS, DAH_TICKS, // O
            DIT_TICKS, DIT_TICKS, DIT_TICKS  // S
    };
    private static final int[] GAP_AFTER = {
            INTRA_GAP_TICKS, INTRA_GAP_TICKS, LETTER_GAP_TICKS,
            INTRA_GAP_TICKS, INTRA_GAP_TICKS, LETTER_GAP_TICKS,
            INTRA_GAP_TICKS, INTRA_GAP_TICKS, PAUSE_DWELL_TICKS
    };

    private static final int[] PULSE_STARTS = new int[PULSE_DURATIONS.length];
    private static final int[] PULSE_ENDS = new int[PULSE_DURATIONS.length];
    public static final int DIRECTION_CYCLE_TICKS;

    private static final Direction[] CARDINALS = {
            Direction.NORTH,
            Direction.EAST,
            Direction.SOUTH,
            Direction.WEST
    };

    static {
        int cursor = 0;
        for (int i = 0; i < PULSE_DURATIONS.length; i++) {
            PULSE_STARTS[i] = cursor;
            PULSE_ENDS[i] = cursor + PULSE_DURATIONS[i];
            cursor = PULSE_ENDS[i] + GAP_AFTER[i];
        }
        DIRECTION_CYCLE_TICKS = cursor; // 120 ticks (6.0s per cardinal direction)
    }

    public record SignalState(boolean beamOn, Direction direction, boolean pulseEdge, boolean isDash) {}

    private BeaconMorseSignalHelper() {}

    public static SignalState evaluate(long elapsedTicks) {
        long clamped = Math.max(0L, elapsedTicks);
        int dirIdx = (int) ((clamped / DIRECTION_CYCLE_TICKS) % CARDINALS.length);
        int localTick = (int) (clamped % DIRECTION_CYCLE_TICKS);
        Direction dir = CARDINALS[dirIdx];

        for (int i = 0; i < PULSE_STARTS.length; i++) {
            if (localTick >= PULSE_STARTS[i] && localTick < PULSE_ENDS[i]) {
                return new SignalState(true, dir, localTick == PULSE_STARTS[i], PULSE_DURATIONS[i] == DAH_TICKS);
            }
        }
        return new SignalState(false, dir, false, false);
    }
}
