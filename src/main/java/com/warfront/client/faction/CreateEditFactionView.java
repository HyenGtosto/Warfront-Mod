package com.warfront.client.faction;

import com.warfront.network.faction.CreateFactionPayload;
import com.warfront.network.faction.UpdateFactionSettingsPayload;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.function.Function;

/**
 * Handles both Faction Creation and Faction Settings editing forms along with color picker delegation.
 */
public final class CreateEditFactionView {
    private final FactionColorPicker colorPicker = new FactionColorPicker();

    // Create faction widgets
    private EditBox createNameBox;
    private EditBox createDescBox;
    private EditBox createHexBox;
    private Button createSubmitBtn;
    private Button createCancelBtn;

    // Settings widgets
    private EditBox settingsNameBox;
    private EditBox settingsDescBox;
    private EditBox settingsHexBox;
    private Button settingsSaveBtn;
    private Button settingsDisbandBtn;
    private Button settingsBackBtn;

    public void init(
            int x, int y, int width,
            Font font,
            Function<Button, Button> buttonAdder,
            Function<EditBox, EditBox> editBoxAdder,
            Runnable onCancelToMain,
            Runnable onSaveSuccess,
            Runnable onDisbandRequest
    ) {
        int centerX = x + width / 2;
        int formW = 240;
        int formX = centerX - formW / 2;
        int formY = y + 25;

        // Create form widgets
        createNameBox = editBoxAdder.apply(new EditBox(font, formX, formY + 20, formW, 18, Component.translatable("gui.warfront.faction.name_hint")));
        createNameBox.setHint(Component.translatable("gui.warfront.faction.name_required_hint"));
        createNameBox.setMaxLength(24);

        createDescBox = editBoxAdder.apply(new EditBox(font, formX, formY + 55, formW, 18, Component.translatable("gui.warfront.faction.desc_hint")));
        createDescBox.setHint(Component.translatable("gui.warfront.faction.desc_label"));
        createDescBox.setMaxLength(100);

        createHexBox = editBoxAdder.apply(new EditBox(font, formX + 40, formY + 90, 80, 18, Component.translatable("gui.warfront.faction.hex_color_hint")));
        createHexBox.setValue(colorPicker.formatHex());
        createHexBox.setResponder(colorPicker::onHexChanged);

        createSubmitBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.submit_create"), b -> onSubmitCreateFaction())
                .bounds(formX, formY + 140, formW / 2 - 4, 22).build());

        createCancelBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.cancel_btn"), b -> onCancelToMain.run())
                .bounds(formX + formW / 2 + 4, formY + 140, formW / 2 - 4, 22).build());

        // Settings form widgets
        settingsNameBox = editBoxAdder.apply(new EditBox(font, formX, formY + 20, formW, 18, Component.translatable("gui.warfront.faction.name_hint")));
        settingsNameBox.setMaxLength(24);

        settingsDescBox = editBoxAdder.apply(new EditBox(font, formX, formY + 55, formW, 18, Component.translatable("gui.warfront.faction.desc_hint")));
        settingsDescBox.setMaxLength(100);

        settingsHexBox = editBoxAdder.apply(new EditBox(font, formX + 40, formY + 90, 80, 18, Component.translatable("gui.warfront.faction.hex_color_hint")));
        settingsHexBox.setResponder(colorPicker::onHexChanged);

        settingsSaveBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.settings_save"), b -> onSaveSettings(onSaveSuccess))
                .bounds(formX, formY + 140, formW / 2 - 4, 20).build());

        settingsBackBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.back_btn"), b -> onCancelToMain.run())
                .bounds(formX + formW / 2 + 4, formY + 140, formW / 2 - 4, 20).build());

        settingsDisbandBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.disband_btn"), b -> onDisbandRequest.run())
                .bounds(formX, formY + 168, formW, 20).build());
    }

    public void prepareForCreate() {
        colorPicker.resetToDefault();
        if (createHexBox != null) createHexBox.setValue(colorPicker.formatHex());
    }

    public void prepareForSettings(FactionClientState state) {
        if (settingsNameBox != null) settingsNameBox.setValue(state.getFactionName());
        if (settingsDescBox != null) settingsDescBox.setValue(state.getDescription());
        colorPicker.setSelectedColor(state.getColor());
        if (settingsHexBox != null) settingsHexBox.setValue(colorPicker.formatHex());
    }

    public void setCreateWidgetsVisible() {
        createNameBox.setVisible(true);
        createDescBox.setVisible(true);
        createHexBox.setVisible(true);
        createSubmitBtn.visible = true;
        createCancelBtn.visible = true;
    }

    public void setSettingsWidgetsVisible() {
        settingsNameBox.setVisible(true);
        settingsDescBox.setVisible(true);
        settingsHexBox.setVisible(true);
        settingsSaveBtn.visible = true;
        settingsDisbandBtn.visible = true;
        settingsBackBtn.visible = true;
    }

    public void renderCreate(GuiGraphics graphics, Font font, int x, int y, int width) {
        int formW = 240;
        int formX = x + width / 2 - formW / 2;
        int formY = y + 25;

        graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.create_title"), x + width / 2, formY, 0xFFFFFFFF);
        graphics.drawString(font, Component.translatable("gui.warfront.faction.name_label"), formX, formY + 10, 0xFFCCCCCC, false);
        graphics.drawString(font, Component.translatable("gui.warfront.faction.desc_label"), formX, formY + 45, 0xFFCCCCCC, false);
        graphics.drawString(font, Component.translatable("gui.warfront.faction.color_label"), formX, formY + 80, 0xFFCCCCCC, false);

        colorPicker.render(graphics, formX, formY + 90);
    }

    public void renderSettings(GuiGraphics graphics, Font font, int x, int y, int width) {
        int formW = 240;
        int formX = x + width / 2 - formW / 2;
        int formY = y + 25;

        graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.settings_title"), x + width / 2, formY, 0xFFFFFFFF);
        graphics.drawString(font, Component.translatable("gui.warfront.faction.name_label"), formX, formY + 10, 0xFFCCCCCC, false);
        graphics.drawString(font, Component.translatable("gui.warfront.faction.desc_label_short"), formX, formY + 45, 0xFFCCCCCC, false);
        graphics.drawString(font, Component.translatable("gui.warfront.faction.color_label"), formX, formY + 80, 0xFFCCCCCC, false);

        colorPicker.render(graphics, formX, formY + 90);
    }

    public boolean mouseClicked(double mouseX, double mouseY, FactionPanel.Subview subview, int x, int y, int width) {
        if (subview != FactionPanel.Subview.CREATE && subview != FactionPanel.Subview.SETTINGS) {
            return false;
        }
        int formW = 240;
        int formX = x + width / 2 - formW / 2;
        int formY = y + 25;
        return colorPicker.mouseClicked(mouseX, mouseY, formX, formY + 90, hexStr -> {
            if (subview == FactionPanel.Subview.CREATE && createHexBox != null) createHexBox.setValue(hexStr);
            if (subview == FactionPanel.Subview.SETTINGS && settingsHexBox != null) settingsHexBox.setValue(hexStr);
        });
    }

    private void onSubmitCreateFaction() {
        if (createNameBox != null) {
            String name = createNameBox.getValue().trim();
            String desc = createDescBox != null ? createDescBox.getValue().trim() : "";
            if (!name.isEmpty()) {
                PacketDistributor.sendToServer(new CreateFactionPayload(name, desc, colorPicker.getSelectedColor()));
            }
        }
    }

    private void onSaveSettings(Runnable onSaveSuccess) {
        if (settingsNameBox != null) {
            String name = settingsNameBox.getValue().trim();
            String desc = settingsDescBox != null ? settingsDescBox.getValue().trim() : "";
            if (!name.isEmpty()) {
                PacketDistributor.sendToServer(new UpdateFactionSettingsPayload(name, desc, colorPicker.getSelectedColor()));
                onSaveSuccess.run();
            }
        }
    }
}
