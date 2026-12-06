package com.warfront.client;

/**
 * Client-side cache for whether "Quick Nearby Respawn" is eligible on the current death screen.
 */
public final class QuickRespawnClientState {

    private static volatile boolean available = false;

    private QuickRespawnClientState() {
    }

    public static boolean isAvailable() {
        return available;
    }

    public static void setAvailable(boolean value) {
        available = value;
    }

    public static void clear() {
        available = false;
    }
}
