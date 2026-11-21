package com.warfront.client.faction;

import com.warfront.faction.FactionChatMessage;
import com.warfront.faction.FactionMessageType;
import com.warfront.network.faction.AcceptJoinRequestPayload;
import com.warfront.network.faction.SendFactionChatPayload;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Scrollable faction chat log view with wrapped lines, join-request accept links,
 * and message submission controls.
 */
public final class FactionChatView {

    private record ClickableAction(UUID requesterUuid, int left, int top, int right, int bottom) {}

    private static class RenderChatLine {
        final FactionChatMessage msg;
        final String prefixText;
        final String actionText;
        final FormattedCharSequence seq;

        RenderChatLine(FactionChatMessage msg, String prefixText, String actionText) {
            this.msg = msg;
            this.prefixText = prefixText;
            this.actionText = actionText;
            this.seq = null;
        }

        RenderChatLine(FactionChatMessage msg, FormattedCharSequence seq) {
            this.msg = msg;
            this.prefixText = null;
            this.actionText = null;
            this.seq = seq;
        }
    }

    private final List<ClickableAction> activeClickableActions = new ArrayList<>();
    private int chatScrollOffset = 0;

    private EditBox chatBox;
    private Button chatSendBtn;

    public void init(
            int rightColX, int chatY, int rightColW,
            Font font,
            Function<Button, Button> buttonAdder,
            Function<EditBox, EditBox> editBoxAdder
    ) {
        int chatInputW = rightColW - 54;
        chatBox = editBoxAdder.apply(new EditBox(font, rightColX, chatY, chatInputW, 18, Component.translatable("gui.warfront.faction.chat_hint")));
        chatBox.setHint(Component.translatable("gui.warfront.faction.chat_hint"));
        chatBox.setMaxLength(256);

        chatSendBtn = buttonAdder.apply(Button.builder(Component.translatable("gui.warfront.faction.send_btn"), b -> onSendChat())
                .bounds(rightColX + chatInputW + 4, chatY, 48, 18).build());
    }

    public void setControlsVisible() {
        chatBox.setVisible(true);
        chatSendBtn.visible = true;
    }

    public void renderChatList(GuiGraphics graphics, Font font, int chatX, int chatY, int chatW, int chatH, int mouseX, int mouseY) {
        FactionClientState state = FactionClientState.get();
        List<FactionChatMessage> history = state.getChatHistory();

        activeClickableActions.clear();

        graphics.fill(chatX, chatY, chatX + chatW, chatY + chatH, 0x880C0D0F);
        graphics.fill(chatX, chatY, chatX + chatW, chatY + 1, 0xFF2F343D);
        graphics.fill(chatX, chatY + chatH - 1, chatX + chatW, chatY + chatH, 0xFF2F343D);
        graphics.fill(chatX, chatY, chatX + 1, chatY + chatH, 0xFF2F343D);
        graphics.fill(chatX + chatW - 1, chatY, chatX + chatW, chatY + chatH, 0xFF2F343D);

        List<RenderChatLine> wrappedLines = new ArrayList<>();
        int maxTextWidth = chatW - 16;

        for (FactionChatMessage msg : history) {
            if (msg.type() == FactionMessageType.JOIN_REQUEST) {
                String prefix = Component.translatable("gui.warfront.faction.join_request_chat", msg.senderName()).getString();
                String acceptBtn = Component.translatable("gui.warfront.faction.accept_action").getString();
                wrappedLines.add(new RenderChatLine(msg, prefix, acceptBtn));
            } else if (msg.type() == FactionMessageType.SYSTEM) {
                Component comp = Component.translatable("gui.warfront.faction.system_prefix").append(msg.content());
                for (FormattedCharSequence seq : font.split(comp, maxTextWidth)) {
                    wrappedLines.add(new RenderChatLine(msg, seq));
                }
            } else {
                Component chatLine = Component.literal("§e" + msg.senderName() + ": §f").append(msg.content());
                for (FormattedCharSequence seq : font.split(chatLine, maxTextWidth)) {
                    wrappedLines.add(new RenderChatLine(msg, seq));
                }
            }
        }

        int lineHeight = 11;
        int totalHeight = wrappedLines.size() * lineHeight;
        int maxScroll = Math.max(0, totalHeight - (chatH - 8));
        chatScrollOffset = Math.clamp(chatScrollOffset, 0, maxScroll);

        int renderStartY = chatY + 4;

        graphics.enableScissor(chatX + 2, chatY + 2, chatX + chatW - 2, chatY + chatH - 2);

        for (int i = 0; i < wrappedLines.size(); i++) {
            RenderChatLine line = wrappedLines.get(i);
            int lineY = renderStartY + i * lineHeight - chatScrollOffset;

            if (lineY + lineHeight < chatY || lineY > chatY + chatH) {
                continue;
            }

            if (line.actionText != null && line.prefixText != null) {
                graphics.drawString(font, line.prefixText, chatX + 6, lineY, 0xFFFFFFFF, false);

                int prefixW = font.width(line.prefixText);
                int btnX = chatX + 6 + prefixW;
                int btnW = font.width(line.actionText);
                int btnH = 9;

                boolean hovered = (mouseX >= btnX && mouseX <= btnX + btnW && mouseY >= lineY && mouseY <= lineY + btnH);
                if (hovered) {
                    graphics.fill(btnX - 1, lineY - 1, btnX + btnW + 1, lineY + btnH, 0x4455FF55);
                    graphics.fill(btnX, lineY + btnH - 1, btnX + btnW, lineY + btnH, 0xFF55FF55);
                }

                graphics.drawString(font, line.actionText, btnX, lineY, 0xFF55FF55, false);

                if (line.msg.targetPlayerUuid() != null) {
                    activeClickableActions.add(new ClickableAction(line.msg.targetPlayerUuid(), btnX - 1, lineY - 1, btnX + btnW + 1, lineY + btnH));
                }
            } else if (line.seq != null) {
                graphics.drawString(font, line.seq, chatX + 6, lineY, 0xFFFFFFFF, false);
            }
        }

        graphics.disableScissor();

        if (totalHeight > chatH) {
            int scrollbarX = chatX + chatW - 4;
            int thumbH = Math.max(12, chatH * chatH / totalHeight);
            int thumbY = chatY + (chatH - thumbH) * chatScrollOffset / Math.max(1, maxScroll);
            graphics.fill(scrollbarX, chatY, scrollbarX + 2, chatY + chatH, 0xFF22252A);
            graphics.fill(scrollbarX, thumbY, scrollbarX + 2, thumbY + thumbH, 0xFF888E99);
        }
    }

    public boolean mouseClicked(double mouseX, double mouseY) {
        for (ClickableAction action : activeClickableActions) {
            if (mouseX >= action.left && mouseX <= action.right && mouseY >= action.top && mouseY <= action.bottom) {
                PacketDistributor.sendToServer(new AcceptJoinRequestPayload(action.requesterUuid));
                return true;
            }
        }
        return false;
    }

    public void scroll(double scrollY) {
        if (scrollY > 0) chatScrollOffset = Math.max(0, chatScrollOffset - 16);
        else if (scrollY < 0) chatScrollOffset += 16;
    }

    public boolean handleEnterKey() {
        if (chatBox != null && chatBox.isFocused()) {
            onSendChat();
            return true;
        }
        return false;
    }

    private void onSendChat() {
        if (chatBox != null) {
            String msg = chatBox.getValue().trim();
            if (!msg.isEmpty()) {
                PacketDistributor.sendToServer(new SendFactionChatPayload(msg));
                chatBox.setValue("");
            }
        }
    }
}
