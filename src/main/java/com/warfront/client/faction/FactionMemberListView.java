package com.warfront.client.faction;

import com.mojang.authlib.GameProfile;
import com.warfront.faction.FactionMember;
import com.warfront.network.faction.LeaveFactionPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Scrollable faction member roster view and contextual Kick / Leave popup handler.
 */
public final class FactionMemberListView {

    public static class MemberPopup {
        final UUID targetUuid;
        final String targetName;
        final int x, y, width, height;
        final boolean isKick;

        MemberPopup(UUID targetUuid, String targetName, int x, int y, int width, int height, boolean isKick) {
            this.targetUuid = targetUuid;
            this.targetName = targetName;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.isKick = isKick;
        }

        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + width && my >= y && my <= y + height;
        }
    }

    private int memberScrollOffset = 0;
    private MemberPopup activeMemberPopup = null;

    public void clearPopup() {
        this.activeMemberPopup = null;
    }

    public void renderList(GuiGraphics graphics, Font font, int listX, int listY, int listW, int listH, int mouseX, int mouseY) {
        FactionClientState state = FactionClientState.get();
        List<FactionMember> members = state.getMembers();

        int rowHeight = 20;
        int totalHeight = members.size() * rowHeight;
        int maxScroll = Math.max(0, totalHeight - listH);
        memberScrollOffset = Math.clamp(memberScrollOffset, 0, maxScroll);

        graphics.enableScissor(listX, listY, listX + listW, listY + listH);

        var localPlayer = Minecraft.getInstance().player;
        UUID myUuid = localPlayer != null ? localPlayer.getUUID() : null;

        for (int i = 0; i < members.size(); i++) {
            FactionMember m = members.get(i);
            int rowY = listY + i * rowHeight - memberScrollOffset;

            if (rowY + rowHeight < listY || rowY > listY + listH) {
                continue;
            }

            boolean hovered = (mouseX >= listX && mouseX <= listX + listW && mouseY >= rowY && mouseY <= rowY + rowHeight);
            if (hovered) {
                graphics.fill(listX, rowY, listX + listW, rowY + rowHeight, 0x33FFFFFF);
            }

            try {
                GameProfile profile = new GameProfile(m.uuid(), m.name());
                PlayerSkin skin = Minecraft.getInstance().getSkinManager().getInsecureSkin(profile);
                if (skin != null && skin.texture() != null) {
                    PlayerFaceRenderer.draw(graphics, skin.texture(), listX + 4, rowY + 2, 16);
                } else {
                    graphics.fill(listX + 4, rowY + 2, listX + 20, rowY + 18, 0xFF888888);
                }
            } catch (Exception e) {
                graphics.fill(listX + 4, rowY + 2, listX + 20, rowY + 18, 0xFF888888);
            }

            String nameDisplay = m.name();
            if (m.uuid().equals(myUuid)) {
                nameDisplay = Component.translatable("gui.warfront.faction.you_tag", nameDisplay).getString();
            }
            graphics.drawString(font, nameDisplay, listX + 24, rowY + 6, 0xFFFFFFFF, false);

            if (m.role().isLeader()) {
                graphics.drawString(font, "§b◆", listX + listW - 14, rowY + 6, 0xFF55FFFF, false);
            } else {
                graphics.drawString(font, "§7●", listX + listW - 14, rowY + 6, 0xFFAAAAAA, false);
            }
        }

        graphics.disableScissor();

        if (totalHeight > listH) {
            int scrollbarX = listX + listW - 4;
            int thumbH = Math.max(12, listH * listH / totalHeight);
            int thumbY = listY + (listH - thumbH) * memberScrollOffset / Math.max(1, maxScroll);
            graphics.fill(scrollbarX, listY, scrollbarX + 2, listY + listH, 0xFF22252A);
            graphics.fill(scrollbarX, thumbY, scrollbarX + 2, thumbY + thumbH, 0xFF888E99);
        }
    }

    public void renderPopup(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
        if (activeMemberPopup == null) return;

        int px = activeMemberPopup.x;
        int py = activeMemberPopup.y;
        int pw = activeMemberPopup.width;
        int ph = activeMemberPopup.height;

        boolean hovered = activeMemberPopup.contains(mouseX, mouseY);
        int bg = activeMemberPopup.isKick ? (hovered ? 0xFFE63946 : 0xFFB71C1C) : (hovered ? 0xFFF77F00 : 0xFFD35400);
        int border = 0xFFFFFFFF;

        graphics.fill(px, py, px + pw, py + ph, bg);
        graphics.fill(px, py, px + pw, py + 1, border);
        graphics.fill(px, py + ph - 1, px + pw, py + ph, border);
        graphics.fill(px, py, px + 1, py + ph, border);
        graphics.fill(px + pw - 1, py, px + pw, py + ph, border);

        String btnLabel = Component.translatable(activeMemberPopup.isKick ? "gui.warfront.faction.kick_popup" : "gui.warfront.faction.leave_popup").getString();
        graphics.drawCenteredString(font, btnLabel, px + pw / 2, py + (ph - 8) / 2, 0xFFFFFFFF);
    }

    public boolean handlePopupClick(double mouseX, double mouseY, BiConsumer<UUID, String> onKickRequest) {
        if (activeMemberPopup == null) {
            return false;
        }
        if (activeMemberPopup.contains(mouseX, mouseY)) {
            if (activeMemberPopup.isKick) {
                onKickRequest.accept(activeMemberPopup.targetUuid, activeMemberPopup.targetName);
            } else {
                PacketDistributor.sendToServer(new LeaveFactionPayload());
            }
            activeMemberPopup = null;
            return true;
        }
        activeMemberPopup = null;
        return false;
    }

    public boolean handleListClick(double mouseX, double mouseY, int x, int contentTop, int leftColW, int memberListH) {
        if (mouseX < x + 2 || mouseX > x + leftColW - 2 || mouseY < contentTop || mouseY > contentTop + memberListH) {
            return false;
        }
        List<FactionMember> members = FactionClientState.get().getMembers();
        int rowHeight = 20;
        int clickedIndex = (int) (mouseY - contentTop + memberScrollOffset) / rowHeight;

        if (clickedIndex >= 0 && clickedIndex < members.size()) {
            FactionMember m = members.get(clickedIndex);
            var localPlayer = Minecraft.getInstance().player;
            UUID myUuid = localPlayer != null ? localPlayer.getUUID() : null;
            boolean isMe = m.uuid().equals(myUuid);

            int rowY = contentTop + clickedIndex * rowHeight - memberScrollOffset;
            int popupW = 44;
            int popupH = 16;
            int popupX = x + leftColW - popupW - 8;
            int popupY = rowY + 2;

            if (isMe) {
                activeMemberPopup = new MemberPopup(m.uuid(), m.name(), popupX, popupY, popupW, popupH, false);
                return true;
            } else if (FactionClientState.get().isOwner()) {
                activeMemberPopup = new MemberPopup(m.uuid(), m.name(), popupX, popupY, popupW, popupH, true);
                return true;
            }
        }
        return false;
    }

    public void scroll(double scrollY) {
        if (scrollY > 0) memberScrollOffset = Math.max(0, memberScrollOffset - 20);
        else if (scrollY < 0) memberScrollOffset += 20;
    }
}
