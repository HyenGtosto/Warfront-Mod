package com.warfront.mission.site;

import com.warfront.Warfront;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Overworld {@link SavedData} storing palette-compressed original terrain/water/ice block states
 * for temporary mission sites and any in-flight deferred chunk restorations across restarts.
 */
public final class MissionSiteSnapshotStorage extends SavedData {

    private static final String DATA_NAME = "warfront_site_snapshots";
    private static final int COORD_BIAS = 512;
    private static final int COORD_MASK = 0x3FF; // 10 bits: [-512 .. +511]

    private static final Factory<MissionSiteSnapshotStorage> FACTORY =
            new Factory<>(MissionSiteSnapshotStorage::new, MissionSiteSnapshotStorage::load);

    public record PendingRestorationRecord(
            UUID missionInstanceId,
            BlockPos centerPos,
            List<MissionSiteSnapshot.BlockRestoreEntry> destructionEntries,
            List<MissionSiteSnapshot.BlockRestoreEntry> replacementEntries
    ) {}

    private final Map<UUID, MissionSiteSnapshot> activeSnapshots = new HashMap<>();
    private final Map<UUID, PendingRestorationRecord> pendingRestorations = new HashMap<>();

    private MissionSiteSnapshotStorage() {
    }

    public static MissionSiteSnapshotStorage get(ServerLevel level) {
        if (level == null || level.getServer() == null) {
            return null;
        }
        ServerLevel overworld = level.getServer().overworld();
        if (overworld == null) {
            return null;
        }
        return overworld.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    public void putActive(MissionSiteSnapshot snapshot) {
        if (snapshot == null || snapshot.missionInstanceId() == null) {
            return;
        }
        activeSnapshots.put(snapshot.missionInstanceId(), snapshot);
        setDirty();
    }

    public MissionSiteSnapshot getActive(UUID id) {
        return (id != null) ? activeSnapshots.get(id) : null;
    }

    public MissionSiteSnapshot removeActive(UUID id) {
        if (id == null) return null;
        MissionSiteSnapshot removed = activeSnapshots.remove(id);
        if (removed != null) {
            setDirty();
        }
        return removed;
    }

    public void putPendingRestoration(
            UUID id,
            BlockPos centerPos,
            List<MissionSiteSnapshot.BlockRestoreEntry> destructionEntries,
            List<MissionSiteSnapshot.BlockRestoreEntry> replacementEntries
    ) {
        if (id == null) return;
        List<MissionSiteSnapshot.BlockRestoreEntry> d = destructionEntries != null ? new ArrayList<>(destructionEntries) : List.of();
        List<MissionSiteSnapshot.BlockRestoreEntry> r = replacementEntries != null ? new ArrayList<>(replacementEntries) : List.of();
        if (d.isEmpty() && r.isEmpty()) {
            removePendingRestoration(id);
            return;
        }
        BlockPos anchor = centerPos != null ? centerPos.immutable()
                : (!d.isEmpty() ? d.get(0).pos() : r.get(0).pos());
        pendingRestorations.put(id, new PendingRestorationRecord(id, anchor, d, r));
        setDirty();
    }

    public void removePendingRestoration(UUID id) {
        if (id != null && pendingRestorations.remove(id) != null) {
            setDirty();
        }
    }

    public Collection<PendingRestorationRecord> getPendingRestorations() {
        return Collections.unmodifiableCollection(new ArrayList<>(pendingRestorations.values()));
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag activeList = new ListTag();
        for (MissionSiteSnapshot snap : activeSnapshots.values()) {
            if (snap.isEmpty()) continue;
            CompoundTag sTag = new CompoundTag();
            sTag.putUUID("id", snap.missionInstanceId());
            sTag.putInt("rx", snap.regionX());
            sTag.putInt("rz", snap.regionZ());
            sTag.putInt("sx", snap.subX());
            sTag.putInt("sz", snap.subZ());
            Map<BlockPos, BlockState> map = snap.getOriginalStatesView();
            BlockPos anchor = map.keySet().iterator().next();
            List<MissionSiteSnapshot.BlockRestoreEntry> entries = new ArrayList<>(map.size());
            for (Map.Entry<BlockPos, BlockState> e : map.entrySet()) {
                entries.add(new MissionSiteSnapshot.BlockRestoreEntry(e.getKey(), e.getValue()));
            }
            CompoundTag payload = new CompoundTag();
            encodeEntries(anchor, entries, payload);
            sTag.put("data", payload);
            activeList.add(sTag);
        }
        tag.put("active_snapshots", activeList);

        ListTag pendingList = new ListTag();
        for (PendingRestorationRecord rec : pendingRestorations.values()) {
            CompoundTag rTag = new CompoundTag();
            rTag.putUUID("id", rec.missionInstanceId());
            if (rec.centerPos() != null) {
                rTag.putInt("cx", rec.centerPos().getX());
                rTag.putInt("cy", rec.centerPos().getY());
                rTag.putInt("cz", rec.centerPos().getZ());
            }
            BlockPos anchor = rec.centerPos() != null ? rec.centerPos()
                    : (!rec.destructionEntries().isEmpty() ? rec.destructionEntries().get(0).pos()
                    : (!rec.replacementEntries().isEmpty() ? rec.replacementEntries().get(0).pos() : BlockPos.ZERO));
            CompoundTag destTag = new CompoundTag();
            encodeEntries(anchor, rec.destructionEntries(), destTag);
            rTag.put("destruction", destTag);

            CompoundTag repTag = new CompoundTag();
            encodeEntries(anchor, rec.replacementEntries(), repTag);
            rTag.put("replacement", repTag);
            pendingList.add(rTag);
        }
        tag.put("pending_restorations", pendingList);
        return tag;
    }

    private static MissionSiteSnapshotStorage load(CompoundTag tag, HolderLookup.Provider registries) {
        MissionSiteSnapshotStorage storage = new MissionSiteSnapshotStorage();
        HolderGetter<Block> blockGetter = registries.lookupOrThrow(Registries.BLOCK);

        if (tag.contains("active_snapshots", Tag.TAG_LIST)) {
            ListTag activeList = tag.getList("active_snapshots", Tag.TAG_COMPOUND);
            for (int i = 0; i < activeList.size(); i++) {
                CompoundTag sTag = activeList.getCompound(i);
                if (!sTag.hasUUID("id") || !sTag.contains("data", Tag.TAG_COMPOUND)) continue;
                UUID id = sTag.getUUID("id");
                MissionSiteSnapshot snap = new MissionSiteSnapshot(
                        id, sTag.getInt("rx"), sTag.getInt("rz"), sTag.getInt("sx"), sTag.getInt("sz"));
                List<MissionSiteSnapshot.BlockRestoreEntry> entries =
                        decodeEntries(sTag.getCompound("data"), blockGetter);
                Map<BlockPos, BlockState> map = new HashMap<>(entries.size());
                for (MissionSiteSnapshot.BlockRestoreEntry e : entries) {
                    map.put(e.pos(), e.targetState());
                }
                snap.loadEntries(map);
                if (!snap.isEmpty()) {
                    storage.activeSnapshots.put(id, snap);
                }
            }
        }

        if (tag.contains("pending_restorations", Tag.TAG_LIST)) {
            ListTag pendingList = tag.getList("pending_restorations", Tag.TAG_COMPOUND);
            for (int i = 0; i < pendingList.size(); i++) {
                CompoundTag rTag = pendingList.getCompound(i);
                if (!rTag.hasUUID("id")) continue;
                UUID id = rTag.getUUID("id");
                BlockPos center = rTag.contains("cx")
                        ? new BlockPos(rTag.getInt("cx"), rTag.getInt("cy"), rTag.getInt("cz"))
                        : BlockPos.ZERO;
                List<MissionSiteSnapshot.BlockRestoreEntry> d = rTag.contains("destruction", Tag.TAG_COMPOUND)
                        ? decodeEntries(rTag.getCompound("destruction"), blockGetter) : List.of();
                List<MissionSiteSnapshot.BlockRestoreEntry> r = rTag.contains("replacement", Tag.TAG_COMPOUND)
                        ? decodeEntries(rTag.getCompound("replacement"), blockGetter) : List.of();
                if (!d.isEmpty() || !r.isEmpty()) {
                    storage.pendingRestorations.put(id, new PendingRestorationRecord(id, center, d, r));
                }
            }
        }

        Warfront.LOGGER.info("Loaded {} active site snapshot(s) and {} pending restoration(s).",
                storage.activeSnapshots.size(), storage.pendingRestorations.size());
        return storage;
    }

    /**
     * Palette + packed long[] encoder: 8 bytes/entry for offsets within [-512..+511] of {@code anchor},
     * with overflow fallback for distant coordinates.
     */
    public static void encodeEntries(
            BlockPos anchor,
            Collection<MissionSiteSnapshot.BlockRestoreEntry> entries,
            CompoundTag outTag
    ) {
        BlockPos origin = (anchor != null) ? anchor : BlockPos.ZERO;
        outTag.putInt("ox", origin.getX());
        outTag.putInt("oy", origin.getY());
        outTag.putInt("oz", origin.getZ());

        Map<BlockState, Integer> paletteIndex = new LinkedHashMap<>();
        List<Long> packed = new ArrayList<>(entries.size());
        ListTag overflow = new ListTag();

        for (MissionSiteSnapshot.BlockRestoreEntry e : entries) {
            BlockPos pos = e.pos();
            BlockState state = (e.targetState() != null) ? e.targetState() : Blocks.AIR.defaultBlockState();
            int pIdx = paletteIndex.computeIfAbsent(state, s -> paletteIndex.size());

            int dx = pos.getX() - origin.getX();
            int dy = pos.getY() - origin.getY();
            int dz = pos.getZ() - origin.getZ();

            if (dx >= -COORD_BIAS && dx < COORD_BIAS
                    && dy >= -COORD_BIAS && dy < COORD_BIAS
                    && dz >= -COORD_BIAS && dz < COORD_BIAS
                    && pIdx <= 0xFFFF) {
                packed.add(packOffsetAndPalette(dx, dy, dz, pIdx));
            } else {
                CompoundTag ov = new CompoundTag();
                ov.putInt("x", pos.getX());
                ov.putInt("y", pos.getY());
                ov.putInt("z", pos.getZ());
                ov.putInt("s", pIdx);
                overflow.add(ov);
            }
        }

        ListTag paletteTag = new ListTag();
        for (BlockState state : paletteIndex.keySet()) {
            paletteTag.add(NbtUtils.writeBlockState(state));
        }
        outTag.put("palette", paletteTag);

        long[] packedArr = new long[packed.size()];
        for (int i = 0; i < packed.size(); i++) {
            packedArr[i] = packed.get(i);
        }
        outTag.putLongArray("packed", packedArr);
        if (!overflow.isEmpty()) {
            outTag.put("overflow", overflow);
        }
    }

    public static List<MissionSiteSnapshot.BlockRestoreEntry> decodeEntries(
            CompoundTag inTag,
            HolderGetter<Block> blockGetter
    ) {
        if (inTag == null || !inTag.contains("palette", Tag.TAG_LIST)) {
            return List.of();
        }
        BlockPos origin = new BlockPos(inTag.getInt("ox"), inTag.getInt("oy"), inTag.getInt("oz"));
        ListTag paletteTag = inTag.getList("palette", Tag.TAG_COMPOUND);
        BlockState[] palette = new BlockState[paletteTag.size()];
        for (int i = 0; i < paletteTag.size(); i++) {
            palette[i] = NbtUtils.readBlockState(blockGetter, paletteTag.getCompound(i));
        }

        long[] packedArr = inTag.getLongArray("packed");
        List<MissionSiteSnapshot.BlockRestoreEntry> result = new ArrayList<>(packedArr.length);
        for (long word : packedArr) {
            int[] u = unpackOffsetAndPalette(word);
            int pIdx = u[3];
            BlockState st = (pIdx >= 0 && pIdx < palette.length) ? palette[pIdx] : Blocks.AIR.defaultBlockState();
            result.add(new MissionSiteSnapshot.BlockRestoreEntry(origin.offset(u[0], u[1], u[2]), st));
        }

        if (inTag.contains("overflow", Tag.TAG_LIST)) {
            ListTag ovList = inTag.getList("overflow", Tag.TAG_COMPOUND);
            for (int i = 0; i < ovList.size(); i++) {
                CompoundTag ov = ovList.getCompound(i);
                int pIdx = ov.getInt("s");
                BlockState st = (pIdx >= 0 && pIdx < palette.length) ? palette[pIdx] : Blocks.AIR.defaultBlockState();
                result.add(new MissionSiteSnapshot.BlockRestoreEntry(
                        new BlockPos(ov.getInt("x"), ov.getInt("y"), ov.getInt("z")), st));
            }
        }
        return result;
    }

    public static long packOffsetAndPalette(int dx, int dy, int dz, int paletteIdx) {
        return (((long) (dx + COORD_BIAS) & COORD_MASK) << 36)
                | (((long) (dy + COORD_BIAS) & COORD_MASK) << 26)
                | (((long) (dz + COORD_BIAS) & COORD_MASK) << 16)
                | (paletteIdx & 0xFFFFL);
    }

    public static int[] unpackOffsetAndPalette(long word) {
        int dx = (int) ((word >>> 36) & COORD_MASK) - COORD_BIAS;
        int dy = (int) ((word >>> 26) & COORD_MASK) - COORD_BIAS;
        int dz = (int) ((word >>> 16) & COORD_MASK) - COORD_BIAS;
        int pIdx = (int) (word & 0xFFFFL);
        return new int[] { dx, dy, dz, pIdx };
    }
}
