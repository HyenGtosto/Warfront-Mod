package com.warfront.client.renderer;

import com.warfront.client.model.PillagerAlchemistModel;
import com.warfront.entity.PillagerAlchemistEntity;
import net.minecraft.client.renderer.entity.EntityRendererProvider;

public class PillagerAlchemistRenderer extends WarfrontGeoEntityRenderer<PillagerAlchemistEntity> {

    public PillagerAlchemistRenderer(EntityRendererProvider.Context renderManager) {
        super(renderManager, new PillagerAlchemistModel());
        this.shadowRadius = 0.5F;
    }

    @Override
    protected float getShadowRadius(PillagerAlchemistEntity entity) {
        if (entity.isInvisible()) {
            return 0.0F;
        }
        return super.getShadowRadius(entity);
    }
}
