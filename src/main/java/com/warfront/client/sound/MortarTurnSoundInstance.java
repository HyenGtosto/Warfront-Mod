package com.warfront.client.sound;

import com.warfront.block.entity.MortarAudioSource;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Tickable 3D positional sound instance bound to a mortar BlockEntity.
 * Stops automatically when the block entity is removed, unloaded, or deactivated.
 */
public class MortarTurnSoundInstance extends AbstractTickableSoundInstance {

    private final MortarAudioSource source;

    public MortarTurnSoundInstance(MortarAudioSource source, SoundEvent soundEvent, boolean looping, float volume) {
        super(soundEvent, SoundSource.BLOCKS, SoundInstance.createUnseededRandom());
        this.source = source;
        this.looping = looping;
        this.delay = 0;
        this.volume = volume;
        this.pitch = 1.0F;
        this.attenuation = Attenuation.LINEAR;

        BlockPos pos = source.asBlockEntity().getBlockPos();
        this.x = pos.getX() + 0.5D;
        this.y = pos.getY() + 1.0D;
        this.z = pos.getZ() + 0.5D;
    }

    public void stopImmediately() {
        this.stop();
    }

    @Override
    public boolean canStartSilent() {
        return true;
    }

    @Override
    public void tick() {
        BlockEntity blockEntity = this.source.asBlockEntity();
        if (blockEntity.isRemoved() || blockEntity.getLevel() == null || !this.source.isAudioActive()) {
            this.stop();
        }
    }
}
