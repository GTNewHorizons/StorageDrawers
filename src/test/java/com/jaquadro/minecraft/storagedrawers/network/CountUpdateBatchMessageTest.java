package com.jaquadro.minecraft.storagedrawers.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import cpw.mods.fml.common.network.ByteBufUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

class CountUpdateBatchMessageTest {

    @Test
    void roundTripsPositiveNegativeAndExtendedCoordinates() {
        int chunkX = -2;
        int chunkZ = 3;
        int[] xs = { -32, -17, -25, -31 };
        int[] ys = { -10, 0, 255, 1000 };
        int[] zs = { 48, 63, 49, 62 };
        int[] slots = { 0, 1, 2, 3 };
        int[] counts = { 0, 127, 16384, Integer.MAX_VALUE };

        int[] packedPosSlots = new int[xs.length];
        for (int i = 0; i < xs.length; i++) {
            packedPosSlots[i] = CountUpdateBatchMessage.packPosSlot(xs[i], ys[i], zs[i], slots[i]);
        }

        CountUpdateBatchMessage original = new CountUpdateBatchMessage(
                chunkX,
                chunkZ,
                xs.length,
                packedPosSlots,
                counts);

        ByteBuf buf = Unpooled.buffer();
        try {
            original.toBytes(buf);

            CountUpdateBatchMessage decoded = new CountUpdateBatchMessage();
            decoded.fromBytes(buf);

            assertEquals(0, buf.readableBytes());
            assertEquals(chunkX, decoded.getChunkX());
            assertEquals(chunkZ, decoded.getChunkZ());
            assertEquals(xs.length, decoded.getSize());

            for (int i = 0; i < xs.length; i++) {
                assertEquals(xs[i], decoded.getX(i));
                assertEquals(ys[i], decoded.getY(i));
                assertEquals(zs[i], decoded.getZ(i));
                assertEquals(slots[i], decoded.getSlot(i));
                assertEquals(counts[i], decoded.getCount(i));
            }
        } finally {
            buf.release();
        }
    }

    @Test
    void roundTripsEmptyBatch() {
        CountUpdateBatchMessage original = new CountUpdateBatchMessage(4, -5, 0, new int[0], new int[0]);
        ByteBuf buf = Unpooled.buffer();
        try {
            original.toBytes(buf);

            CountUpdateBatchMessage decoded = new CountUpdateBatchMessage();
            decoded.fromBytes(buf);

            assertEquals(0, buf.readableBytes());
            assertEquals(4, decoded.getChunkX());
            assertEquals(-5, decoded.getChunkZ());
            assertEquals(0, decoded.getSize());
        } finally {
            buf.release();
        }
    }

    @Test
    void maxSizeBatchStaysWellBelowCustomPayloadLimit() {
        int n = CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET;
        int[] packedPosSlots = new int[n];
        int[] counts = new int[n];
        for (int i = 0; i < n; i++) {
            packedPosSlots[i] = CountUpdateBatchMessage.packPosSlot(i & 0xF, i & 0xFF, (i >>> 4) & 0xF, i & 3);
            counts[i] = Integer.MAX_VALUE;
        }

        CountUpdateBatchMessage msg = new CountUpdateBatchMessage(10, -10, n, packedPosSlots, counts);
        ByteBuf buf = Unpooled.buffer();
        try {
            msg.toBytes(buf);
            // S3FPacketCustomPayload max length is Short.MAX_VALUE (32767)
            assertTrue(buf.readableBytes() < 16384, "Payload too large: " + buf.readableBytes());

            CountUpdateBatchMessage decoded = new CountUpdateBatchMessage();
            decoded.fromBytes(buf);
            assertEquals(n, decoded.getSize());
            assertEquals(Integer.MAX_VALUE, decoded.getCount(n - 1));
        } finally {
            buf.release();
        }
    }

    @Test
    void constructorRejectsInvalidSizeAndArrays() {
        int overMax = CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET + 1;
        assertThrows(
                IllegalArgumentException.class,
                () -> new CountUpdateBatchMessage(0, 0, -1, new int[1], new int[1]));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CountUpdateBatchMessage(0, 0, overMax, new int[overMax], new int[overMax]));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CountUpdateBatchMessage(0, 0, 2, new int[1], new int[2]));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CountUpdateBatchMessage(0, 0, 2, new int[2], new int[1]));
        assertThrows(IllegalArgumentException.class, () -> new CountUpdateBatchMessage(0, 0, 0, null, new int[0]));
        assertThrows(IllegalArgumentException.class, () -> new CountUpdateBatchMessage(0, 0, 0, new int[0], null));
    }

    @Test
    void rejectsOversizedAndNegativeEntryCounts() {
        ByteBuf oversized = Unpooled.buffer();
        try {
            oversized.writeInt(0);
            oversized.writeInt(0);
            ByteBufUtils.writeVarInt(oversized, CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET + 1, 5);

            CountUpdateBatchMessage decoded = new CountUpdateBatchMessage();
            assertThrows(IllegalArgumentException.class, () -> decoded.fromBytes(oversized));
        } finally {
            oversized.release();
        }

        ByteBuf negative = Unpooled.buffer();
        try {
            negative.writeInt(0);
            negative.writeInt(0);
            ByteBufUtils.writeVarInt(negative, -1, 5);

            CountUpdateBatchMessage decoded = new CountUpdateBatchMessage();
            assertThrows(IllegalArgumentException.class, () -> decoded.fromBytes(negative));
        } finally {
            negative.release();
        }
    }

    @Test
    void rejectsOverlongVarInt() {
        ByteBuf malformed = Unpooled.buffer();
        try {
            malformed.writeInt(0);
            malformed.writeInt(0);
            for (int i = 0; i < 6; i++) {
                malformed.writeByte(0x80);
            }
            CountUpdateBatchMessage decoded = new CountUpdateBatchMessage();
            assertThrows(RuntimeException.class, () -> decoded.fromBytes(malformed));
        } finally {
            malformed.release();
        }
    }
}
