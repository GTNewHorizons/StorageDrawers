package com.jaquadro.minecraft.storagedrawers.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.util.ForgeDirection;

import org.junit.jupiter.api.Test;

import com.gtnewhorizon.gtnhlib.capability.item.ItemIO;
import com.gtnewhorizon.gtnhlib.item.ImmutableItemStack;
import com.gtnewhorizon.gtnhlib.item.InventoryIterator;
import com.jaquadro.minecraft.storagedrawers.api.storage.IDrawer;
import com.jaquadro.minecraft.storagedrawers.api.storage.attribute.LockAttribute;
import com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers;

class DrawerDataChangeGatingTest {

    private static class TestItem extends Item {

        TestItem() {
            setMaxStackSize(64);
        }
    }

    private static class TestDrawerData extends DrawerData {

        TestDrawerData(IStorageProvider provider, int slot) {
            super(provider, slot);
        }

        @Override
        protected void refreshOreDictMatches() {}
    }

    private static class RecordingStorageProvider implements IStorageProvider {

        int stackCapacity = 4;
        boolean locked;
        boolean voidUpgrade;
        boolean unlimitedStorage;
        int amountDirtyCalls;
        int dirtyCalls;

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
            return stackCapacity;
        }

        @Override
        public boolean isLocked(int slot, LockAttribute attr) {
            return locked;
        }

        @Override
        public boolean isVoid(int slot) {
            return voidUpgrade;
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
            return unlimitedStorage;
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
            amountDirtyCalls++;
        }

        @Override
        public void markDirty(int slot) {
            dirtyCalls++;
        }
    }

    private static class TestImmutableItemStack implements ImmutableItemStack {

        private final ItemStack stack;

        TestImmutableItemStack(ItemStack stack) {
            this.stack = stack;
        }

        @Override
        public Item getItem() {
            return stack.getItem();
        }

        @Override
        public int getItemMeta() {
            return stack.getItemDamage();
        }

        @Override
        public int getStackSize() {
            return stack.stackSize;
        }

        @Override
        public NBTTagCompound getTag() {
            return stack.getTagCompound();
        }

        @Override
        public ItemStack toStackFast() {
            return stack;
        }
    }

    private static class TestTileEntityDrawers extends TileEntityDrawers {

        private RecordingStorageProvider provider;

        TestTileEntityDrawers(RecordingStorageProvider provider) {
            super(0);
            this.provider = provider;
            initWithDrawerCount(1);
        }

        @Override
        protected IDrawer createDrawer(int slot) {
            return new TestDrawerData(provider, slot);
        }

        @Override
        public boolean isVoid() {
            return provider != null && provider.voidUpgrade;
        }

        @Override
        public boolean isUnlimited() {
            return provider != null && provider.unlimitedStorage;
        }
    }

    @Test
    void fullVoidDrawerDoesNotMarkAmountDirtyWhenCountUnchanged() {
        RecordingStorageProvider provider = new RecordingStorageProvider();
        provider.voidUpgrade = true;
        DrawerData drawer = new TestDrawerData(provider, 0);
        ItemStack stack = new ItemStack(new TestItem(), 1);

        int maxCap = 64 * provider.stackCapacity;
        drawer.setStoredItem(stack, maxCap);
        provider.amountDirtyCalls = 0;
        provider.dirtyCalls = 0;

        // Inserting more items into a full void drawer clamps to maxCap and must not trigger sync
        drawer.setStoredItemCount(maxCap + 64);
        drawer.setStoredItemCount(maxCap + 1);
        drawer.setStoredItemCount(maxCap);

        assertEquals(maxCap, drawer.getStoredItemCount());
        assertEquals(0, provider.amountDirtyCalls);
        assertEquals(0, provider.dirtyCalls);
    }

    @Test
    void changingCountMarksAmountDirty() {
        RecordingStorageProvider provider = new RecordingStorageProvider();
        DrawerData drawer = new TestDrawerData(provider, 0);
        ItemStack stack = new ItemStack(new TestItem(), 1);

        drawer.setStoredItem(stack, 10);
        provider.amountDirtyCalls = 0;

        drawer.setStoredItemCount(25);
        assertEquals(25, drawer.getStoredItemCount());
        assertEquals(1, provider.amountDirtyCalls);

        // Same count again should be a no-op
        drawer.setStoredItemCount(25);
        assertEquals(1, provider.amountDirtyCalls);
    }

    @Test
    void emptyingUnlockedDrawerResetsAndMarksDirty() {
        RecordingStorageProvider provider = new RecordingStorageProvider();
        DrawerData drawer = new TestDrawerData(provider, 0);
        ItemStack stack = new ItemStack(new TestItem(), 1);

        drawer.setStoredItem(stack, 5);
        provider.amountDirtyCalls = 0;
        provider.dirtyCalls = 0;

        drawer.setStoredItemCount(0);
        assertTrue(drawer.isEmpty());
        assertEquals(0, provider.amountDirtyCalls);
        assertEquals(1, provider.dirtyCalls);
    }

    @Test
    void writingZeroToAlreadyEmptyLockedDrawerIsNoOp() {
        RecordingStorageProvider provider = new RecordingStorageProvider();
        provider.locked = true;
        DrawerData drawer = new TestDrawerData(provider, 0);
        ItemStack stack = new ItemStack(new TestItem(), 1);

        drawer.setStoredItem(stack, 0);
        provider.amountDirtyCalls = 0;
        provider.dirtyCalls = 0;

        drawer.setStoredItemCount(0);
        assertFalse(drawer.isEmpty());
        assertEquals(0, provider.amountDirtyCalls);
        assertEquals(0, provider.dirtyCalls);
    }

    @Test
    void zeroItemPutIntoUnlockedEmptyDrawerStillResets() {
        RecordingStorageProvider provider = new RecordingStorageProvider();
        DrawerData drawer = new TestDrawerData(provider, 0);
        ItemStack stack = new ItemStack(new TestItem(), 1);

        // Mirrors TileEntityDrawers.putItemsIntoSlot when countAdded == 0
        drawer.setStoredItem(stack, 0);
        provider.dirtyCalls = 0;
        drawer.setStoredItemCount(0);

        assertTrue(drawer.isEmpty());
        assertEquals(1, provider.dirtyCalls);
    }

    @Test
    void drawerItemIOInsertSkipsNoOpWritesOnFullDrawers() {
        RecordingStorageProvider provider = new RecordingStorageProvider();
        provider.stackCapacity = 2;
        TestTileEntityDrawers tile = new TestTileEntityDrawers(provider);
        TestItem item = new TestItem();

        int maxCap = 64 * provider.stackCapacity;
        tile.getDrawer(0).setStoredItem(new ItemStack(item, 1), maxCap);
        provider.amountDirtyCalls = 0;
        provider.dirtyCalls = 0;

        ItemIO io = tile.getCapability(ItemIO.class, ForgeDirection.NORTH);
        assertNotNull(io);
        InventoryIterator iter = io.sinkIterator();
        assertNotNull(iter);
        assertNotNull(iter.next());

        // Full non-void drawer: rejects all items without calling markAmountDirty
        int rejected = iter.insert(new TestImmutableItemStack(new ItemStack(item, 32)), false);
        assertEquals(32, rejected);
        assertEquals(maxCap, tile.getDrawer(0).getStoredItemCount());
        assertEquals(0, provider.amountDirtyCalls);

        // Full void drawer: consumes all items without calling markAmountDirty
        provider.voidUpgrade = true;
        int voidedRem = iter.insert(new TestImmutableItemStack(new ItemStack(item, 32)), false);
        assertEquals(0, voidedRem);
        assertEquals(maxCap, tile.getDrawer(0).getStoredItemCount());
        assertEquals(0, provider.amountDirtyCalls);
    }
}
