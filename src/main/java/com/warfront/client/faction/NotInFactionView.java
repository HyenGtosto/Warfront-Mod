package com.warfront.client.faction;

import com.warfront.network.faction.JoinFactionRequestPayload;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.function.Function;

/**
 * Unaffiliated player entry view providing Create Faction and Join Faction popup controls.
 */
public final class NotInFactionView {
    private boolean showJoinPopup = false;

    private Button createFactionBtn;
    private Button joinFactionBtn;
    private EditBox joinNameBox;
    private Button joinSendBtn;
    private Button joinCancelBtn;

    public void init(
            int x, int y, int width, int height,
            Font font,
            Function<Button, Button> buttonAdder,
            Function<EditBox, EditBox> editBoxAdder,
            Runnable onOpenCreate,
            Runnable onVisibilityRefresh
    ) {
        int centerX = x + width / 2;
        int centerY = y + height / 2;

        createFactionBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.create_btn"), b -> onOpenCreate.run())
                .bounds(centerX - 90, centerY - 28, 180, 24).build());

        joinFactionBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.join_btn"), b -> {
            showJoinPopup = true;
            if (joinNameBox != null) joinNameBox.setValue("");
            onVisibilityRefresh.run();
        }).bounds(centerX - 90, centerY + 4, 180, 24).build());

        int popupW = 200;
        int popupH = 80;
        int popupX = centerX - popupW / 2;
        int popupY = centerY - popupH / 2;

        joinNameBox = editBoxAdder.apply(new EditBox(font, popupX + 16, popupY + 22, popupW - 32, 18, Component.translatable("gui.warfront.faction.name_hint")));
        joinNameBox.setHint(Component.translatable("gui.warfront.faction.enter_name_hint"));

        joinSendBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.send_btn"), b -> onSendJoinRequest())
                .bounds(popupX + 16, popupY + 46, (popupW - 38) / 2, 20).build());

        joinCancelBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.cancel_btn"), b -> {
            showJoinPopup = false;
            onVisibilityRefresh.run();
        }).bounds(popupX + 22 + (popupW - 38) / 2, popupY + 46, (popupW - 38) / 2, 20).build());
    }

    public void clearPopup() {
        this.showJoinPopup = false;
    }

    public void updateVisibility(boolean visible) {
        if (!visible) {
            return;
        }
        createFactionBtn.visible = !showJoinPopup;
        joinFactionBtn.visible = !showJoinPopup;

        if (showJoinPopup) {
            joinNameBox.setVisible(true);
            joinSendBtn.visible = true;
            joinCancelBtn.visible = true;
        }
    }

    public void render(GuiGraphics graphics, Font font, int x, int y, int width, int height) {
        if (!showJoinPopup) {
            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.system_title"), x + width / 2, y + height / 2 - 50, 0xFFFFFFFF);
            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.system_desc"), x + width / 2, y + height / 2 - 38, 0xFFAAAAAA);
        } else {
            int popupW = 200;
            int popupH = 80;
            int popupX = x + width / 2 - popupW / 2;
            int popupY = y + height / 2 - popupH / 2;

            graphics.fill(popupX, popupY, popupX + popupW, popupY + popupH, 0xF0181A1D);
            graphics.fill(popupX, popupY, popupX + popupW, popupY + 1, 0xFFCCA84E);
            graphics.fill(popupX, popupY + popupH - 1, popupX + popupW, popupY + popupH, 0xFFCCA84E);
            graphics.fill(popupX, popupY, popupX + 1, popupY + popupH, 0xFFCCA84E);
            graphics.fill(popupX + popupW - 1, popupY, popupX + popupW, popupY + popupH, 0xFFCCA84E);

            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.join_title"), popupX + popupW / 2, popupY + 8, 0xFFFFFFFF);
        }
    }

    public boolean handleEnterKey() {
        if (joinNameBox != null && joinNameBox.isFocused()) {
            onSendJoinRequest();
            return true;
        }
        return false;
    }

    private void onSendJoinRequest() {
        if (joinNameBox != null) {
            String target = joinNameBox.getValue().trim();
            if (!target.isEmpty()) {
                PacketDistributor.sendToServer(new JoinFactionRequestPayload(target));
            }
        }
    }
}
