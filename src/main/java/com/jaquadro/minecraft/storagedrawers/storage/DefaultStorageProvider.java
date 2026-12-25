package com.jaquadro.minecraft.storagedrawers.storage;

import net.minecraft.tileentity.TileEntity;

import com.jaquadro.minecraft.storagedrawers.api.storage.IDrawerGroup;
import com.jaquadro.minecraft.storagedrawers.api.storage.attribute.LockAttribute;
import com.jaquadro.minecraft.storagedrawers.network.CountUpdateBatcher;

public class DefaultStorageProvider implements IStorageProvider {

    TileEntity tile;
    IDrawerGroup group;

    public DefaultStorageProvider(TileEntity tileEntity, IDrawerGroup drawerGroup) {
        tile = tileEntity;
        group = drawerGroup;
    }

    @Override
    public boolean isCentrallyManaged() {
        return false;
    }

    @Override
    public int getSlotCount(int slot) {
        return 0;
    }

    @Override
    public void setSlotCount(int slot, int amount) {}

    @Override
    public int getSlotStackCapacity(int slot) {
        return 0;
    }

    @Override
    public boolean isLocked(int slot, LockAttribute attr) {
        return false;
    }

    @Override
    public boolean isVoid(int slot) {
        return false;
    }

    @Override
    public boolean isShrouded(int slot) {
        return false;
    }

    @Override
    public boolean isDowngraded(int slot) {
        return false;
    }

    @Override
    public boolean setIsShrouded(int slot, boolean state) {
        return false;
    }

    @Override
    public boolean isQuantified(int slot) {
        return false;
    }

    @Override
    public boolean setIsQuantified(int slot, boolean state) {
        return false;
    }

    @Override
    public boolean isStorageUnlimited(int slot) {
        return false;
    }

    @Override
    public boolean isVendingUnlimited(int slot) {
        return false;
    }

    @Override
    public boolean isRedstone(int slot) {
        return false;
    }

    @Override
    public void markAmountDirty(int slot) {
        if (tile.getWorldObj() == null || tile.getWorldObj().isRemote || tile.isInvalid()) return;

        int count = group.getDrawer(slot).getStoredItemCount();
        CountUpdateBatcher.enqueue(tile.getWorldObj(), tile.xCoord, tile.yCoord, tile.zCoord, slot, count);

        tile.getWorldObj().markTileEntityChunkModified(tile.xCoord, tile.yCoord, tile.zCoord, tile);
        if (isRedstone(slot)) {
            tile.getWorldObj().notifyBlocksOfNeighborChange(tile.xCoord, tile.yCoord, tile.zCoord, tile.getBlockType());
            tile.getWorldObj()
                    .notifyBlocksOfNeighborChange(tile.xCoord, tile.yCoord - 1, tile.zCoord, tile.getBlockType());
        }
    }

    @Override
    public void markDirty(int slot) {
        if (tile.getWorldObj() == null || tile.getWorldObj().isRemote) return;

        if (!tile.isInvalid()) {
            CountUpdateBatcher.clear(tile.getWorldObj(), tile.xCoord, tile.yCoord, tile.zCoord, slot);
        }
        tile.getWorldObj().markBlockForUpdate(tile.xCoord, tile.yCoord, tile.zCoord);
        tile.getWorldObj().markTileEntityChunkModified(tile.xCoord, tile.yCoord, tile.zCoord, tile);
    }
}
