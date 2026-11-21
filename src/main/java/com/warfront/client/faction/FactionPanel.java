package com.warfront.client.faction;

import com.warfront.network.faction.DisbandFactionPayload;
import com.warfront.network.faction.InvitePlayerPayload;
import com.warfront.network.faction.KickPlayerPayload;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Coordinates the strategic map's Faction tab views, modal confirmations,
 * invite controls, and event dispatch.
 */
public class FactionPanel {

    public enum Subview {
        MAIN,
        CREATE,
        SETTINGS
    }

    public enum ConfirmationType {
        NONE,
        KICK,
        DISBAND
    }

    private Subview subview = Subview.MAIN;
    private ConfirmationType confirmationType = ConfirmationType.NONE;
    private UUID confirmTargetUuid = null;
    private String confirmTargetName = "";

    private int x;
    private int y;
    private int width;
    private int height;

    private final NotInFactionView notInFactionView = new NotInFactionView();
    private final CreateEditFactionView createEditView = new CreateEditFactionView();
    private final FactionMemberListView memberListView = new FactionMemberListView();
    private final FactionChatView chatView = new FactionChatView();

    private Button settingsBtn;
    private EditBox inviteBox;
    private Button inviteBtn;

    private boolean panelVisible = false;
    private final List<Button> allButtons = new ArrayList<>();
    private final List<EditBox> allEditBoxes = new ArrayList<>();

    public FactionPanel() {
        FactionClientState.get().setOnStateChanged(this::onStateChanged);
    }

    public void setPanelVisible(boolean visible) {
        this.panelVisible = visible;
        if (!visible) {
            memberListView.clearPopup();
            clearConfirmation();
        }
        updateWidgetVisibility();
    }

    public boolean isPanelVisible() {
        return panelVisible;
    }

    private void clearConfirmation() {
        confirmationType = ConfirmationType.NONE;
        confirmTargetUuid = null;
        confirmTargetName = "";
    }

    private void onStateChanged() {
        if (FactionClientState.get().isInFaction()) {
            if (subview == Subview.CREATE) {
                subview = Subview.MAIN;
            }
            notInFactionView.clearPopup();
        } else {
            if (subview == Subview.SETTINGS) {
                subview = Subview.MAIN;
            }
            clearConfirmation();
        }
        updateWidgetVisibility();
    }

    public void init(int x, int y, int width, int height, Font font, Consumer<AbstractWidget> widgetConsumer) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;

        allButtons.clear();
        allEditBoxes.clear();
        memberListView.clearPopup();
        clearConfirmation();

        notInFactionView.init(
                x, y, width, height, font,
                btn -> addButton(btn, widgetConsumer),
                box -> addEditBox(box, widgetConsumer),
                () -> {
                    subview = Subview.CREATE;
                    createEditView.prepareForCreate();
                    updateWidgetVisibility();
                },
                this::updateWidgetVisibility
        );

        createEditView.init(
                x, y, width, font,
                btn -> addButton(btn, widgetConsumer),
                box -> addEditBox(box, widgetConsumer),
                () -> {
                    subview = Subview.MAIN;
                    updateWidgetVisibility();
                },
                () -> {
                    subview = Subview.MAIN;
                    updateWidgetVisibility();
                },
                () -> {
                    confirmationType = ConfirmationType.DISBAND;
                    updateWidgetVisibility();
                }
        );

        int leftColW = Math.max(120, (int) (width * 0.32D));
        int rightColX = x + leftColW + 6;
        int rightColW = width - leftColW - 12;

        settingsBtn = addButton(Button.builder(Component.translatable("gui.warfront.faction.settings_btn"), b -> {
            subview = Subview.SETTINGS;
            createEditView.prepareForSettings(FactionClientState.get());
            updateWidgetVisibility();
        }).bounds(x + width - 75, y + 5, 70, 18).build(), widgetConsumer);

        int inviteY = y + height - 44;
        inviteBtn = addButton(Button.builder(Component.translatable("gui.warfront.faction.invite_player_btn"), b -> onInvitePlayer())
                .bounds(x + 6, inviteY, leftColW - 12, 18).build(), widgetConsumer);

        inviteBox = addEditBox(new EditBox(font, x + 6, inviteY + 22, leftColW - 12, 18, Component.translatable("gui.warfront.faction.invite_player_btn")), widgetConsumer);
        inviteBox.setHint(Component.translatable("gui.warfront.faction.invite_hint"));

        chatView.init(
                rightColX, y + height - 24, rightColW, font,
                btn -> addButton(btn, widgetConsumer),
                box -> addEditBox(box, widgetConsumer)
        );

        updateWidgetVisibility();
    }

    private Button addButton(Button btn, Consumer<AbstractWidget> consumer) {
        allButtons.add(btn);
        consumer.accept(btn);
        return btn;
    }

    private EditBox addEditBox(EditBox box, Consumer<AbstractWidget> consumer) {
        allEditBoxes.add(box);
        consumer.accept(box);
        return box;
    }

    private void onInvitePlayer() {
        if (inviteBox != null) {
            String target = inviteBox.getValue().trim();
            if (!target.isEmpty()) {
                PacketDistributor.sendToServer(new InvitePlayerPayload(target));
                inviteBox.setValue("");
            }
        }
    }

    public void updateWidgetVisibility() {
        for (Button b : allButtons) b.visible = false;
        for (EditBox e : allEditBoxes) e.setVisible(false);

        if (!panelVisible || confirmationType != ConfirmationType.NONE) {
            return;
        }

        boolean inFaction = FactionClientState.get().isInFaction();
        if (!inFaction) {
            if (subview == Subview.CREATE) {
                createEditView.setCreateWidgetsVisible();
            } else {
                notInFactionView.updateVisibility(true);
            }
        } else {
            if (subview == Subview.SETTINGS && FactionClientState.get().isOwner()) {
                createEditView.setSettingsWidgetsVisible();
            } else {
                subview = Subview.MAIN;
                settingsBtn.visible = FactionClientState.get().isOwner();
                inviteBtn.visible = true;
                inviteBox.setVisible(true);
                chatView.setControlsVisible();
            }
        }
    }

    public void render(GuiGraphics graphics, Font font, int mouseX, int mouseY, float partialTick) {
        if (!panelVisible) return;

        graphics.fill(x, y, x + width, y + height, 0xEE121417);
        graphics.fill(x, y, x + width, y + 1, 0xFF7A715D);
        graphics.fill(x, y + height - 1, x + width, y + height, 0xFF7A715D);
        graphics.fill(x, y, x + 1, y + height, 0xFF7A715D);
        graphics.fill(x + width - 1, y, x + width, y + height, 0xFF7A715D);

        boolean inFaction = FactionClientState.get().isInFaction();

        if (!inFaction) {
            if (subview == Subview.CREATE) {
                createEditView.renderCreate(graphics, font, x, y, width);
            } else {
                notInFactionView.render(graphics, font, x, y, width, height);
            }
        } else {
            if (subview == Subview.SETTINGS) {
                createEditView.renderSettings(graphics, font, x, y, width);
            } else {
                renderInFactionScreen(graphics, font, mouseX, mouseY);
            }
        }

        Component feedback = FactionClientState.get().getLastFeedback();
        if (feedback != null) {
            boolean success = FactionClientState.get().isLastFeedbackSuccess();
            int color = success ? 0xFF55FF55 : 0xFFFF5555;
            graphics.drawCenteredString(font, feedback, x + width / 2, y + height - 14, color);
        }
    }

    public void renderPopups(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
        if (!panelVisible) return;
        memberListView.renderPopup(graphics, font, mouseX, mouseY);
        renderConfirmationModal(graphics, font, mouseX, mouseY);
    }

    private void renderInFactionScreen(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
        FactionClientState state = FactionClientState.get();

        int headerH = 26;
        graphics.fill(x + 1, y + 1, x + width - 1, y + headerH, 0xFF1C2026);
        graphics.fill(x + 1, y + headerH, x + width - 1, y + headerH + 1, 0xFF7A715D);

        int swatchSize = 16;
        int swatchX = x + 8;
        int swatchY = y + 5;
        graphics.fill(swatchX, swatchY, swatchX + swatchSize, swatchY + swatchSize, 0xFF000000 | state.getColor());
        graphics.fill(swatchX, swatchY, swatchX + swatchSize, swatchY + 1, 0xFFFFFFFF);
        graphics.fill(swatchX, swatchY + swatchSize - 1, swatchX + swatchSize, swatchY + swatchSize, 0xFFFFFFFF);
        graphics.fill(swatchX, swatchY, swatchX + 1, swatchY + swatchSize, 0xFFFFFFFF);
        graphics.fill(swatchX + swatchSize - 1, swatchY, swatchX + swatchSize, swatchY + swatchSize, 0xFFFFFFFF);

        graphics.drawString(font, "§bℹ", swatchX + swatchSize + 4, swatchY + 4, 0xFFFFFFFF, false);

        String titleStr = "§f§l" + state.getFactionName();
        graphics.drawCenteredString(font, titleStr, x + width / 2, y + 8, 0xFFFFFFFF);

        int leftColW = Math.max(120, (int) (width * 0.32D));
        int contentTop = y + headerH + 2;
        int bottomReserve = 48;
        int memberListH = height - headerH - bottomReserve - 6;

        graphics.fill(x + leftColW, contentTop, x + leftColW + 1, y + height - 2, 0xFF3E434D);

        memberListView.renderList(graphics, font, x + 2, contentTop, leftColW - 4, memberListH, mouseX, mouseY);

        int rightColX = x + leftColW + 4;
        int rightColW = width - leftColW - 8;
        int chatListH = height - headerH - 32;

        chatView.renderChatList(graphics, font, rightColX, contentTop, rightColW, chatListH, mouseX, mouseY);
    }

    private void renderConfirmationModal(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
        if (confirmationType == ConfirmationType.NONE) return;

        graphics.fill(x, y, x + width, y + height, 0xAA000000);

        int modalW = 240;
        int modalH = 92;
        int modalX = x + (width - modalW) / 2;
        int modalY = y + (height - modalH) / 2;

        graphics.fill(modalX, modalY, modalX + modalW, modalY + modalH, 0xF0181A1D);
        graphics.fill(modalX, modalY, modalX + modalW, modalY + 1, 0xFFE63946);
        graphics.fill(modalX, modalY + modalH - 1, modalX + modalW, modalY + modalH, 0xFFE63946);
        graphics.fill(modalX, modalY, modalX + 1, modalY + modalH, 0xFFE63946);
        graphics.fill(modalX + modalW - 1, modalY, modalX + modalW, modalY + modalH, 0xFFE63946);

        if (confirmationType == ConfirmationType.DISBAND) {
            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.disband_modal_title"), modalX + modalW / 2, modalY + 14, 0xFFFFFFFF);
            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.disband_modal_desc"), modalX + modalW / 2, modalY + 28, 0xFFAAAAAA);
            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.disband_modal_warning"), modalX + modalW / 2, modalY + 40, 0xFFFF5555);
        } else if (confirmationType == ConfirmationType.KICK) {
            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.kick_modal_title"), modalX + modalW / 2, modalY + 14, 0xFFFFFFFF);
            Component targetDisplay = confirmTargetName.isEmpty()
                    ? Component.translatable("gui.warfront.faction.this_player")
                    : Component.literal(confirmTargetName);
            graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.kick_modal_desc", targetDisplay), modalX + modalW / 2, modalY + 30, 0xFFAAAAAA);
        }

        int btnW = 86;
        int btnH = 20;
        int gap = 14;
        int totalBtnW = btnW * 2 + gap;
        int btnY = modalY + 62;

        int btnConfirmX = modalX + (modalW - totalBtnW) / 2;
        int btnCancelX = btnConfirmX + btnW + gap;

        boolean confirmHovered = (mouseX >= btnConfirmX && mouseX <= btnConfirmX + btnW && mouseY >= btnY && mouseY <= btnY + btnH);
        int confirmBg = confirmHovered ? 0xFFE63946 : 0xFFB71C1C;
        graphics.fill(btnConfirmX, btnY, btnConfirmX + btnW, btnY + btnH, confirmBg);
        graphics.fill(btnConfirmX, btnY, btnConfirmX + btnW, btnY + 1, 0xFFFFFFFF);
        graphics.fill(btnConfirmX, btnY + btnH - 1, btnConfirmX + btnW, btnY + btnH, 0xFFFFFFFF);
        graphics.fill(btnConfirmX, btnY, btnConfirmX + 1, btnY + btnH, 0xFFFFFFFF);
        graphics.fill(btnConfirmX + btnW - 1, btnY, btnConfirmX + btnW, btnY + btnH, 0xFFFFFFFF);
        graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.confirm_btn"), btnConfirmX + btnW / 2, btnY + 6, 0xFFFFFFFF);

        boolean cancelHovered = (mouseX >= btnCancelX && mouseX <= btnCancelX + btnW && mouseY >= btnY && mouseY <= btnY + btnH);
        int cancelBg = cancelHovered ? 0xFF4A4E57 : 0xFF2F343D;
        graphics.fill(btnCancelX, btnY, btnCancelX + btnW, btnY + btnH, cancelBg);
        graphics.fill(btnCancelX, btnY, btnCancelX + btnW, btnY + 1, 0xFF888E99);
        graphics.fill(btnCancelX, btnY + btnH - 1, btnCancelX + btnW, btnY + btnH, 0xFF888E99);
        graphics.fill(btnCancelX, btnY, btnCancelX + 1, btnY + btnH, 0xFF888E99);
        graphics.fill(btnCancelX + btnW - 1, btnY, btnCancelX + btnW, btnY + btnH, 0xFF888E99);
        graphics.drawCenteredString(font, Component.translatable("gui.warfront.faction.cancel_btn"), btnCancelX + btnW / 2, btnY + 6, 0xFFFFFFFF);
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }

        if (confirmationType != ConfirmationType.NONE) {
            int modalW = 240;
            int modalH = 92;
            int modalX = x + (width - modalW) / 2;
            int modalY = y + (height - modalH) / 2;

            int btnW = 86;
            int btnH = 20;
            int gap = 14;
            int totalBtnW = btnW * 2 + gap;
            int btnY = modalY + 62;

            int btnConfirmX = modalX + (modalW - totalBtnW) / 2;
            int btnCancelX = btnConfirmX + btnW + gap;

            if (mouseX >= btnConfirmX && mouseX <= btnConfirmX + btnW && mouseY >= btnY && mouseY <= btnY + btnH) {
                if (confirmationType == ConfirmationType.DISBAND) {
                    PacketDistributor.sendToServer(new DisbandFactionPayload());
                    subview = Subview.MAIN;
                } else if (confirmationType == ConfirmationType.KICK && confirmTargetUuid != null) {
                    PacketDistributor.sendToServer(new KickPlayerPayload(confirmTargetUuid));
                }
                clearConfirmation();
                updateWidgetVisibility();
                return true;
            } else if (mouseX >= btnCancelX && mouseX <= btnCancelX + btnW && mouseY >= btnY && mouseY <= btnY + btnH) {
                clearConfirmation();
                updateWidgetVisibility();
                return true;
            } else {
                if (mouseX < modalX || mouseX > modalX + modalW || mouseY < modalY || mouseY > modalY + modalH) {
                    clearConfirmation();
                    updateWidgetVisibility();
                }
                return true;
            }
        }

        if (memberListView.handlePopupClick(mouseX, mouseY, (uuid, name) -> {
            confirmTargetUuid = uuid;
            confirmTargetName = name;
            confirmationType = ConfirmationType.KICK;
            updateWidgetVisibility();
        })) {
            return true;
        }

        if (createEditView.mouseClicked(mouseX, mouseY, subview, x, y, width)) {
            return true;
        }

        if (FactionClientState.get().isInFaction() && subview == Subview.MAIN) {
            int headerH = 26;
            int leftColW = Math.max(120, (int) (width * 0.32D));
            int contentTop = y + headerH + 2;
            int bottomReserve = 48;
            int memberListH = height - headerH - bottomReserve - 6;

            if (memberListView.handleListClick(mouseX, mouseY, x, contentTop, leftColW, memberListH)) {
                return true;
            }
            if (chatView.mouseClicked(mouseX, mouseY)) {
                return true;
            }
        }

        return false;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!FactionClientState.get().isInFaction() || subview != Subview.MAIN) {
            return false;
        }

        int headerH = 26;
        int leftColW = Math.max(120, (int) (width * 0.32D));
        int contentTop = y + headerH + 2;

        if (mouseX >= x && mouseX <= x + leftColW && mouseY >= contentTop && mouseY <= y + height) {
            memberListView.scroll(scrollY);
            return true;
        }

        if (mouseX > x + leftColW && mouseX <= x + width && mouseY >= contentTop && mouseY <= y + height - 24) {
            chatView.scroll(scrollY);
            return true;
        }

        return false;
    }

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && confirmationType != ConfirmationType.NONE) {
            clearConfirmation();
            updateWidgetVisibility();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            if (chatView.handleEnterKey()) {
                return true;
            }
            if (inviteBox != null && inviteBox.isFocused()) {
                onInvitePlayer();
                return true;
            }
            if (notInFactionView.handleEnterKey()) {
                return true;
            }
        }
        return false;
    }
}
