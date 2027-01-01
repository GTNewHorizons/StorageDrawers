package com.jaquadro.minecraft.storagedrawers.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCoordIntPair;

import org.junit.jupiter.api.Test;

import com.jaquadro.minecraft.storagedrawers.api.storage.IDrawer;
import com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers;
import com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawersComp;
import com.jaquadro.minecraft.storagedrawers.storage.BaseDrawerData;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

class CountUpdateBatcherTest {

    @Test
    void coalescesRepeatedUpdatesToSameSlotWithinTick() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();

        CountUpdateBatcher.enqueueInto(chunks, 10, 64, 20, 1, 101);
        CountUpdateBatcher.enqueueInto(chunks, 10, 64, 20, 1, 110);
        CountUpdateBatcher.enqueueInto(chunks, 10, 64, 20, 1, 125);

        List<CountUpdateBatchMessage> batches = flushAll(chunks, CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET);
        assertEquals(1, batches.size());
        CountUpdateBatchMessage msg = batches.get(0);
        assertEquals(1, msg.getSize());
        assertEquals(10, msg.getX(0));
        assertEquals(64, msg.getY(0));
        assertEquals(20, msg.getZ(0));
        assertEquals(1, msg.getSlot(0));
        assertEquals(125, msg.getCount(0));
    }

    @Test
    void clearRemovesOnlyTargetedSlot() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();

        CountUpdateBatcher.enqueueInto(chunks, -1, 64, -17, 0, 20);
        CountUpdateBatcher.enqueueInto(chunks, -1, 64, -17, 1, 40);
        CountUpdateBatcher.clearFrom(chunks, -1, 64, -17, 0);

        List<CountUpdateBatchMessage> batches = flushAll(chunks, CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET);
        assertEquals(1, batches.size());
        CountUpdateBatchMessage msg = batches.get(0);
        assertEquals(1, msg.getSize());
        assertEquals(-1, msg.getX(0));
        assertEquals(64, msg.getY(0));
        assertEquals(-17, msg.getZ(0));
        assertEquals(1, msg.getSlot(0));
        assertEquals(40, msg.getCount(0));
    }

    @Test
    void clearTileRemovesAllSlotsForDrawerWithoutAffectingNeighbors() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();

        CountUpdateBatcher.enqueueInto(chunks, 3, 64, 4, 0, 10);
        CountUpdateBatcher.enqueueInto(chunks, 3, 64, 4, 1, 20);
        CountUpdateBatcher.enqueueInto(chunks, 3, 64, 4, 2, 30);
        CountUpdateBatcher.enqueueInto(chunks, 3, 64, 4, 3, 40);
        CountUpdateBatcher.enqueueInto(chunks, 4, 64, 4, 0, 99);

        CountUpdateBatcher.clearTileFrom(chunks, 3, 64, 4, 4);

        List<CountUpdateBatchMessage> batches = flushAll(chunks, CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET);
        assertEquals(1, batches.size());
        CountUpdateBatchMessage msg = batches.get(0);
        assertEquals(1, msg.getSize());
        assertEquals(4, msg.getX(0));
        assertEquals(64, msg.getY(0));
        assertEquals(4, msg.getZ(0));
        assertEquals(0, msg.getSlot(0));
        assertEquals(99, msg.getCount(0));
    }

    @Test
    void splitsLargeChunkUpdatesIntoBoundedBatches() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
        int totalEntries = 2500;
        Map<String, Integer> expected = new HashMap<>();

        for (int i = 0; i < totalEntries; i++) {
            int localX = i & 0xF;
            int localZ = (i >>> 4) & 0xF;
            int y = 10 + (i >>> 8);
            int slot = i & 3;
            int x = -16 + localX;
            int z = 32 + localZ;
            int count = i + 1;
            CountUpdateBatcher.enqueueInto(chunks, x, y, z, slot, count);
            expected.put(x + "," + y + "," + z + ":" + slot, count);
        }

        List<CountUpdateBatchMessage> batches = flushAll(chunks, CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET);
        assertEquals(3, batches.size());
        assertEquals(1024, batches.get(0).getSize());
        assertEquals(1024, batches.get(1).getSize());
        assertEquals(452, batches.get(2).getSize());

        Map<String, Integer> actual = new HashMap<>();
        for (CountUpdateBatchMessage batch : batches) {
            ByteBuf buf = Unpooled.buffer();
            try {
                batch.toBytes(buf);
                assertTrue(buf.readableBytes() < 32767);
                CountUpdateBatchMessage decoded = new CountUpdateBatchMessage();
                decoded.fromBytes(buf);
                for (int i = 0; i < decoded.getSize(); i++) {
                    String key = decoded.getX(
                            i) + "," + decoded.getY(i) + "," + decoded.getZ(i) + ":" + decoded.getSlot(i);
                    actual.put(key, decoded.getCount(i));
                }
            } finally {
                buf.release();
            }
        }

        assertEquals(expected, actual);
    }

    @Test
    void separatesDifferentChunksCorrectly() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();

        CountUpdateBatcher.enqueueInto(chunks, 0, 64, 0, 0, 2);
        CountUpdateBatcher.enqueueInto(chunks, -1, 64, -1, 0, 3);
        CountUpdateBatcher.enqueueInto(chunks, 16, 64, 0, 0, 4);

        assertEquals(3, chunks.size());
        assertTrue(chunks.containsKey(ChunkCoordIntPair.chunkXZ2Int(0, 0)));
        assertTrue(chunks.containsKey(ChunkCoordIntPair.chunkXZ2Int(-1, -1)));
        assertTrue(chunks.containsKey(ChunkCoordIntPair.chunkXZ2Int(1, 0)));
    }

    @Test
    void nullWorldsAreIgnoredSafely() {
        CountUpdateBatcher.clearAll();
        CountUpdateBatcher.enqueue(null, 0, 64, 0, 0, 10);
        CountUpdateBatcher.clear(null, 0, 64, 0, 0);
        CountUpdateBatcher.clearTile(null, 0, 64, 0, 4);
        CountUpdateBatcher.clearWorld(null);
        assertEquals(0, CountUpdateBatcher.pendingWorldCount());
    }

    @Test
    void flushSkipsUnwatchedChunksAndClearsPendingEntries() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
        CountUpdateBatcher.enqueueInto(chunks, 10, 64, 20, 0, 42);

        List<String> watcherBuffer = new ArrayList<>();
        List<CountUpdateBatchMessage> sent = new ArrayList<>();

        CountUpdateBatcher.flushChunks(
                chunks,
                CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET,
                watcherBuffer,
                (chunkX, chunkZ, out) -> {},
                (msg, watchers) -> sent.add(msg));

        assertTrue(sent.isEmpty());
        assertTrue(chunks.isEmpty());
        assertTrue(watcherBuffer.isEmpty());

        // A later tick with a watcher present must not resend cleared entries.
        CountUpdateBatcher.flushChunks(
                chunks,
                CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET,
                watcherBuffer,
                (chunkX, chunkZ, out) -> out.add("alice"),
                (msg, watchers) -> sent.add(msg));

        assertTrue(sent.isEmpty());
    }

    @Test
    void flushDispatchesOnlyToWatchersOfEachChunk() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
        CountUpdateBatcher.enqueueInto(chunks, 5, 64, 7, 0, 11); // chunk (0, 0)
        CountUpdateBatcher.enqueueInto(chunks, -1, 70, -17, 1, 22); // chunk (-1, -2)
        CountUpdateBatcher.enqueueInto(chunks, 32, 64, 0, 2, 33); // chunk (2, 0)

        Map<Long, List<String>> watchersByChunk = new HashMap<>();
        watchersByChunk.put(ChunkCoordIntPair.chunkXZ2Int(0, 0), Arrays.asList("alice", "bob"));
        watchersByChunk.put(ChunkCoordIntPair.chunkXZ2Int(-1, -2), Collections.singletonList("bob"));
        // chunk (2, 0) intentionally unwatched; "charlie" is watching nothing here.

        List<String> watcherBuffer = new ArrayList<>();
        Map<Long, List<String>> recipientsByChunk = new HashMap<>();
        Map<Long, Integer> dispatchesByChunk = new HashMap<>();

        CountUpdateBatcher.flushChunks(
                chunks,
                CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET,
                watcherBuffer,
                (chunkX, chunkZ, out) -> {
                    List<String> watchers = watchersByChunk.get(ChunkCoordIntPair.chunkXZ2Int(chunkX, chunkZ));
                    if (watchers != null) out.addAll(watchers);
                },
                (msg, watchers) -> {
                    long key = ChunkCoordIntPair.chunkXZ2Int(msg.getChunkX(), msg.getChunkZ());
                    recipientsByChunk.put(key, new ArrayList<>(watchers));
                    dispatchesByChunk.merge(key, 1, Integer::sum);
                });

        assertEquals(2, recipientsByChunk.size());
        assertEquals(Arrays.asList("alice", "bob"), recipientsByChunk.get(ChunkCoordIntPair.chunkXZ2Int(0, 0)));
        assertEquals(Collections.singletonList("bob"), recipientsByChunk.get(ChunkCoordIntPair.chunkXZ2Int(-1, -2)));
        assertFalse(recipientsByChunk.containsKey(ChunkCoordIntPair.chunkXZ2Int(2, 0)));
        assertEquals(1, dispatchesByChunk.get(ChunkCoordIntPair.chunkXZ2Int(0, 0)));
        assertEquals(1, dispatchesByChunk.get(ChunkCoordIntPair.chunkXZ2Int(-1, -2)));
        assertTrue(watcherBuffer.isEmpty());
        assertTrue(chunks.isEmpty());
    }

    @Test
    void secondFlushSendsNothingAfterClearingPendingEntries() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
        CountUpdateBatcher.enqueueInto(chunks, 10, 64, 20, 0, 55);

        List<CountUpdateBatchMessage> firstFlush = flushAll(chunks, CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET);
        assertEquals(1, firstFlush.size());
        assertTrue(chunks.isEmpty());

        List<CountUpdateBatchMessage> secondFlush = flushAll(chunks, CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET);
        assertTrue(secondFlush.isEmpty());
    }

    @Test
    void flushClearsPendingEntriesAndWatcherBufferWhenSenderThrows() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
        CountUpdateBatcher.enqueueInto(chunks, 10, 64, 20, 0, 77);

        List<String> watcherBuffer = new ArrayList<>();

        assertThrows(
                IllegalStateException.class,
                () -> CountUpdateBatcher.flushChunks(
                        chunks,
                        CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET,
                        watcherBuffer,
                        (chunkX, chunkZ, out) -> out.add("alice"),
                        (msg, watchers) -> { throw new IllegalStateException("simulated send failure"); }));

        assertTrue(chunks.isEmpty());
        assertTrue(watcherBuffer.isEmpty());
    }

    @Test
    void flushSkipsEmptyChunkMapsWithoutQueryingWatchers() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
        chunks.put(ChunkCoordIntPair.chunkXZ2Int(0, 0), new Int2IntOpenHashMap());

        AtomicBoolean lookupCalled = new AtomicBoolean(false);
        List<CountUpdateBatchMessage> sent = new ArrayList<>();

        CountUpdateBatcher.flushChunks(
                chunks,
                CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET,
                new ArrayList<>(),
                (chunkX, chunkZ, out) -> {
                    lookupCalled.set(true);
                    out.add("alice");
                },
                (msg, watchers) -> sent.add(msg));

        assertFalse(lookupCalled.get());
        assertTrue(sent.isEmpty());
        assertTrue(chunks.isEmpty());
    }

    @Test
    void flushSkipsUnloadedChunksWhenResolverFactoryReturnsNull() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();
        CountUpdateBatcher.enqueueInto(chunks, 1, 64, 2, 0, 50); // chunk (0, 0) unloaded
        CountUpdateBatcher.enqueueInto(chunks, 17, 64, 2, 0, 75); // chunk (1, 0) loaded

        List<CountUpdateBatchMessage> sent = new ArrayList<>();
        CountUpdateBatcher.flushChunks(
                chunks,
                CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET,
                new ArrayList<>(),
                (chunkX, chunkZ, out) -> out.add("alice"),
                (chunkX, chunkZ) -> chunkX == 0 ? null : (packed, queued) -> Integer.toUnsignedLong(queued),
                (msg, watchers) -> sent.add(msg));

        assertEquals(1, sent.size());
        assertEquals(1, sent.get(0).getChunkX());
        assertEquals(75, sent.get(0).getCount(0));
        assertTrue(chunks.isEmpty());
    }

    @Test
    void resolverSkipsRemovedEntriesAndUsesLiveCounts() {
        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = new Long2ObjectOpenHashMap<>();

        CountUpdateBatcher.enqueueInto(chunks, 1, 64, 2, 0, 100); // removed
        CountUpdateBatcher.enqueueInto(chunks, 2, 64, 2, 0, 200); // replaced: live count = 42
        CountUpdateBatcher.enqueueInto(chunks, 3, 64, 2, 1, 300); // removed
        CountUpdateBatcher.enqueueInto(chunks, 4, 64, 2, 0, 400); // live count = 0

        int removedKey1 = CountUpdateBatcher.packEntryKey(1, 64, 2, 0);
        int replacedKey = CountUpdateBatcher.packEntryKey(2, 64, 2, 0);
        int removedKey2 = CountUpdateBatcher.packEntryKey(3, 64, 2, 1);
        int zeroKey = CountUpdateBatcher.packEntryKey(4, 64, 2, 0);

        List<CountUpdateBatchMessage> batches = new ArrayList<>();
        Int2IntOpenHashMap chunkEntries = chunks.get(ChunkCoordIntPair.chunkXZ2Int(0, 0));
        CountUpdateBatcher.buildBatches(0, 0, chunkEntries, 2, (packed, queued) -> {
            if (packed == removedKey1 || packed == removedKey2) return CountUpdateBatcher.EntryResolver.SKIP;
            if (packed == replacedKey) return Integer.toUnsignedLong(42);
            if (packed == zeroKey) return Integer.toUnsignedLong(0);
            return Integer.toUnsignedLong(queued);
        }, batches::add);

        assertEquals(1, batches.size());
        CountUpdateBatchMessage msg = batches.get(0);
        assertEquals(2, msg.getSize());

        Map<Integer, Integer> actual = new HashMap<>();
        for (int i = 0; i < msg.getSize(); i++) {
            actual.put(msg.getX(i), msg.getCount(i));
        }
        assertEquals(42, actual.get(2));
        assertEquals(0, actual.get(4));
    }

    @Test
    void resolverEmitsNoPacketWhenAllEntriesSkipped() {
        Int2IntOpenHashMap entries = new Int2IntOpenHashMap();
        entries.put(CountUpdateBatcher.packEntryKey(1, 64, 2, 0), 50);
        entries.put(CountUpdateBatcher.packEntryKey(2, 64, 2, 1), 60);

        List<CountUpdateBatchMessage> batches = new ArrayList<>();
        CountUpdateBatcher.buildBatches(
                0,
                0,
                entries,
                1024,
                (packed, queued) -> CountUpdateBatcher.EntryResolver.SKIP,
                batches::add);
        assertTrue(batches.isEmpty());
    }

    @Test
    void resolveTileCountValidatesLiveTileAndSlotBounds() {
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(null, 0));
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(new TileEntity(), 0));

        TestTileEntityDrawers standard = new TestTileEntityDrawers(new int[] { 123, 456 });
        assertEquals(123L, CountUpdateBatcher.resolveTileCount(standard, 0));
        assertEquals(456L, CountUpdateBatcher.resolveTileCount(standard, 1));
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(standard, -1));
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(standard, 2));

        standard.invalidate();
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(standard, 0));

        TileEntityDrawersComp comp = new TileEntityDrawersComp();
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("Cap", 16);
        tag.setInteger("Count", 777);
        comp.readFromPortableNBT(tag);
        assertEquals(777L, CountUpdateBatcher.resolveTileCount(comp, 0));
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(comp, 1));
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(comp, -1));

        comp.invalidate();
        assertEquals(CountUpdateBatcher.EntryResolver.SKIP, CountUpdateBatcher.resolveTileCount(comp, 0));
    }

    private static final class TestTileEntityDrawers extends TileEntityDrawers {

        private final int[] slotCounts;

        TestTileEntityDrawers(int[] slotCounts) {
            super(0);
            this.slotCounts = slotCounts;
            initWithDrawerCount(slotCounts.length);
        }

        @Override
        protected IDrawer createDrawer(int slot) {
            return new StubDrawer(slotCounts[slot]);
        }
    }

    private static final class StubDrawer extends BaseDrawerData {

        private int count;

        StubDrawer(int count) {
            this.count = count;
        }

        @Override
        public ItemStack getStoredItemPrototype() {
            return null;
        }

        @Override
        public void setStoredItem(ItemStack itemPrototype, int amount) {}

        @Override
        public IDrawer setStoredItemRedir(ItemStack itemPrototype, int amount) {
            return this;
        }

        @Override
        public int getStoredItemCount() {
            return count;
        }

        @Override
        public void setStoredItemCount(int amount) {
            count = amount;
        }

        @Override
        public int getMaxCapacity() {
            return 0;
        }

        @Override
        public int getMaxCapacity(ItemStack itemPrototype) {
            return 0;
        }

        @Override
        public int getRemainingCapacity() {
            return 0;
        }

        @Override
        public int getStoredItemStackSize() {
            return 0;
        }

        @Override
        public boolean canItemBeStored(ItemStack itemPrototype) {
            return false;
        }

        @Override
        public boolean canItemBeExtracted(ItemStack itemPrototype) {
            return false;
        }

        @Override
        public boolean isEmpty() {
            return count == 0;
        }

        @Override
        public void writeToNBT(NBTTagCompound tag) {}

        @Override
        public void readFromNBT(NBTTagCompound tag) {}
    }

    private static List<CountUpdateBatchMessage> flushAll(Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks,
            int maxPerPacket) {
        List<CountUpdateBatchMessage> out = new ArrayList<>();
        CountUpdateBatcher.flushChunks(
                chunks,
                maxPerPacket,
                new ArrayList<>(),
                (chunkX, chunkZ, watchers) -> watchers.add("watcher"),
                (msg, watchers) -> out.add(msg));
        return out;
    }
}
