package com.jaquadro.minecraft.storagedrawers.network;

import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import org.apache.logging.log4j.Level;

import com.jaquadro.minecraft.storagedrawers.StorageDrawers;
import com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers;

import cpw.mods.fml.common.FMLLog;
import cpw.mods.fml.common.network.ByteBufUtils;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import io.netty.buffer.ByteBuf;

public class CountUpdateBatchMessage implements IMessage {

    /**
     * Maximum number of drawer slot updates per packet. At most 9 bytes per entry (4 bytes packed localXZ/slot/y + up
     * to 5 bytes VarInt count) plus a 10-byte header keeps worst-case payload size (~9.2 KB) well below the 32,767-byte
     * vanilla custom payload limit.
     */
    public static final int MAX_ENTRIES_PER_PACKET = 1024;

    private int chunkX;
    private int chunkZ;
    private int size;
    private int[] packedPosSlots;
    private int[] counts;

    public CountUpdateBatchMessage() {}

    public CountUpdateBatchMessage(int chunkX, int chunkZ, int size, int[] packedPosSlots, int[] counts) {
        if (size < 0 || size > MAX_ENTRIES_PER_PACKET) {
            throw new IllegalArgumentException("Invalid CountUpdateBatchMessage entry count: " + size);
        }
        if (packedPosSlots == null || counts == null) {
            throw new IllegalArgumentException("CountUpdateBatchMessage arrays must not be null");
        }
        if (size > packedPosSlots.length || size > counts.length) {
            throw new IllegalArgumentException(
                    "CountUpdateBatchMessage size " + size
                            + " exceeds array length (packedPosSlots="
                            + packedPosSlots.length
                            + ", counts="
                            + counts.length
                            + ")");
        }
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.size = size;
        this.packedPosSlots = packedPosSlots;
        this.counts = counts;
    }

    public int getChunkX() {
        return chunkX;
    }

    public int getChunkZ() {
        return chunkZ;
    }

    public int getSize() {
        return size;
    }

    public int getX(int index) {
        return (chunkX << 4) + ((packedPosSlots[index] >>> 4) & 0xF);
    }

    public int getY(int index) {
        return (short) ((packedPosSlots[index] >>> 16) & 0xFFFF);
    }

    public int getZ(int index) {
        return (chunkZ << 4) + (packedPosSlots[index] & 0xF);
    }

    public int getSlot(int index) {
        return (byte) ((packedPosSlots[index] >>> 8) & 0xFF);
    }

    public int getCount(int index) {
        return counts[index];
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        chunkX = buf.readInt();
        chunkZ = buf.readInt();
        size = ByteBufUtils.readVarInt(buf, 5);
        if (size < 0 || size > MAX_ENTRIES_PER_PACKET) {
            throw new IllegalArgumentException("Invalid CountUpdateBatchMessage entry count: " + size);
        }

        packedPosSlots = new int[size];
        counts = new int[size];

        for (int i = 0; i < size; i++) {
            packedPosSlots[i] = buf.readInt();
            counts[i] = ByteBufUtils.readVarInt(buf, 5);
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(chunkX);
        buf.writeInt(chunkZ);
        ByteBufUtils.writeVarInt(buf, size, 5);

        for (int i = 0; i < size; i++) {
            buf.writeInt(packedPosSlots[i]);
            ByteBufUtils.writeVarInt(buf, counts[i], 5);
        }
    }

    static int packPosSlot(int x, int y, int z, int slot) {
        int localXZ = ((x & 0xF) << 4) | (z & 0xF);
        return localXZ | ((slot & 0xFF) << 8) | ((y & 0xFFFF) << 16);
    }

    @SideOnly(Side.CLIENT)
    public static class Handler implements IMessageHandler<CountUpdateBatchMessage, IMessage> {

        @Override
        public IMessage onMessage(CountUpdateBatchMessage message, MessageContext ctx) {
            if (ctx.side == Side.CLIENT) {
                World world = Minecraft.getMinecraft().theWorld;
                if (world == null) return null;

                Chunk chunk = world.getChunkFromChunkCoords(message.getChunkX(), message.getChunkZ());
                if (chunk == null || chunk.isEmpty()) return null;

                for (int i = 0; i < message.getSize(); i++) {
                    TileEntity tileEntity = world.getTileEntity(message.getX(i), message.getY(i), message.getZ(i));
                    if (tileEntity instanceof TileEntityDrawers) {
                        ((TileEntityDrawers) tileEntity).clientUpdateCount(message.getSlot(i), message.getCount(i));
                    }
                }
            }

            return null;
        }
    }

    public static class HandlerStub implements IMessageHandler<CountUpdateBatchMessage, IMessage> {

        @Override
        public IMessage onMessage(CountUpdateBatchMessage message, MessageContext ctx) {
            FMLLog.log(StorageDrawers.MOD_ID, Level.WARN, "CountUpdateBatchMessage stub handler called.");
            return null;
        }
    }
}
