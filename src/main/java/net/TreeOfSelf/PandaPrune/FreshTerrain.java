package net.TreeOfSelf.PandaPrune;

import net.TreeOfSelf.PandaPrune.mixin.blend.BlendingDataAccessor;
import net.TreeOfSelf.PandaPrune.mixin.blend.ChunkGeneratorInvoker;
import net.TreeOfSelf.PandaPrune.mixin.blend.NoiseBasedChunkGeneratorInvoker;
import net.minecraft.core.CompositeDirection.Direction8;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.biome.CachedChunkBiomeResolver;
import net.minecraft.world.level.biome.NoiseBiomeChunk;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.levelgen.ChunkTerrainBuilder;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class FreshTerrain {
	private static final int MAX_CACHED = 2048;
	private static final Map<ResourceKey<Level>, Map<Long, CompletableFuture<Fresh>>> CACHE = new ConcurrentHashMap<>();

	public static final AtomicLong generated = new AtomicLong();
	public static final AtomicLong generateNanos = new AtomicLong();
	public static final AtomicLong[] phaseNanos = {new AtomicLong(), new AtomicLong(), new AtomicLong(), new AtomicLong(), new AtomicLong()};
	private static final boolean CARVERS = !Boolean.getBoolean("pandaprune.freshNoCarvers");

	private FreshTerrain() {
	}

	public static void clear() {
		CACHE.clear();
	}

	public static Fresh get(ServerLevel level, int chunkX, int chunkZ, BlendingData old) {
		Map<Long, CompletableFuture<Fresh>> map = CACHE.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
		long key = ChunkPos.pack(chunkX, chunkZ);
		CompletableFuture<Fresh> future = map.get(key);
		if (future == null) {
			CompletableFuture<Fresh> mine = new CompletableFuture<>();
			future = map.putIfAbsent(key, mine);
			if (future == null) {
				if (map.size() > MAX_CACHED) map.entrySet().removeIf(e -> e.getValue().isDone() && e.getKey() != key);
				try {
					long start = System.nanoTime();
					mine.complete(generate(level, new ChunkPos(chunkX, chunkZ), old));
					generateNanos.addAndGet(System.nanoTime() - start);
					generated.incrementAndGet();
				} catch (Throwable t) {
					PandaPrune.LOGGER.error("Could not generate fresh terrain at chunk {} {}, blending it the vanilla way", chunkX, chunkZ, t);
					mine.complete(null);
				}
				return mine.join();
			}
		}
		return future.join();
	}

	private static Fresh generate(ServerLevel level, ChunkPos pos, BlendingData old) {
		ChunkGenerator generator = level.getChunkSource().getGenerator();
		if (!(generator instanceof NoiseBasedChunkGenerator noiseGenerator)) return null;
		NoiseBasedChunkGeneratorInvoker invoker = (NoiseBasedChunkGeneratorInvoker) (Object) noiseGenerator;
		RandomState randomState = level.getChunkSource().randomState();
		NoiseGeneratorSettings settings = noiseGenerator.generatorSettings().value();
		MaterialRule materialRule = settings.materialRule().value();

		long t0 = System.nanoTime();
		ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
		((ChunkGeneratorInvoker) generator).pandaprune$doCreateNoiseBiomes(Blender.empty(), randomState, chunk, level.palettedContainerFactory());
		NoiseBiomeChunk own = chunk.getNoiseBiomeChunk();
		NoiseBiomeResolver uncached = generator.getBiomeSource().createUncachedResolver(randomState);
		int minQuartX = QuartPos.fromBlock(pos.getMinBlockX());
		int minQuartZ = QuartPos.fromBlock(pos.getMinBlockZ());
		// The block biomes look one quart past the chunk, where the neighbours' noise biomes would be
		NoiseBiomeResolver noiseBiomes = (quartX, quartY, quartZ) -> {
			if (quartX >= minQuartX && quartX < minQuartX + 4 && quartZ >= minQuartZ && quartZ < minQuartZ + 4) return own.getNoiseBiome(quartX, quartY, quartZ);
			return uncached.getNoiseBiome(quartX, quartY, quartZ);
		};
		chunk.fillBiomes(new CachedChunkBiomeResolver(chunk, noiseBiomes, BiomeManager.obfuscateSeed(randomState.seed())));
		chunk.setPersistedStatus(ChunkStatus.BIOMES);
		long t1 = System.nanoTime();

		DensityBufferPool pool = randomState.acquireDensityBufferPool();
		long t2, t3, t4;
		try {
			Set<Holder<Biome>> possibleBiomes = chunk.collectBiomesInPalette(new HashSet<>());
			NoiseSettings noiseSettings = settings.noiseSettings().clampToHeightAccessor(chunk.getHeightAccessorForGeneration());
			DensityVolume volume = new DensityVolume(16, noiseSettings.height(), 16, pos.getMinBlockX(), noiseSettings.minY(), pos.getMinBlockZ());
			try (NoiseChunk noiseChunk = invoker.pandaprune$createNoiseChunk(randomState, volume, ContextMap.EMPTY)) {
				CarvingMask carvingMask = null;
				if (CARVERS) {
					NoiseBiomeResolver carverBiomes = generator.getBiomeSource().createResolver(settings.noiseRouter().createClimateSampler(noiseChunk.cachingSamplers()));
					carvingMask = invoker.pandaprune$generateCarvingMask(chunk, Blender.empty(), randomState, null, carverBiomes,
						chunk.getHeightAccessorForGeneration(), randomState.verticalAnchors());
				}
				t2 = System.nanoTime();
				new ChunkTerrainBuilder(randomState, noiseChunk.cachingSamplers(), noiseChunk.volumeWithBlocks(), materialRule, chunk, possibleBiomes)
					.fillChunk(chunk, noiseChunk, carvingMask);
				t3 = System.nanoTime();
				Heightmap.primeHeightmaps(chunk, ChunkStatus.FINAL_HEIGHTMAPS);
				Heightmap.copyHeightmap(chunk, Heightmap.Types.WORLD_SURFACE, Heightmap.Types.WORLD_SURFACE_WG);
				Heightmap.copyHeightmap(chunk, Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.OCEAN_FLOOR_WG);
			}
			t4 = System.nanoTime();
		} finally {
			randomState.releaseDensityBufferPool(pool);
		}

		LevelHeightAccessor area = old.getAreaWithOldGeneration();
		BlendingData fresh = BlendingData.unpack(new BlendingData.Packed(area.getMinSectionY(), area.getMaxSectionY() + 1, Optional.empty()));
		((BlendingDataAccessor) fresh).pandaprune$calculateData(chunk, EnumSet.allOf(Direction8.class));
		long t5 = System.nanoTime();
		phaseNanos[0].addAndGet(t1 - t0);
		phaseNanos[1].addAndGet(t2 - t1);
		phaseNanos[2].addAndGet(t3 - t2);
		phaseNanos[3].addAndGet(t4 - t3);
		phaseNanos[4].addAndGet(t5 - t4);
		float[] heights = ((BlendingDataAccessor) fresh).pandaprune$heights();
		float[] surface = new float[heights.length];
		for (int i = 0; i < heights.length; i++) {
			int x = Math.min(15, BlendingDataAccessor.pandaprune$getX(i) * 4);
			int z = Math.min(15, BlendingDataAccessor.pandaprune$getZ(i) * 4);
			surface[i] = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
		}
		return new Fresh(fresh, surface);
	}

	public record Fresh(BlendingData data, float[] surface) {
	}
}
