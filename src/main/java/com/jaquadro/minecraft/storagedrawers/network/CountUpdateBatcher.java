package com.jaquadro.minecraft.storagedrawers.network;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.Packet;
import net.minecraft.server.management.PlayerManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.event.world.WorldEvent;

import com.jaquadro.minecraft.storagedrawers.StorageDrawers;
import com.jaquadro.minecraft.storagedrawers.api.storage.IDrawer;
import com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers;
import com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawersComp;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntMaps;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Coalesces drawer count changes per (world, chunk, block position, slot) and flushes them at the end of each server
 * tick as bounded {@link CountUpdateBatchMessage} packets sent only to players actively watching each chunk.
 */
public final class CountUpdateBatcher {

    public static final CountUpdateBatcher INSTANCE = new CountUpdateBatcher();

    private static final int RETAINED_CHUNK_MAP_CAPACITY = 64;

    private static final Map<WorldServer, Long2ObjectOpenHashMap<Int2IntOpenHashMap>> pendingByWorld = new IdentityHashMap<>();
    private static final List<EntityPlayerMP> watcherScratch = new ArrayList<>();

    private CountUpdateBatcher() {}

    /**
     * Records a pending count update for the given drawer slot, skipping immediately if no players are watching the
     * chunk.
     */
    public static void enqueue(World world, int x, int y, int z, int slot, int newCount) {
        if (!(world instanceof WorldServer) || world.isRemote) return;
        WorldServer worldServer = (WorldServer) world;
        if (worldServer.playerEntities.isEmpty()) return;

        PlayerManager playerManager = worldServer.getPlayerManager();
        if (playerManager == null || !hasChunkWatchers(playerManager, x >> 4, z >> 4)) return;

        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = pendingByWorld.get(worldServer);
        if (chunks == null) {
            chunks = new Long2ObjectOpenHashMap<>();
            pendingByWorld.put(worldServer, chunks);
        }

        enqueueInto(chunks, x, y, z, slot, newCount);
    }

    /**
     * Clears a pending count update for a single slot when a full tile-entity sync supersedes it.
     */
    public static void clear(World world, int x, int y, int z, int slot) {
        if (!(world instanceof WorldServer) || world.isRemote) return;

        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = pendingByWorld.get(world);
        if (chunks == null || chunks.isEmpty()) return;

        clearFrom(chunks, x, y, z, slot);
    }

    /**
     * Clears all pending count updates for a drawer tile entity (e.g. on {@code invalidate()}).
     */
    public static void clearTile(World world, int x, int y, int z, int slotCount) {
        if (!(world instanceof WorldServer) || world.isRemote) return;

        Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = pendingByWorld.get(world);
        if (chunks == null || chunks.isEmpty()) return;

        clearTileFrom(chunks, x, y, z, slotCount);
    }

    public static void clearWorld(World world) {
        if (!(world instanceof WorldServer) || world.isRemote) return;
        pendingByWorld.remove(world);
    }

    public static void clearAll() {
        pendingByWorld.clear();
        watcherScratch.clear();
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.side != Side.SERVER || event.phase != TickEvent.Phase.END) return;

        flushAll();
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        clearWorld(event.world);
    }

    public static void flushAll() {
        for (Map.Entry<WorldServer, Long2ObjectOpenHashMap<Int2IntOpenHashMap>> worldEntry : pendingByWorld
                .entrySet()) {
            Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks = worldEntry.getValue();
            if (!chunks.isEmpty()) {
                flush(worldEntry.getKey(), chunks);
            }
        }
    }

    @FunctionalInterface
    interface ChunkWatcherLookup<P> {

        /**
         * Appends every player actively watching {@code (chunkX, chunkZ)} to {@code outWatchers}.
         */
        void collectWatchers(int chunkX, int chunkZ, List<P> outWatchers);
    }

    @FunctionalInterface
    interface BatchSender<P> {

        /**
         * Dispatches a single {@link CountUpdateBatchMessage} to all players in {@code watchers}. Implementations must
         * not retain {@code watchers}, as the buffer is cleared and reused across chunks.
         */
        void send(CountUpdateBatchMessage message, List<P> watchers);
    }

    @FunctionalInterface
    interface ChunkResolverFactory {

        /**
         * Returns a per-chunk {@link EntryResolver} for {@code (chunkX, chunkZ)}, or {@code null} to skip the chunk
         * (e.g. if it is no longer loaded).
         */
        EntryResolver forChunk(int chunkX, int chunkZ);
    }

    @FunctionalInterface
    interface EntryResolver {

        long SKIP = -1L;

        /**
         * Validates a queued entry at flush time and returns the authoritative count as an unsigned long, or
         * {@link #SKIP} if the entry is no longer backed by a live drawer slot.
         */
        long resolve(int packedPosSlot, int queuedCount);
    }

    private static void flush(WorldServer world, Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks) {
        if (world.playerEntities.isEmpty()) {
            clearAndTrim(chunks);
            return;
        }

        PlayerManager playerManager = world.getPlayerManager();
        if (playerManager == null) {
            clearAndTrim(chunks);
            return;
        }

        flushChunks(
                chunks,
                CountUpdateBatchMessage.MAX_ENTRIES_PER_PACKET,
                watcherScratch,
                (chunkX, chunkZ,
                        outWatchers) -> collectChunkWatchers(world, playerManager, chunkX, chunkZ, outWatchers),
                (chunkX, chunkZ) -> createChunkEntryResolver(world, chunkX, chunkZ),
                CountUpdateBatcher::sendBatch);
    }

    private static EntryResolver createChunkEntryResolver(WorldServer world, int chunkX, int chunkZ) {
        if (!world.getChunkProvider().chunkExists(chunkX, chunkZ)) return null;
        Chunk chunk = world.getChunkFromChunkCoords(chunkX, chunkZ);
        if (chunk == null || chunk.isEmpty()) return null;
        return (packedPosSlot, queuedCount) -> resolveLiveCount(chunk, packedPosSlot);
    }

    static long resolveLiveCount(Chunk chunk, int packedPosSlot) {
        int localX = (packedPosSlot >>> 4) & 0xF;
        int localZ = packedPosSlot & 0xF;
        int slot = (byte) ((packedPosSlot >>> 8) & 0xFF);
        int y = (short) ((packedPosSlot >>> 16) & 0xFFFF);

        return resolveTileCount(chunk.getTileEntityUnsafe(localX, y, localZ), slot);
    }

    static long resolveTileCount(TileEntity tileEntity, int slot) {
        if (!(tileEntity instanceof TileEntityDrawers) || tileEntity.isInvalid()) return EntryResolver.SKIP;

        if (tileEntity instanceof TileEntityDrawersComp) {
            if (slot != 0) return EntryResolver.SKIP;
            return Integer.toUnsignedLong(((TileEntityDrawersComp) tileEntity).getPooledCount());
        }

        IDrawer drawer = ((TileEntityDrawers) tileEntity).getDrawer(slot);
        if (drawer == null) return EntryResolver.SKIP;

        return Integer.toUnsignedLong(drawer.getStoredItemCount());
    }

    /**
     * Returns whether any player is registered as watching the given chunk (chunk coordinates, not block coordinates).
     * This includes players whose copy of the chunk is still queued to be sent, unlike
     * {@link PlayerManager#isPlayerWatchingChunk}.
     */
    private static boolean hasChunkWatchers(PlayerManager playerManager, int chunkX, int chunkZ) {
        return playerManager.func_152621_a(chunkX, chunkZ);
    }

    private static void collectChunkWatchers(WorldServer world, PlayerManager playerManager, int chunkX, int chunkZ,
            List<EntityPlayerMP> outWatchers) {
        if (!hasChunkWatchers(playerManager, chunkX, chunkZ)) return;

        List players = world.playerEntities;
        for (int i = 0, n = players.size(); i < n; i++) {
            Object obj = players.get(i);
            if (obj instanceof EntityPlayerMP) {
                EntityPlayerMP player = (EntityPlayerMP) obj;
                if (playerManager.isPlayerWatchingChunk(player, chunkX, chunkZ)) {
                    outWatchers.add(player);
                }
            }
        }
    }

    private static void sendBatch(CountUpdateBatchMessage message, List<EntityPlayerMP> watchers) {
        Packet packet = StorageDrawers.network.getPacketFrom(message);
        for (int i = 0, n = watchers.size(); i < n; i++) {
            watchers.get(i).playerNetServerHandler.sendPacket(packet);
        }
    }

    private static void clearAndTrim(Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks) {
        chunks.clear();
        chunks.trim(RETAINED_CHUNK_MAP_CAPACITY);
    }

    static <P> void flushChunks(Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks, int maxEntriesPerPacket,
            List<P> watcherBuffer, ChunkWatcherLookup<P> watcherLookup, BatchSender<P> batchSender) {
        flushChunks(chunks, maxEntriesPerPacket, watcherBuffer, watcherLookup, null, batchSender);
    }

    static <P> void flushChunks(Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks, int maxEntriesPerPacket,
            List<P> watcherBuffer, ChunkWatcherLookup<P> watcherLookup, ChunkResolverFactory resolverFactory,
            BatchSender<P> batchSender) {
        try {
            for (Long2ObjectMap.Entry<Int2IntOpenHashMap> chunkEntry : Long2ObjectMaps.fastIterable(chunks)) {
                Int2IntOpenHashMap entries = chunkEntry.getValue();
                if (entries.isEmpty()) continue;

                long chunkKey = chunkEntry.getLongKey();
                int chunkX = unpackChunkX(chunkKey);
                int chunkZ = unpackChunkZ(chunkKey);

                watcherBuffer.clear();
                watcherLookup.collectWatchers(chunkX, chunkZ, watcherBuffer);
                if (watcherBuffer.isEmpty()) continue;

                EntryResolver entryResolver = null;
                if (resolverFactory != null) {
                    entryResolver = resolverFactory.forChunk(chunkX, chunkZ);
                    if (entryResolver == null) continue;
                }

                buildBatches(
                        chunkX,
                        chunkZ,
                        entries,
                        maxEntriesPerPacket,
                        entryResolver,
                        message -> batchSender.send(message, watcherBuffer));
            }
        } finally {
            watcherBuffer.clear();
            clearAndTrim(chunks);
        }
    }

    static int pendingWorldCount() {
        return pendingByWorld.size();
    }

    static void enqueueInto(Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks, int x, int y, int z, int slot,
            int newCount) {
        long chunkKey = ChunkCoordIntPair.chunkXZ2Int(x >> 4, z >> 4);
        Int2IntOpenHashMap entries = chunks.get(chunkKey);
        if (entries == null) {
            entries = new Int2IntOpenHashMap();
            chunks.put(chunkKey, entries);
        }

        entries.put(packEntryKey(x, y, z, slot), newCount);
    }

    static void clearFrom(Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks, int x, int y, int z, int slot) {
        long chunkKey = ChunkCoordIntPair.chunkXZ2Int(x >> 4, z >> 4);
        Int2IntOpenHashMap entries = chunks.get(chunkKey);
        if (entries == null) return;

        entries.remove(packEntryKey(x, y, z, slot));
        if (entries.isEmpty()) chunks.remove(chunkKey);
    }

    static void clearTileFrom(Long2ObjectOpenHashMap<Int2IntOpenHashMap> chunks, int x, int y, int z, int slotCount) {
        long chunkKey = ChunkCoordIntPair.chunkXZ2Int(x >> 4, z >> 4);
        Int2IntOpenHashMap entries = chunks.get(chunkKey);
        if (entries == null) return;

        for (int slot = 0; slot < slotCount; slot++) {
            entries.remove(packEntryKey(x, y, z, slot));
        }
        if (entries.isEmpty()) chunks.remove(chunkKey);
    }

    static void buildBatches(int chunkX, int chunkZ, Int2IntOpenHashMap entries, int maxEntriesPerPacket,
            Consumer<CountUpdateBatchMessage> consumer) {
        buildBatches(chunkX, chunkZ, entries, maxEntriesPerPacket, null, consumer);
    }

    static void buildBatches(int chunkX, int chunkZ, Int2IntOpenHashMap entries, int maxEntriesPerPacket,
            EntryResolver resolver, Consumer<CountUpdateBatchMessage> consumer) {
        int remaining = entries.size();
        if (remaining == 0) return;

        int batchCap = Math.min(remaining, maxEntriesPerPacket);
        int[] packedPosSlots = new int[batchCap];
        int[] counts = new int[batchCap];
        int idx = 0;

        for (Int2IntMap.Entry entry : Int2IntMaps.fastIterable(entries)) {
            remaining--;

            int packedPosSlot = entry.getIntKey();
            int count = entry.getIntValue();
            if (resolver != null) {
                long resolved = resolver.resolve(packedPosSlot, count);
                if (resolved == EntryResolver.SKIP) continue;
                count = (int) resolved;
            }

            packedPosSlots[idx] = packedPosSlot;
            counts[idx] = count;
            idx++;

            if (idx == batchCap) {
                consumer.accept(new CountUpdateBatchMessage(chunkX, chunkZ, idx, packedPosSlots, counts));
                idx = 0;
                if (remaining > 0) {
                    batchCap = Math.min(remaining, maxEntriesPerPacket);
                    packedPosSlots = new int[batchCap];
                    counts = new int[batchCap];
                }
            }
        }

        if (idx > 0) {
            consumer.accept(new CountUpdateBatchMessage(chunkX, chunkZ, idx, packedPosSlots, counts));
        }
    }

    static int packEntryKey(int x, int y, int z, int slot) {
        return CountUpdateBatchMessage.packPosSlot(x, y, z, slot);
    }

    static int unpackChunkX(long chunkKey) {
        return (int) chunkKey;
    }

    static int unpackChunkZ(long chunkKey) {
        return (int) (chunkKey >>> 32);
    }
}
