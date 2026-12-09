package com.warfront.client.model;

import com.warfront.Warfront;
import com.warfront.entity.EntityTerrainVariant;
import com.warfront.entity.PillagerRiflemanEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.cache.GeckoLibCache;
import software.bernie.geckolib.model.DefaultedEntityGeoModel;

public class PillagerRiflemanModel extends DefaultedEntityGeoModel<PillagerRiflemanEntity> {

    private static final ResourceLocation DEFAULT_MODEL =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "geo/entity/pillager_rifleman.geo.json");
    private static final ResourceLocation ARCTIC_MODEL =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "geo/entity/pillager_rifleman_arctic.geo.json");

    private static final ResourceLocation DEFAULT_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "textures/entity/pillager_rifleman.png");
    private static final ResourceLocation ARCTIC_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "textures/entity/pillager_rifleman_arctic.png");

    private static final ResourceLocation DEFAULT_ANIMATIONS =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "animations/entity/pillager_rifleman.animation.json");
    private static final ResourceLocation ARCTIC_ANIMATIONS =
            ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "animations/entity/pillager_rifleman_arctic.animation.json");

    private static final ResourceLocation[] ARCTIC_FALLBACKS = new ResourceLocation[] { DEFAULT_ANIMATIONS };

    private final BodyPitchHelper bodyPitch = new BodyPitchHelper(45.0F);

    public PillagerRiflemanModel() {
        super(ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "pillager_rifleman"));
    }

    private static boolean isArctic(PillagerRiflemanEntity animatable) {
        return animatable != null && animatable.getTerrainVariant() == EntityTerrainVariant.ARCTIC;
    }

    @Override
    @SuppressWarnings("removal")
    public ResourceLocation getModelResource(PillagerRiflemanEntity animatable) {
        if (isArctic(animatable) && GeckoLibCache.getBakedModels().containsKey(ARCTIC_MODEL)) {
            return ARCTIC_MODEL;
        }
        return DEFAULT_MODEL;
    }

    @Override
    @SuppressWarnings("removal")
    public ResourceLocation getTextureResource(PillagerRiflemanEntity animatable) {
        if (isArctic(animatable) && GeckoLibCache.getBakedModels().containsKey(ARCTIC_MODEL)) {
            return ARCTIC_TEXTURE;
        }
        return DEFAULT_TEXTURE;
    }

    @Override
    public ResourceLocation getAnimationResource(PillagerRiflemanEntity animatable) {
        if (isArctic(animatable) && GeckoLibCache.getBakedAnimations().containsKey(ARCTIC_ANIMATIONS)) {
            return ARCTIC_ANIMATIONS;
        }
        return DEFAULT_ANIMATIONS;
    }

    @Override
    public ResourceLocation[] getAnimationResourceFallbacks(PillagerRiflemanEntity animatable) {
        if (isArctic(animatable)) {
            return ARCTIC_FALLBACKS;
        }
        return super.getAnimationResourceFallbacks(animatable);
    }

    @Override
    public void setCustomAnimations(PillagerRiflemanEntity animatable, long instanceId, AnimationState<PillagerRiflemanEntity> animationState) {
        super.setCustomAnimations(animatable, instanceId, animationState);

        boolean useDummy = animatable.isUsingDummyArm();

        // During bolt cycling and reload animations, the real arm cubes are hidden and the dummy right arm is visible.
        // During all other states, the real arm is visible and the dummy arm is hidden.
        getBone("pillager_parts_upper").ifPresent(b -> b.setHidden(useDummy));
        getBone("pillager_parts_lower").ifPresent(b -> b.setHidden(useDummy));
        getBone("dummy_right_arm").ifPresent(b -> b.setHidden(!useDummy));

        byte state = animatable.getCombatState();
        boolean trackPitch = state == PillagerRiflemanEntity.STATE_IDLE_TO_AIM
                || state == PillagerRiflemanEntity.STATE_AIMING
                || state == PillagerRiflemanEntity.STATE_SHOOTING
                || state == PillagerRiflemanEntity.STATE_BAYONET_STAB
                || state == PillagerRiflemanEntity.STATE_IDLE_TO_CROUCH
                || state == PillagerRiflemanEntity.STATE_CROUCH_STANCE
                || state == PillagerRiflemanEntity.STATE_CROUCH_SHOOT
                || state == PillagerRiflemanEntity.STATE_CROUCH_BOLT_CYCLE;
        this.bodyPitch.apply(this, animatable, animationState, trackPitch);
    }
}
