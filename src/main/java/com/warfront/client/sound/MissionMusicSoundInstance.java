package com.warfront.client.sound;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * Non-positional 2D music instance for Warfront mission OST tracks.
 */
public class MissionMusicSoundInstance extends AbstractTickableSoundInstance {

    public MissionMusicSoundInstance(SoundEvent soundEvent, boolean looping, float volume) {
        super(soundEvent, SoundSource.MUSIC, SoundInstance.createUnseededRandom());
        this.looping = looping;
        this.delay = 0;
        this.volume = volume;
        this.pitch = 1.0F;
        this.attenuation = Attenuation.NONE;
        this.relative = true;
    }

    @Override
    public boolean canStartSilent() {
        return true;
    }

    public void stopImmediately() {
        this.stop();
    }

    @Override
    public void tick() {
        if (Minecraft.getInstance().level == null) {
            this.stop();
        }
    }
}
