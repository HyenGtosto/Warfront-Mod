package com.warfront.sound;

import com.warfront.Warfront;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registry of custom {@link SoundEvent}s for Warfront.
 *
 * <p>To add a new custom sound:
 * <ol>
 *   <li>Register a {@link DeferredHolder} using {@link #registerVariable(String)} or
 *       {@link #registerFixedRange(String, float)}.</li>
 *   <li>Define the matching entry in {@code assets/warfront/sounds.json}.</li>
 *   <li>Place mono Ogg Vorbis ({@code .ogg}) audio files under
 *       {@code assets/warfront/sounds/<category>/}.</li>
 *   <li>Add matching {@code subtitles.warfront.*} translation keys to both
 *       {@code assets/warfront/lang/en_us.json} and {@code assets/warfront/lang/tr_tr.json}.</li>
 * </ol>
 */
public final class WarfrontSounds {

    public static final DeferredRegister<SoundEvent> SOUND_EVENTS =
            DeferredRegister.create(Registries.SOUND_EVENT, Warfront.MOD_ID);

    public static final DeferredHolder<SoundEvent, SoundEvent> MORTAR_FIRE =
            registerFixedRange("block.mortar.fire", 128.0F);
    public static final DeferredHolder<SoundEvent, SoundEvent> MORTAR_TURN_START =
            registerFixedRange("block.mortar.turn_start", 48.0F);
    public static final DeferredHolder<SoundEvent, SoundEvent> MORTAR_TURN_LOOP =
            registerFixedRange("block.mortar.turn_loop", 48.0F);
    public static final DeferredHolder<SoundEvent, SoundEvent> MORTAR_TURN_END =
            registerFixedRange("block.mortar.turn_end", 48.0F);

    public static final DeferredHolder<SoundEvent, SoundEvent> BALLISTA_FIRE =
            registerFixedRange("block.ballista.fire", 96.0F);
    public static final DeferredHolder<SoundEvent, SoundEvent> BALLISTA_RELOAD =
            registerFixedRange("block.ballista.reload", 40.0F);
    public static final DeferredHolder<SoundEvent, SoundEvent> BALLISTA_BOLT_HIT =
            registerFixedRange("entity.ballista_bolt.hit", 64.0F);

    public static final DeferredHolder<SoundEvent, SoundEvent> MUSIC_PILLAGER_MISSION_1_START =
            registerVariable("music.pillager_mission_1.start");
    public static final DeferredHolder<SoundEvent, SoundEvent> MUSIC_PILLAGER_MISSION_1_LOOP =
            registerVariable("music.pillager_mission_1.loop");
    public static final DeferredHolder<SoundEvent, SoundEvent> MUSIC_PILLAGER_MISSION_1_END =
            registerVariable("music.pillager_mission_1.end");

    private WarfrontSounds() {
    }

    /**
     * Registers a variable-range 3D sound event (default 16-block attenuation scaled by volume).
     */
    private static DeferredHolder<SoundEvent, SoundEvent> registerVariable(String name) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, name);
        return SOUND_EVENTS.register(name, () -> SoundEvent.createVariableRangeEvent(id));
    }

    /**
     * Registers a fixed-range 3D sound event for long-distance cues (e.g. artillery, warhorn, rifle).
     */
    private static DeferredHolder<SoundEvent, SoundEvent> registerFixedRange(String name, float range) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, name);
        return SOUND_EVENTS.register(name, () -> SoundEvent.createFixedRangeEvent(id, range));
    }
}
