package com.warfront.region.base.hq;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.Map;

/**
 * Persistent {@link SavedData} storing HQ portcullis open/breached flags per HQ anchor
 * in {@code data/warfront_hq_gates.dat} so world reloads never lose open-gate leases or invent false breaches.
 */
public final class HQGateSavedData extends SavedData {

    public static final String DATA_FILE_ID = "warfront_hq_gates";

    public static final class GateRecord {
        public boolean northOpen;
        public boolean southOpen;
        public boolean northBreached;
        public boolean southBreached;
    }

    private final Map<BlockPos, GateRecord> records = new HashMap<>();

    public static final Factory<HQGateSavedData> FACTORY = new Factory<>(
            HQGateSavedData::new,
            HQGateSavedData::load
    );

    public static HQGateSavedData get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_FILE_ID);
    }

    public HQGateSavedData() {
    }

    public GateRecord getOrCreateRecord(BlockPos anchor) {
        return records.computeIfAbsent(anchor.immutable(), a -> new GateRecord());
    }

    public void updateGate(BlockPos anchor, HQGatePortcullisController.GateId id, boolean open, boolean breached) {
        GateRecord rec = getOrCreateRecord(anchor);
        boolean changed = false;
        if (id == HQGatePortcullisController.GateId.NORTH) {
            if (rec.northOpen != open || rec.northBreached != breached) {
                rec.northOpen = open;
                rec.northBreached = breached;
                changed = true;
            }
        } else {
            if (rec.southOpen != open || rec.southBreached != breached) {
                rec.southOpen = open;
                rec.southBreached = breached;
                changed = true;
            }
        }
        if (changed) {
            setDirty();
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Map.Entry<BlockPos, GateRecord> entry : records.entrySet()) {
            BlockPos pos = entry.getKey();
            GateRecord rec = entry.getValue();
            CompoundTag rTag = new CompoundTag();
            rTag.putInt("x", pos.getX());
            rTag.putInt("y", pos.getY());
            rTag.putInt("z", pos.getZ());
            rTag.putBoolean("northOpen", rec.northOpen);
            rTag.putBoolean("southOpen", rec.southOpen);
            rTag.putBoolean("northBreached", rec.northBreached);
            rTag.putBoolean("southBreached", rec.southBreached);
            list.add(rTag);
        }
        tag.put("hqGates", list);
        return tag;
    }

    public static HQGateSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        HQGateSavedData data = new HQGateSavedData();
        ListTag list = tag.getList("hqGates", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag rTag = list.getCompound(i);
            BlockPos anchor = new BlockPos(rTag.getInt("x"), rTag.getInt("y"), rTag.getInt("z"));
            GateRecord rec = new GateRecord();
            rec.northOpen = rTag.getBoolean("northOpen");
            rec.southOpen = rTag.getBoolean("southOpen");
            rec.northBreached = rTag.getBoolean("northBreached");
            rec.southBreached = rTag.getBoolean("southBreached");
            data.records.put(anchor, rec);
        }
        return data;
    }
}
