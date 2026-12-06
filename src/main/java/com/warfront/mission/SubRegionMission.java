package com.warfront.mission;

import com.warfront.region.BaseTier;
import com.warfront.region.BiomeCategory;
import com.warfront.region.Faction;
import net.minecraft.network.chat.Component;

/**
 * Immutable descriptor for a single subregion's strategic mission assignment.
 *
 * Stores structured generation metadata required for UI display and
 * server-side mission execution:
 * <ul>
 *   <li>{@code type}: category of mission (e.g. ELIMINATE_HOSTILES_EASY, COMMAND_BUNKER)</li>
 *   <li>{@code objectiveType}: gameplay mechanics category (e.g. DESTROY_STRUCTURE, ELIMINATE_LEADER)</li>
 *   <li>{@code targetFaction}: enemy faction to be engaged</li>
 *   <li>{@code subX}, {@code subZ}: subregion index coordinates (0 or 1)</li>
 *   <li>{@code targetCount}: number of targets/progress units required</li>
 *   <li>{@code targetRoleName}: structured string identifier of primary target role (e.g. "COMMANDER", "SCOUT")</li>
 *   <li>{@code nameKey}: localization key for mission name</li>
 *   <li>{@code descriptionKey}: localization key for contextual mission briefing description</li>
 *   <li>{@code sourceBaseType}: base structure present in the region</li>
 *   <li>{@code biomeCategory}: biome classification variant</li>
 *   <li>{@code seed}: deterministic generation seed</li>
 *   <li>{@code isBaseMission}: whether this mission is a mandatory base mission</li>
 * </ul>
 */
public record SubRegionMission(
        MissionType type,
        ObjectiveType objectiveType,
        Faction targetFaction,
        int subX,
        int subZ,
        int targetCount,
        String targetRoleName,
        String nameKey,
        String descriptionKey,
        BaseTier sourceBaseType,
        BiomeCategory biomeCategory,
        long seed,
        boolean isBaseMission
) {
    /**
     * Localized mission name component.
     */
    public Component localizedName() {
        return Component.translatable(nameKey != null ? nameKey : "mission.warfront.eliminate_hostiles.name");
    }

    /**
     * Localized mission description component.
     */
    public Component localizedDescription() {
        return Component.translatable(descriptionKey != null ? descriptionKey : "mission.warfront.eliminate_hostiles.desc");
    }

    /**
     * Helper for UI button label.
     */
    public Component displayLabel() {
        Component nameComp = localizedName();
        if (isBaseMission) {
            return Component.literal("★ ").append(nameComp).append(" [" + targetCount + "]");
        }
        return nameComp.copy().append(" [" + targetCount + "]");
    }
}
