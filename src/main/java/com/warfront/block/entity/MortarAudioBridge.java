package com.warfront.block.entity;

import java.util.function.Consumer;

/**
 * Dedicated-server-safe bridge invoking client-only mortar turning audio hooks.
 */
public final class MortarAudioBridge {

    private static volatile Consumer<MortarAudioSource> clientTickHook;
    private static volatile Consumer<MortarAudioSource> clientRemoveHook;

    private MortarAudioBridge() {
    }

    public static void registerClientHooks(
            Consumer<MortarAudioSource> tickHook,
            Consumer<MortarAudioSource> removeHook) {
        clientTickHook = tickHook;
        clientRemoveHook = removeHook;
    }

    public static void onClientTick(MortarAudioSource source) {
        Consumer<MortarAudioSource> hook = clientTickHook;
        if (hook != null) {
            hook.accept(source);
        }
    }

    public static void onClientRemoved(MortarAudioSource source) {
        Consumer<MortarAudioSource> hook = clientRemoveHook;
        if (hook != null) {
            hook.accept(source);
        }
    }
}
