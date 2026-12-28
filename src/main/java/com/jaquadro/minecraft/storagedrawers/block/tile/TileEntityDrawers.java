package com.jaquadro.minecraft.storagedrawers.block.tile;

import java.util.EnumSet;
import java.util.UUID;

import javax.annotation.Nullable;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.ISidedInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S35PacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MathHelper;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

import org.apache.logging.log4j.Level;
import org.jetbrains.annotations.NotNull;

import com.gtnewhorizon.gtnhlib.capability.CapabilityProvider;
import com.gtnewhorizon.gtnhlib.capability.item.ItemIO;
import com.gtnewhorizon.gtnhlib.capability.item.ItemSink;
import com.gtnewhorizon.gtnhlib.capability.item.ItemSource;
import com.gtnewhorizon.gtnhlib.item.AbstractInventoryIterator;
import com.gtnewhorizon.gtnhlib.item.ImmutableItemStack;
import com.gtnewhorizon.gtnhlib.item.InventoryIterator;
import com.gtnewhorizon.gtnhlib.item.SimpleItemIO;
import com.gtnewhorizon.gtnhlib.util.ItemUtil;
import com.jaquadro.minecraft.storagedrawers.StorageDrawers;
import com.jaquadro.minecraft.storagedrawers.api.inventory.IDrawerInventory;
import com.jaquadro.minecraft.storagedrawers.api.security.ISecurityProvider;
import com.jaquadro.minecraft.storagedrawers.api.storage.IDrawer;
import com.jaquadro.minecraft.storagedrawers.api.storage.IDrawerGroupInteractive;
import com.jaquadro.minecraft.storagedrawers.api.storage.attribute.IDowngradable;
import com.jaquadro.minecraft.storagedrawers.api.storage.attribute.ILockable;
import com.jaquadro.minecraft.storagedrawers.api.storage.attribute.IProtectable;
import com.jaquadro.minecraft.storagedrawers.api.storage.attribute.ISealable;
import com.jaquadro.minecraft.storagedrawers.api.storage.attribute.LockAttribute;
import com.jaquadro.minecraft.storagedrawers.block.BlockDrawers;
import com.jaquadro.minecraft.storagedrawers.block.BlockDrawersCustom;
import com.jaquadro.minecraft.storagedrawers.block.IExtendedBlockClickHandler;
import com.jaquadro.minecraft.storagedrawers.config.ConfigManager;
import com.jaquadro.minecraft.storagedrawers.core.ModItems;
import com.jaquadro.minecraft.storagedrawers.inventory.ISideManager;
import com.jaquadro.minecraft.storagedrawers.inventory.StorageInventory;
import com.jaquadro.minecraft.storagedrawers.network.CountUpdateMessage;
import com.jaquadro.minecraft.storagedrawers.security.SecurityManager;
import com.jaquadro.minecraft.storagedrawers.storage.IUpgradeProvider;

import cpw.mods.fml.common.FMLLog;
import cpw.mods.fml.common.eventhandler.Event;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import it.unimi.dsi.fastutil.ints.IntIterators;

public abstract class TileEntityDrawers extends BaseTileEntity
        implements IDrawerGroupInteractive, ISidedInventory, IUpgradeProvider, ILockable, ISealable, IProtectable,
        IDowngradable, CapabilityProvider, IExtendedBlockClickHandler {

    protected IDrawer[] drawers;
    protected IDrawerInventory inventory;

    private int direction;
    private int rotation;
    private int drawerCapacity = 1;
    private boolean shrouded = false;
    private boolean quantified = false;
    private boolean taped = false;
    private boolean hideUpgrade = false;
    private boolean downgraded = false;

    private UUID owner;
    private String securityKey;

    private EnumSet<LockAttribute> lockAttributes = null;

    private ItemStack[] upgrades = new ItemStack[5];

    private long lastClickTime;
    private UUID lastClickUUID;

    private String customName;

    private ItemStack materialSide;
    private ItemStack materialFront;
    private ItemStack materialTrim;

    private boolean isFirstTick = true;
    private boolean syncClient = true;
    protected TileEntityController controller = null;
    protected BlockCoord controllerCoord = null;

    @Override
    public void controllerFullUpdate() {

        if (controller != null && !controller.isInvalid()) {
            controller.scheduleFullUpdate();
        }
    }

    @Override
    public BlockCoord getControllerCoord() {
        return controllerCoord;
    }

    @Override
    public void setControllerCoord(int sourceControllerX, int sourceControllerY, int sourceControllerZ) {

        if (controllerCoord == null || controllerCoord.x() != sourceControllerX
                || controllerCoord.y() != sourceControllerY
                || controllerCoord.z() != sourceControllerZ) {
            controllerCoord = new BlockCoord(sourceControllerX, sourceControllerY, sourceControllerZ);
            markDirty();
        }

        if (worldObj == null) return;

        TileEntity te = worldObj.getTileEntity(controllerCoord.x(), controllerCoord.y(), controllerCoord.z());
        if (te instanceof TileEntityController) {
            controller = (TileEntityController) te;
        }
    }

    @Override
    public void clearControllerVariables(int sourceControllerX, int sourceControllerY, int sourceControllerZ,
            boolean nullController) {

        if (controllerCoord == null || controllerCoord.x() != sourceControllerX
                || controllerCoord.y() != sourceControllerY
                || controllerCoord.z() != sourceControllerZ) {
            return;
        }

        for (IDrawer drawer : drawers) {
            drawer.clearTileEntityController();
        }

        if (nullController) {
            controllerCoord = null;
            controller = null;
            markDirty();
        }
    }

    /**
     * For interactions that change controller drawer priority (e.g. void upgrade, locking, sealing) reschedule
     * controller priority update.
     */
    public void controllerSchedulePriorityUpdate() {

        if (controller != null && !controller.isInvalid()) {
            controller.schedulePriorityUpdate();
        }
    }

    /**
     * Toggle/set Sync with client/server
     */
    @Override
    public void toggleSync() {
        syncClient = !syncClient;
        for (IDrawer drawer : drawers) {
            drawer.setSync(syncClient);
        }
        markDirty();
    }

    @Override
    public void setSync(boolean sync) {
        syncClient = sync;
        for (IDrawer drawer : drawers) {
            drawer.setSync(syncClient);
        }
        markDirty();
    }

    public boolean getClientAutoSync() {
        return syncClient;
    }

    protected TileEntityDrawers(int drawerCount) {
        initWithDrawerCount(drawerCount);
    }

    protected abstract IDrawer createDrawer(int slot);

    protected ISideManager getSideManager() {
        return new DefaultSideManager();
    }

    protected void initWithDrawerCount(int drawerCount) {
        drawers = new IDrawer[drawerCount];
        for (int i = 0; i < drawerCount; i++) drawers[i] = createDrawer(i);

        inventory = new StorageInventory(this, getSideManager(), this);

        io = null; // Rebuild ItemIO after drawer slots are recreated.
    }

    public int getDirection() {
        return direction;
    }

    public void setDirection(int direction) {
        this.direction = direction % 6;
    }

    public int getRotation() {
        return rotation;
    }

    public void setRotation(int rotation) {
        this.rotation = ((rotation % 4) + 4) % 4;
    }

    public int getMaxStorageLevel() {
        // Could use iterables and lambdas instead
        int maxLevel = 1;
        for (ItemStack upgrade : upgrades) {
            if (upgrade != null && upgrade.getItem() == ModItems.upgrade)
                maxLevel = Math.max(maxLevel, upgrade.getItemDamage());
        }

        return maxLevel;
    }

    public int getEffectiveStorageLevel() {
        int level = 0;
        for (ItemStack upgrade : upgrades) {
            if (upgrade != null && upgrade.getItem() == ModItems.upgrade) level += upgrade.getItemDamage();
        }

        return Math.max(level, 1);
    }

    public int getEffectiveStorageMultiplier() {
        ConfigManager config = StorageDrawers.config;
        int multiplier = 0;
        for (ItemStack stack : upgrades) {
            if (stack != null && stack.getItem() == ModItems.upgrade)
                multiplier += config.getStorageUpgradeMultiplier(stack.getItemDamage());
        }

        if (multiplier == 0) multiplier = config.getStorageUpgradeMultiplier(1);

        return multiplier;
    }

    public int getEffectiveStatusLevel() {
        int maxLevel = 0;
        for (ItemStack upgrade : upgrades) {
            if (upgrade != null && upgrade.getItem() == ModItems.upgradeStatus) maxLevel = upgrade.getItemDamage();
        }

        return maxLevel;
    }

    public int getUpgradeSlotCount() {
        return 5;
    }

    public ItemStack getUpgrade(int slot) {
        slot = MathHelper.clamp_int(slot, 0, 4);
        return upgrades[slot];
    }

    public boolean addUpgrade(ItemStack upgrade) {
        int slot = getNextUpgradeSlot();
        if (slot == -1) return false;

        setUpgrade(slot, upgrade);
        checkDowngraded();
        return true;
    }

    public void setUpgrade(int slot, ItemStack upgrade) {

        slot = MathHelper.clamp_int(slot, 0, 4);

        if (upgrade != null) {
            upgrade = upgrade.copy();
            upgrade.stackSize = 1;

        }

        controllerSchedulePriorityUpdate();

        upgrades[slot] = upgrade;

        if (worldObj != null) {
            if (!worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord, zCoord, getBlockType());
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord - 1, zCoord, getBlockType());
        }
    }

    public int getNextUpgradeSlot() {
        for (int i = 0; i < upgrades.length; i++) {
            if (upgrades[i] == null) return i;
        }

        return -1;
    }

    public int getDrawerCapacity() {
        return isDowngraded() ? 1 : drawerCapacity;
    }

    public void setDrawerCapacity(int stackCount) {
        drawerCapacity = stackCount;
    }

    @Override
    public boolean isLocked(LockAttribute attr) {
        if (!StorageDrawers.config.cache.enableLockUpgrades || lockAttributes == null) return false;

        return lockAttributes.contains(attr);
    }

    @Override
    public boolean canLock(LockAttribute attr) {
        if (!StorageDrawers.config.cache.enableLockUpgrades) return false;

        return true;
    }

    @Override
    public void setLocked(LockAttribute attr, boolean isLocked) {
        if (!StorageDrawers.config.cache.enableLockUpgrades) return;

        if (isLocked && (lockAttributes == null || !lockAttributes.contains(attr))) {
            if (lockAttributes == null) lockAttributes = EnumSet.of(attr);
            else lockAttributes.add(attr);

            controllerSchedulePriorityUpdate();

            if (worldObj != null && !worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        } else if (!isLocked && lockAttributes != null && lockAttributes.contains(attr)) {

            lockAttributes.remove(attr);
            controllerSchedulePriorityUpdate();

            if (worldObj != null && !worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        }
    }

    public boolean isShrouded() {
        if (!StorageDrawers.config.cache.enableShroudUpgrades) return false;

        return shrouded;
    }

    public void setIsShrouded(boolean shrouded) {
        if (this.shrouded != shrouded) {
            this.shrouded = shrouded;

            if (worldObj != null && !worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        }
    }

    public boolean isQuantified() {
        if (!StorageDrawers.config.cache.enableQuantifyUpgrades) return false;

        return quantified;
    }

    public void setIsQuantified(boolean quantified) {
        if (this.quantified != quantified) {
            this.quantified = quantified;

            if (worldObj != null && !worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        }
    }

    @Override
    public UUID getOwner() {
        if (!StorageDrawers.config.cache.enablePersonalUpgrades) return null;

        return owner;
    }

    @Override
    public boolean setOwner(UUID owner) {
        if (!StorageDrawers.config.cache.enablePersonalUpgrades) return false;

        if ((this.owner != null && !this.owner.equals(owner)) || (owner != null && !owner.equals(this.owner))) {
            this.owner = owner;

            if (worldObj != null && !worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        }

        return true;
    }

    @Override
    public ISecurityProvider getSecurityProvider() {
        return StorageDrawers.securityRegistry.getProvider(securityKey);
    }

    @Override
    public boolean setSecurityProvider(ISecurityProvider provider) {
        if (!StorageDrawers.config.cache.enablePersonalUpgrades) return false;

        String newKey = (provider == null) ? null : provider.getProviderID();
        if ((newKey != null && !newKey.equals(securityKey)) || (securityKey != null && !securityKey.equals(newKey))) {
            securityKey = newKey;

            if (worldObj != null && !worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        }

        return true;
    }

    public boolean shouldHideUpgrades() {
        return hideUpgrade;
    }

    public void setShouldHideUpgrades(boolean hide) {
        hideUpgrade = hide;

        if (worldObj != null && !worldObj.isRemote) {
            markDirty();
            worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
        }
    }

    public boolean isSealed() {
        if (!StorageDrawers.config.cache.enableTape) return false;

        return taped;
    }

    public boolean setIsSealed(boolean state) {
        if (!StorageDrawers.config.cache.enableTape) return false;

        if (this.taped != state) {
            this.taped = state;

            controllerSchedulePriorityUpdate();

            if (worldObj != null && !worldObj.isRemote) {
                markDirty();
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        }

        return true;
    }

    public boolean isDowngraded() {
        return downgraded;
    }

    public boolean canDowngrade() {
        // TODO: Config check
        return true;
    }

    public boolean checkDowngraded() {
        for (ItemStack stack : upgrades) {
            if (stack != null && stack.getItem() == ModItems.upgradeDowngrade) {
                return (downgraded = true);
            }
        }
        return (downgraded = false);
    }

    public void setDowngraded(boolean state) {
        downgraded = state;
    }

    @Override
    public void onBlockClicked(EntityPlayer player, int face, float hitX, float hitY, float hitZ, boolean invertShift,
            boolean isHoldingClick) {
        double reachDistance = ((EntityPlayerMP) player).theItemInWorldManager.getBlockReachDistance() + 1;
        reachDistance *= reachDistance;
        if (getDirection() != face || !(hitX >= 0 && hitX <= 1 && hitY >= 0 && hitY <= 1 && hitZ >= 0 && hitZ <= 1)
                || player.getDistanceSq(xCoord + 0.5, yCoord - 1.0, zCoord + 0.5) > reachDistance
                || !SecurityManager.hasAccess(player.getGameProfile(), this)
                || !worldObj.canMineBlock(player, xCoord, yCoord, zCoord)) {
            return;
        }

        PlayerInteractEvent event = ForgeEventFactory.onPlayerInteract(
                player,
                PlayerInteractEvent.Action.LEFT_CLICK_BLOCK,
                xCoord,
                yCoord,
                zCoord,
                face,
                worldObj);
        if (event.isCanceled() || event.useBlock == Event.Result.DENY) {
            return;
        }

        BlockDrawers block = (BlockDrawers) worldObj.getBlock(xCoord, yCoord, zCoord);
        int slot = block.getDrawerSlot(face, getRotation(), hitX, hitY, hitZ);

        IDrawer drawer = getDrawer(slot);
        if (drawer == null) {
            return;
        }

        int amount = getTakeAmount(player, invertShift, drawer);
        ItemStack item = takeItemsFromSlot(slot, amount, player, isHoldingClick);

        if (!getClientAutoSync()) {
            if (controller != null && !controller.isInvalid()) {
                controller.addClientSyncList(xCoord, yCoord, zCoord);
                controller.syncClient();
            } else {
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }
        }

        traceItem(item);

        if (item == null || item.stackSize <= 0) {
            return;
        }

        handleItemTransfer(player, block, item, face);
    }

    private int getTakeAmount(EntityPlayer player, boolean invertShift, IDrawer drawer) {
        boolean takeAll = player.isSneaking() != invertShift;
        return takeAll ? drawer.getStoredItemStackSize() : 1;
    }

    private void traceItem(ItemStack item) {
        if (!StorageDrawers.config.cache.debugTrace) {
            return;
        }

        FMLLog.log(StorageDrawers.MOD_ID, Level.INFO, item == null ? "  null item" : "  " + item);
    }

    private void handleItemTransfer(EntityPlayer player, BlockDrawers block, ItemStack item, int face) {
        if (!player.inventory.addItemStackToInventory(item)) {
            dropFromFace(block, item, face);
            return;
        }

        playPopSound();
    }

    private void dropFromFace(BlockDrawers block, ItemStack item, int face) {
        ForgeDirection dir = ForgeDirection.getOrientation(face);
        block.dropItemStack(worldObj, xCoord + dir.offsetX, yCoord, zCoord + dir.offsetZ, item);
    }

    private void playPopSound() {
        worldObj.playSoundEffect(
                xCoord + 0.5f,
                yCoord + 0.5f,
                zCoord + 0.5f,
                "random.pop",
                0.2f,
                ((worldObj.rand.nextFloat() - worldObj.rand.nextFloat()) * 0.7f + 1) * 2);
    }

    public boolean isVoid() {
        if (!StorageDrawers.config.cache.enableVoidUpgrades) return false;

        for (ItemStack stack : upgrades) {
            if (stack != null && stack.getItem() == ModItems.upgradeVoid) return true;
        }

        return false;
    }

    public boolean isUnlimited() {
        if (!StorageDrawers.config.cache.enableCreativeUpgrades) return false;

        for (ItemStack stack : upgrades) {
            if (stack != null && stack.getItem() == ModItems.upgradeCreative) return true;
        }

        return false;
    }

    public boolean isVending() {
        if (!StorageDrawers.config.cache.enableCreativeUpgrades) return false;

        for (ItemStack stack : upgrades) {
            if (stack != null && stack.getItem() == ModItems.upgradeCreative && stack.getItemDamage() == 1) return true;
        }

        return false;
    }

    public boolean isRedstone() {
        if (!StorageDrawers.config.cache.enableRedstoneUpgrades) return false;

        for (ItemStack stack : upgrades) {
            if (stack != null && stack.getItem() == ModItems.upgradeRedstone) return true;
        }

        return false;
    }

    public int getRedstoneLevel() {
        int redstoneType = -1;
        for (ItemStack stack : upgrades) {
            if (stack != null && stack.getItem() == ModItems.upgradeRedstone) {
                redstoneType = stack.getItemDamage();
                break;
            }
        }

        switch (redstoneType) {
            case 0:
                return getCombinedRedstoneLevel();
            case 1:
                return getMaxRedstoneLevel();
            case 2:
                return getMinRedstoneLevel();
            default:
                return 0;
        }
    }

    protected int getCombinedRedstoneLevel() {
        int active = 0;
        float fillRatio = 0;

        for (int i = 0; i < getDrawerCount(); i++) {
            if (!isDrawerEnabled(i)) continue;

            IDrawer drawer = getDrawer(i);
            if (drawer.getMaxCapacity() > 0)
                fillRatio += ((float) drawer.getStoredItemCount() / drawer.getMaxCapacity());

            active++;
        }

        if (active == 0) return 0;

        if (fillRatio == active) return 15;

        return (int) Math.ceil((fillRatio / active) * 14);
    }

    protected int getMinRedstoneLevel() {
        float minRatio = 2;

        for (int i = 0; i < getDrawerCount(); i++) {
            if (!isDrawerEnabled(i)) continue;

            IDrawer drawer = getDrawer(i);
            if (drawer.getMaxCapacity() > 0)
                minRatio = Math.min(minRatio, (float) drawer.getStoredItemCount() / drawer.getMaxCapacity());
            else minRatio = 0;
        }

        if (minRatio > 1) return 0;
        if (minRatio == 1) return 15;

        return (int) Math.ceil(minRatio * 14);
    }

    protected int getMaxRedstoneLevel() {
        float maxRatio = 0;

        for (int i = 0; i < getDrawerCount(); i++) {
            if (!isDrawerEnabled(i)) continue;

            IDrawer drawer = getDrawer(i);
            if (drawer.getMaxCapacity() > 0)
                maxRatio = Math.max(maxRatio, (float) drawer.getStoredItemCount() / drawer.getMaxCapacity());
        }

        if (maxRatio == 1) return 15;

        return (int) Math.ceil(maxRatio * 14);
    }

    public boolean isSorting() {
        return false;
    }

    public ItemStack getMaterialSide() {
        return materialSide;
    }

    public ItemStack getMaterialFront() {
        return materialFront;
    }

    public ItemStack getMaterialTrim() {
        return materialTrim;
    }

    public ItemStack getEffectiveMaterialSide() {
        return materialSide;
    }

    public ItemStack getEffectiveMaterialFront() {
        return materialFront != null ? materialFront : materialSide;
    }

    public ItemStack getEffectiveMaterialTrim() {
        return materialTrim != null ? materialTrim : materialSide;
    }

    public void setMaterialSide(ItemStack material) {
        materialSide = material;
    }

    public void setMaterialFront(ItemStack material) {
        materialFront = material;
    }

    public void setMaterialTrim(ItemStack material) {
        materialTrim = material;
    }

    private float takeWhileHoldingInterval = 6;
    private int takeWhileHoldingCountdown = 6;

    /**
     * Returns an ItemStack that will have a maximum size of {@link ItemStack#getMaxStackSize()}
     */
    public ItemStack takeItemsFromSlot(int slot, int count, EntityPlayer player, boolean isHoldingClick) {

        if (slot < 0 || slot >= getDrawerCount()) return null;

        ItemStack stack = getItemsFromSlot(slot, count);
        if (stack == null) return null;

        if (isHoldingClick) {
            if (--takeWhileHoldingCountdown != 0) {
                return null;
            }

            takeWhileHoldingInterval = Math.max(takeWhileHoldingInterval - 0.2F, 1);
            takeWhileHoldingCountdown = (int) takeWhileHoldingInterval;
        } else {
            takeWhileHoldingInterval = 6;
            takeWhileHoldingCountdown = 6;
        }

        IDrawer drawer = drawers[slot];
        drawer.setStoredItemCount(drawer.getStoredItemCount() - stack.stackSize);

        if (isRedstone() && worldObj != null) {
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord, zCoord, getBlockType());
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord - 1, zCoord, getBlockType());
        }

        // TODO: Reset empty drawer in subclasses

        return stack;
    }

    public ItemStack takeItemsFromSlotWithDestroy(int slot, int count) {

        if (slot < 0 || slot >= getDrawerCount()) return null;

        ItemStack stack = getItemsFromSlot(slot, count);
        if (stack == null) return null;

        IDrawer drawer = drawers[slot];
        drawer.setStoredItemCount(drawer.getStoredItemCount() - stack.stackSize);

        if (isRedstone() && worldObj != null) {
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord, zCoord, getBlockType());
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord - 1, zCoord, getBlockType());
        }

        return stack;
    }

    /**
     * Returns an ItemStack that will have a maximum size of {@link ItemStack#getMaxStackSize()}
     */
    protected ItemStack getItemsFromSlot(int slot, int count) {

        if (drawers[slot].isEmpty()) return null;

        ItemStack stack = drawers[slot].getStoredItemCopy();
        stack.stackSize = Math.min(stack.getMaxStackSize(), count);
        stack.stackSize = Math.min(stack.stackSize, drawers[slot].getStoredItemCount());

        return stack;
    }

    public int putItemsIntoSlot(int slot, ItemStack stack, int count) {

        if (slot < 0 || slot >= getDrawerCount()) return 0;

        IDrawer drawer = drawers[slot];
        if (drawer.isEmpty()) drawer.setStoredItem(stack, 0);

        if (!drawer.canItemBeStored(stack)) return 0;

        int countAdded = Math.min(count, stack.stackSize);
        if (!isVoid()) countAdded = Math.min(countAdded, drawer.getRemainingCapacity());

        drawer.setStoredItemCount(drawer.getStoredItemCount() + countAdded);
        stack.stackSize -= countAdded;

        return countAdded;
    }

    public int interactPutCurrentItemIntoSlot(int slot, EntityPlayer player) {
        int count = 0;
        ItemStack playerStack = player.inventory.getCurrentItem();
        if (playerStack != null) count = putItemsIntoSlot(slot, playerStack, playerStack.stackSize);

        if (count > 0) markDirty();

        return count;
    }

    public int interactPutCurrentInventoryIntoSlot(int slot, EntityPlayer player) {
        int count = 0;

        if (!drawers[slot].isEmpty()) {
            for (int i = 0, n = player.inventory.getSizeInventory(); i < n; i++) {
                ItemStack subStack = player.inventory.getStackInSlot(i);
                if (subStack != null) {
                    int subCount = putItemsIntoSlot(slot, subStack, subStack.stackSize);
                    if (subCount > 0 && subStack.stackSize == 0) player.inventory.setInventorySlotContents(i, null);

                    count += subCount;
                }
            }
        }

        if (count > 0) StorageDrawers.proxy.updatePlayerInventory(player);

        markDirty();
        return count;
    }

    public void interactPutItemsIntoSlot(int slot, EntityPlayer player) {

        int count = 0;
        if (worldObj.getTotalWorldTime() - lastClickTime < 10 && player.getPersistentID().equals(lastClickUUID)) {
            count = interactPutCurrentInventoryIntoSlot(slot, player);
        } else count = interactPutCurrentItemIntoSlot(slot, player);

        lastClickTime = worldObj.getTotalWorldTime();
        lastClickUUID = player.getPersistentID();

        IDrawer drawer = getDrawer(slot);

        // Sync with client
        if (drawer != null) {

            if (!getClientAutoSync()) {
                if (controller != null && !controller.isInvalid()) {
                    controller.addClientSyncList(xCoord, yCoord, zCoord);
                    controller.syncClient();
                } else {
                    worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
                }
            } else {
                worldObj.markBlockForUpdate(xCoord, yCoord, zCoord);
            }

        }
    }

    private void readLegacyUpgradeNBT(NBTTagCompound tag) {
        if (tag.hasKey("Lev") && tag.getByte("Lev") > 1)
            addUpgrade(new ItemStack(ModItems.upgrade, 1, tag.getByte("Lev")));
        if (tag.hasKey("Stat")) addUpgrade(new ItemStack(ModItems.upgradeStatus, 1, tag.getByte("Stat")));
        if (tag.hasKey("Void")) addUpgrade(new ItemStack(ModItems.upgradeVoid));
        if (tag.hasKey("Down")) addUpgrade(new ItemStack(ModItems.upgradeDowngrade));
    }

    @Override
    protected void readFromFixedNBT(NBTTagCompound tag) {

        super.readFromFixedNBT(tag);

        setDirection(tag.getByte("Dir"));
        rotation = tag.hasKey("Rot") ? tag.getByte("Rot") : 0;

        taped = false;
        if (tag.hasKey("Tape")) taped = tag.getBoolean("Tape");

        customName = null;
        if (tag.hasKey("CustomName", Constants.NBT.TAG_STRING)) customName = tag.getString("CustomName");

        downgraded = tag.hasKey("Down") && tag.getBoolean("Down");

        syncClient = true;
        if (tag.hasKey("Sync")) syncClient = tag.getBoolean("Sync");

        controllerCoord = null;
        if (tag.hasKey("controllerCoords", Constants.NBT.TAG_COMPOUND)) {
            NBTTagCompound ctag = tag.getCompoundTag("controllerCoords");
            controllerCoord = new BlockCoord(
                    ctag.getInteger("xController"),
                    ctag.getInteger("yController"),
                    ctag.getInteger("zController"));
        }
    }

    @Override
    protected void writeToFixedNBT(NBTTagCompound tag) {

        super.writeToFixedNBT(tag);

        tag.setByte("Dir", (byte) direction);
        if (rotation != 0) tag.setByte("Rot", (byte) rotation);

        tag.setBoolean("Tape", taped);

        if (hasCustomInventoryName()) tag.setString("CustomName", customName);

        if (checkDowngraded()) tag.setBoolean("Down", downgraded);

        tag.setBoolean("Sync", syncClient);
        for (IDrawer drawer : drawers) {
            drawer.setSync(syncClient);
        }

        if (controllerCoord != null) {
            NBTTagCompound ctag = new NBTTagCompound();
            ctag.setInteger("xController", controllerCoord.x());
            ctag.setInteger("yController", controllerCoord.y());
            ctag.setInteger("zController", controllerCoord.z());
            tag.setTag("controllerCoords", ctag);
        }
    }

    @Override
    public void readFromPortableNBT(NBTTagCompound tag) {

        super.readFromPortableNBT(tag);

        upgrades = new ItemStack[upgrades.length];

        drawerCapacity = tag.getInteger("Cap");

        if (!tag.hasKey("Upgrades")) {
            readLegacyUpgradeNBT(tag);
        } else {
            NBTTagList upgradeList = tag.getTagList("Upgrades", Constants.NBT.TAG_COMPOUND);
            for (int i = 0; i < upgradeList.tagCount(); i++) {
                NBTTagCompound upgradeTag = upgradeList.getCompoundTagAt(i);

                int slot = upgradeTag.getByte("Slot");
                setUpgrade(slot, ItemStack.loadItemStackFromNBT(upgradeTag));
            }
        }

        lockAttributes = null;
        if (tag.hasKey("Lock")) lockAttributes = LockAttribute.getEnumSet(tag.getByte("Lock"));

        shrouded = false;
        if (tag.hasKey("Shr")) shrouded = tag.getBoolean("Shr");

        quantified = false;
        if (tag.hasKey("Qua")) quantified = tag.getBoolean("Qua");

        owner = null;
        if (tag.hasKey("Own")) owner = UUID.fromString(tag.getString("Own"));

        securityKey = null;
        if (tag.hasKey("Sec")) securityKey = tag.getString("Sec");

        hideUpgrade = false;
        if (tag.hasKey("HideUp")) hideUpgrade = tag.getBoolean("HideUp");

        NBTTagList slots = tag.getTagList("Slots", Constants.NBT.TAG_COMPOUND);
        drawers = new IDrawer[slots.tagCount()];

        for (int i = 0, n = drawers.length; i < n; i++) {
            NBTTagCompound slot = slots.getCompoundTagAt(i);
            drawers[i] = createDrawer(i);
            drawers[i].readFromNBT(slot);
        }

        inventory = new StorageInventory(this, getSideManager(), this);

        materialSide = null;
        if (tag.hasKey("MatS")) materialSide = ItemStack.loadItemStackFromNBT(tag.getCompoundTag("MatS"));

        materialFront = null;
        if (tag.hasKey("MatF")) materialFront = ItemStack.loadItemStackFromNBT(tag.getCompoundTag("MatF"));

        materialTrim = null;
        if (tag.hasKey("MatT")) materialTrim = ItemStack.loadItemStackFromNBT(tag.getCompoundTag("MatT"));
    }

    @Override
    public void writeToPortableNBT(NBTTagCompound tag) {
        super.writeToPortableNBT(tag);

        tag.setInteger("Cap", drawerCapacity);

        NBTTagList upgradeList = new NBTTagList();
        for (int i = 0; i < upgrades.length; i++) {
            if (upgrades[i] != null) {
                NBTTagCompound upgradeTag = upgrades[i].writeToNBT(new NBTTagCompound());
                upgradeTag.setByte("Slot", (byte) i);

                upgradeList.appendTag(upgradeTag);
            }
        }

        if (upgradeList.tagCount() > 0) tag.setTag("Upgrades", upgradeList);

        if (lockAttributes != null) tag.setByte("Lock", (byte) LockAttribute.getBitfield(lockAttributes));

        if (shrouded) tag.setBoolean("Shr", shrouded);

        if (quantified) tag.setBoolean("Qua", quantified);

        if (owner != null) tag.setString("Own", owner.toString());

        if (securityKey != null) tag.setString("Sec", securityKey);

        if (hideUpgrade) tag.setBoolean("HideUp", hideUpgrade);

        NBTTagList slots = new NBTTagList();
        for (IDrawer drawer : drawers) {
            NBTTagCompound slot = new NBTTagCompound();
            drawer.writeToNBT(slot);
            slots.appendTag(slot);
        }

        tag.setTag("Slots", slots);

        if (materialSide != null) {
            NBTTagCompound itag = new NBTTagCompound();
            materialSide.writeToNBT(itag);
            tag.setTag("MatS", itag);
        }

        if (materialFront != null) {
            NBTTagCompound itag = new NBTTagCompound();
            materialFront.writeToNBT(itag);
            tag.setTag("MatF", itag);
        }

        if (materialTrim != null) {
            NBTTagCompound itag = new NBTTagCompound();
            materialTrim.writeToNBT(itag);
            tag.setTag("MatT", itag);
        }
    }

    @Override
    public void updateEntity() {

        if (isFirstTick && worldObj != null && !worldObj.isRemote && controllerCoord != null) {

            isFirstTick = false;

            TileEntity te = worldObj.getTileEntity(controllerCoord.x(), controllerCoord.y(), controllerCoord.z());

            if (te instanceof TileEntityController) {
                controller = ((TileEntityController) te);
                ((TileEntityController) te).scheduleFullUpdate();
            }
        }
    }

    @Override
    public boolean canUpdate() {
        return false;
    }

    @Override
    public void markDirty() {

        inventory.markDirty();
        if (isRedstone() && worldObj != null) {
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord, zCoord, getBlockType());
            worldObj.notifyBlocksOfNeighborChange(xCoord, yCoord - 1, zCoord, getBlockType());
        }

        super.markDirty();
    }

    @Override
    public boolean markDirtyIfNeeded() {
        if (inventory.syncInventoryIfNeeded()) {
            super.markDirty();
            return true;
        }

        return false;
    }

    public void clientUpdateCount(int slot, int count) {
        IDrawer drawer = getDrawer(slot);
        if (drawer == null) {
            FMLLog.log(
                    StorageDrawers.MOD_ID,
                    Level.ERROR,
                    "Drawer at (" + this.xCoord
                            + ","
                            + this.yCoord
                            + ","
                            + this.zCoord
                            + ") has no slot "
                            + slot
                            + ". Drawers.length is "
                            + drawers.length);
            return;
        }
        if (drawer.getStoredItemCount() != count) {
            drawer.setStoredItemCount(count);

            int statusLevel = getEffectiveStatusLevel();

            if (statusLevel == 0) {
                drawer.setStoredItemCount(count);
            } else if (statusLevel == 1) {
                int capacityBefore = drawer.getRemainingCapacity();
                drawer.setStoredItemCount(count);
                int capacityAfter = drawer.getRemainingCapacity();

                if (capacityBefore != capacityAfter) getWorldObj().func_147479_m(xCoord, yCoord, zCoord); // markBlockForRenderUpdate

            } else if (statusLevel == 2) {
                drawer.setStoredItemCount(count);
                getWorldObj().func_147479_m(xCoord, yCoord, zCoord); // markBlockForRenderUpdate
            } else {
                drawer.setStoredItemCount(count);
            }
        }
    }

    private void syncClientCount(int slot) {
        IMessage message = new CountUpdateMessage(xCoord, yCoord, zCoord, slot, drawers[slot].getStoredItemCount());
        NetworkRegistry.TargetPoint targetPoint = new NetworkRegistry.TargetPoint(
                worldObj.provider.dimensionId,
                xCoord,
                yCoord,
                zCoord,
                500);

        StorageDrawers.network.sendToAllAround(message, targetPoint);
    }

    // TODO: Eventually eliminate these expensive network updates
    @Override
    public Packet getDescriptionPacket() {
        NBTTagCompound tag = new NBTTagCompound();
        writeToNBT(tag);

        return new S35PacketUpdateTileEntity(xCoord, yCoord, zCoord, 5, tag);
    }

    @Override
    public void onDataPacket(NetworkManager net, S35PacketUpdateTileEntity pkt) {
        readFromNBT(pkt.func_148857_g());
        getWorldObj().func_147479_m(xCoord, yCoord, zCoord); // markBlockForRenderUpdate
    }

    @Override
    public int getDrawerCount() {
        return drawers.length;
    }

    @Override
    @Nullable
    public IDrawer getDrawer(int slot) {
        if (slot < 0 || slot >= drawers.length) return null;

        return drawers[slot];
    }

    @Override
    public IDrawerInventory getDrawerInventory() {
        return inventory;
    }

    @Override
    public boolean isDrawerEnabled(int slot) {
        if (isSealed()) return false;

        if (getBlockType() instanceof BlockDrawersCustom && materialSide == null) return false;

        return getDrawer(slot) != null;
    }

    @Override
    public int[] getAccessibleSlotsFromSide(int side) {
        return inventory.getAccessibleSlotsFromSide(side);
    }

    @Override
    public boolean canInsertItem(int slot, ItemStack stack, int side) {
        if (isSealed()) return false;

        if (isLocked(LockAttribute.LOCK_EMPTY) && inventory instanceof StorageInventory) {
            IDrawer drawer = getDrawer(inventory.getDrawerSlot(slot));
            if (drawer != null && drawer.isEmpty()) return false;
        }

        return inventory.canInsertItem(slot, stack, side);
    }

    @Override
    public boolean canExtractItem(int slot, ItemStack stack, int side) {
        if (isSealed()) return false;

        return inventory.canExtractItem(slot, stack, side);
    }

    @Override
    public int getSizeInventory() {
        return inventory.getSizeInventory();
    }

    @Override
    public ItemStack getStackInSlot(int slot) {
        return inventory.getStackInSlot(slot);
    }

    @Override
    public ItemStack decrStackSize(int slot, int count) {
        return inventory.decrStackSize(slot, count);
    }

    @Override
    public ItemStack getStackInSlotOnClosing(int slot) {
        return inventory.getStackInSlotOnClosing(slot);
    }

    @Override
    public void setInventorySlotContents(int slot, ItemStack stack) {
        inventory.setInventorySlotContents(slot, stack);
    }

    public void setInventoryName(String name) {
        customName = name;
    }

    @Override
    public String getInventoryName() {
        return hasCustomInventoryName() ? customName : "storageDrawers.container.drawers";
    }

    @Override
    public boolean hasCustomInventoryName() {
        return customName != null && customName.length() > 0;
    }

    @Override
    public int getInventoryStackLimit() {
        return inventory.getInventoryStackLimit();
    }

    @Override
    public boolean isUseableByPlayer(EntityPlayer player) {
        if (worldObj.getTileEntity(xCoord, yCoord, zCoord) != this) return false;

        return player.getDistanceSq(xCoord + .5, yCoord + .5, zCoord + .5) <= 64;
    }

    @Override
    public void openInventory() {
        inventory.openInventory();
    }

    @Override
    public void closeInventory() {
        inventory.closeInventory();
    }

    @Override
    public boolean isItemValidForSlot(int slot, ItemStack stack) {
        return inventory.isItemValidForSlot(slot, stack);
    }

    private static class DefaultSideManager implements ISideManager {

        private static final int[] accessibleSides = new int[] { 0, 1, 2, 3, 4, 5 };

        @Override
        public int[] getAccessibleSides() {
            return accessibleSides;
        }
    }

    private DrawerItemIO io;

    @Override
    public <T> @Nullable T getCapability(@NotNull Class<T> capability, @NotNull ForgeDirection side) {
        if (capability == ItemSource.class || capability == ItemSink.class || capability == ItemIO.class) {
            if (io == null) io = new DrawerItemIO();

            return capability.cast(io);
        }

        return null;
    }

    private class DrawerItemIO extends SimpleItemIO {

        private final int[] presentSlots = IntIterators.unwrap(IntIterators.fromTo(0, drawers.length));

        @Override
        protected @NotNull InventoryIterator iterator(int[] allowedSlots) {
            return new DrawerInventoryIterator(this.presentSlots, allowedSlots, false);
        }

        @Override
        public @Nullable InventoryIterator simulatedSinkIterator() {
            return new DrawerInventoryIterator(this.presentSlots, allowedSinkSlots, true);
        }

        private class DrawerInventoryIterator extends AbstractInventoryIterator {

            private final boolean simulated;

            public DrawerInventoryIterator(int[] presentSlots, int[] allowedSlots, boolean simulated) {
                super(presentSlots, allowedSlots);
                this.simulated = simulated;
            }

            @Override
            protected ItemStack getStackInSlot(int slot) {
                if (slot < 0 || slot >= drawers.length) return null;

                return drawers[slot].getStoredItemCopy();
            }

            @Override
            public ItemStack extract(int amount, boolean forced) {
                int slot = getCurrentSlot();

                if (slot < 0 || slot >= drawers.length) return null;

                IDrawer drawer = drawers[slot];

                ItemStack stored = drawer.getStoredItemCopy();

                if (stored == null) return null;

                int toExtract = Math.min(stored.stackSize, amount);

                stored.stackSize = toExtract;
                if (!simulated) {
                    drawer.setStoredItemCount(drawer.getStoredItemCount() - toExtract);
                }

                return stored;
            }

            @Override
            public int insert(ImmutableItemStack stack, boolean forced) {
                int slot = getCurrentSlot();

                if (slot < 0 || slot >= drawers.length) return stack.getStackSize();

                IDrawer drawer = drawers[slot];

                if (drawer.isVendingUnlimited()
                        && ItemUtil.areStacksEqual(stack.toStackFast(), drawer.getStoredItemPrototype()))
                    return 0;

                ItemStack insertExample = stack.toStackFast();

                if (!drawer.canItemBeStored(insertExample)) return stack.getStackSize();

                int capacity = forced ? Integer.MAX_VALUE : drawer.getMaxCapacity(insertExample);
                int remaining = capacity - drawer.getStoredItemCount();
                int toInsert = Math.min(remaining, stack.getStackSize());

                if (isVoid()) {
                    if (!simulated) {
                        if (drawer.getStoredItemPrototype() == null) {
                            drawer.setStoredItemRedir(stack.toStack(1), toInsert);
                        } else {
                            drawer.setStoredItemCount(drawer.getStoredItemCount() + toInsert);
                        }
                    }
                    return 0;
                }

                if (!simulated) {
                    if (drawer.getStoredItemPrototype() == null) {
                        drawer.setStoredItemRedir(stack.toStack(1), toInsert);
                    } else {
                        drawer.setStoredItemCount(drawer.getStoredItemCount() + toInsert);
                    }
                }

                return stack.getStackSize() - toInsert;
            }
        }
    }
}
