package net.TreeOfSelf.PandaPrune.mixin.blend;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(NoiseBasedChunkGenerator.class)
public interface NoiseBasedChunkGeneratorInvoker {
	@Invoker("createNoiseChunk")
	NoiseChunk pandaprune$createNoiseChunk(RandomState randomState, DensityVolume chunkVolume, ContextMap chunkSamplerFields);

	@Invoker("generateCarvingMask")
	CarvingMask pandaprune$generateCarvingMask(ChunkAccess chunk, Blender blender, RandomState randomState, WorldGenRegion carverBiomeRegion,
												 NoiseBiomeResolver noiseBiomeResolver, LevelHeightAccessor heightAccessor, VerticalAnchor.Context verticalAnchorContext);
}
