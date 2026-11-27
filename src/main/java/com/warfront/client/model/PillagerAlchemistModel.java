package com.warfront.client.model;

import com.warfront.Warfront;
import com.warfront.entity.PillagerAlchemistEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.model.DefaultedEntityGeoModel;

public class PillagerAlchemistModel extends DefaultedEntityGeoModel<PillagerAlchemistEntity> {

    public PillagerAlchemistModel() {
        super(ResourceLocation.fromNamespaceAndPath(Warfront.MOD_ID, "pillager_alchemist"));
    }

    @Override
    public void setCustomAnimations(PillagerAlchemistEntity animatable, long instanceId, AnimationState<PillagerAlchemistEntity> animationState) {
        super.setCustomAnimations(animatable, instanceId, animationState);

        byte action = animatable.getActionState();

        // Left hand buff bottle (green): controlled by grab/throw animation while active; otherwise code-driven
        boolean showLeftBuff = (action == PillagerAlchemistEntity.ACTION_GRAB_BUFF
                || action == PillagerAlchemistEntity.ACTION_THROW_BUFF)
                || animatable.hasLeftBuffPotion();
        getBone("potion_bottle_green_held").ifPresent(b -> b.setHidden(!showLeftBuff));

        // Right hand debuff bottle (purple): independent from left hand actions; hidden only while drinking gray bottle
        boolean showRightDebuff;
        if (action == PillagerAlchemistEntity.ACTION_GRAB_DEBUFF
                || action == PillagerAlchemistEntity.ACTION_THROW_DEBUFF) {
            showRightDebuff = true;
        } else if (action == PillagerAlchemistEntity.ACTION_DRINK_INVISIBILITY) {
            showRightDebuff = false;
        } else {
            showRightDebuff = animatable.hasRightDebuffPotion();
        }
        getBone("potion_bottle_purple_held").ifPresent(b -> b.setHidden(!showRightDebuff));

        // Invisibility bottle (gray): visible strictly during drink_invisibility_potion
        getBone("potion_bottle_gray_held").ifPresent(b -> b.setHidden(action != PillagerAlchemistEntity.ACTION_DRINK_INVISIBILITY));
    }
}
