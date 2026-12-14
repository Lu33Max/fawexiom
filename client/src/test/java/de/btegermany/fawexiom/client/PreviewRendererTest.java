package de.btegermany.fawexiom.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.platform.Transparency;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class PreviewRendererTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void sharesTessellationAcrossPassesAndFramesUntilInvalidated() {
        var section = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(-2, 1, 0));
        section.blocks.add(new PreviewRenderer.PreparedBlock(
                new PreviewRenderer.PreviewBlock(-17, 18, 3, Blocks.STONE.defaultBlockState()), null, null, 0));
        var renderer = new CountingRenderer();
        var translucent = new RecordingVertices();
        var outline = new RecordingVertices();

        render(section, renderer, translucent, false);
        render(section, renderer, outline, true);
        render(section, renderer, new RecordingVertices(), false);
        assertEquals(1, renderer.calls);
        assertEquals(4, translucent.vertices.size());
        assertEquals(4, outline.vertices.size());
        for (int i = 0; i < 4; i++) {
            Vertex first = translucent.vertices.get(i);
            Vertex second = outline.vertices.get(i);
            assertEquals(first.x, second.x, 0.00001f);
            assertEquals(first.y, second.y, 0.00001f);
            assertEquals(first.z, second.z, 0.00001f);
            assertEquals(0x946080A0, first.color);
            assertEquals(0xFF6AD6FF, second.color);
            assertEquals(first.light, second.light);
            assertEquals(0x00A000B0 + i, first.light);
        }
        assertEquals(-17.001f, translucent.vertices.getFirst().x, 0.0001f);
        assertEquals(17.999f, translucent.vertices.getFirst().y, 0.0001f);
        assertEquals(2.999f, translucent.vertices.getFirst().z, 0.0001f);

        var reused = new RecordingVertices();
        render(section, renderer, reused, false);
        assertEquals(1, renderer.calls);
        section.invalidate();
        var refreshed = new RecordingVertices();
        render(section, renderer, refreshed, false);
        assertEquals(2, renderer.calls);
        assertEquals(0x946080A1, refreshed.vertices.getFirst().color);
    }

    @Test
    void outlineCanRenderFirstAndMeshGrowsWithoutRetessellating() {
        var section = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(0, 0, 0));
        for (int i = 0; i < 40; i++) {
            section.blocks.add(new PreviewRenderer.PreparedBlock(
                    new PreviewRenderer.PreviewBlock(i % 16, i / 16, 0, Blocks.STONE.defaultBlockState()), null, null, 0));
        }
        var renderer = new CountingRenderer();
        var outline = new RecordingVertices();
        var translucent = new RecordingVertices();
        render(section, renderer, outline, true);
        render(section, renderer, translucent, false);

        assertEquals(40, renderer.calls);
        assertEquals(160, outline.vertices.size());
        assertEquals(160, translucent.vertices.size());
        assertEquals(0xFF6AD6FF, outline.vertices.getLast().color);
        assertEquals(0x946080C7, translucent.vertices.getLast().color);
        assertEquals(outline.vertices.getLast().x, translucent.vertices.getLast().x, 0.00001f);
    }

    @Test
    void cameraMovementReusesGeometryWithoutChangingWorldPosition() {
        var section = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(-2, 1, 0));
        section.blocks.add(new PreviewRenderer.PreparedBlock(
                new PreviewRenderer.PreviewBlock(-17, 18, 3, Blocks.STONE.defaultBlockState()), null, null, 0));
        var renderer = new CountingRenderer();
        var first = new RecordingVertices();
        var moved = new RecordingVertices();
        render(section, renderer, first, false);
        PreviewRenderer.renderSections(new PoseStack().last(), moved, List.of(section), null, renderer,
                new Vec3(5, -4, 2), false, 0.25f, 0.75f, -17, 18, 3, -17, 18, 3);

        assertEquals(1, renderer.calls);
        for (int i = 0; i < 4; i++) {
            assertEquals(first.vertices.get(i).x - 5, moved.vertices.get(i).x, 0.00001f);
            assertEquals(first.vertices.get(i).y + 4, moved.vertices.get(i).y, 0.00001f);
            assertEquals(first.vertices.get(i).z - 2, moved.vertices.get(i).z, 0.00001f);
        }
    }

    @Test
    void cutoutFullBlocksUseOpaqueHitboxesButPartialBlocksKeepTheirModels() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        try (SpriteContents contents = MissingTextureAtlasSprite.create()) {
            TextureAtlasSprite cutout = new TestSprite(contents, Transparency.TRANSPARENT);
            var renderer = new CountingRenderer(cutout);
            var leaves = Blocks.OAK_LEAVES.defaultBlockState();
            var fence = Blocks.OAK_FENCE.defaultBlockState();
            var states = Map.of(new BlockPos(15, 2, 3), leaves,
                    new BlockPos(16, 2, 3), leaves, new BlockPos(14, 2, 3), fence);
            var view = new MovingBlockRenderState() {
                @Override public BlockState getBlockState(BlockPos pos) {
                    return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
                }
            };
            var first = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(0, 0, 0));
            var second = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(1, 0, 0));
            first.blocks.add(new PreviewRenderer.PreparedBlock(
                    new PreviewRenderer.PreviewBlock(15, 2, 3, leaves), new BlockPos(15, 2, 3), null, 0));
            first.blocks.add(new PreviewRenderer.PreparedBlock(
                    new PreviewRenderer.PreviewBlock(14, 2, 3, fence), new BlockPos(14, 2, 3), null, 0));
            second.blocks.add(new PreviewRenderer.PreparedBlock(
                    new PreviewRenderer.PreviewBlock(16, 2, 3, leaves), new BlockPos(16, 2, 3), null, 0));
            var translucent = new RecordingVertices();
            var outline = new RecordingVertices();
            var sections = List.of(first, second);
            PreviewRenderer.renderSections(new PoseStack().last(), translucent, sections, view, renderer,
                    Vec3.ZERO, false, 0.25f, 0.75f, 14, 2, 3, 16, 2, 3);
            PreviewRenderer.renderSections(new PoseStack().last(), outline, sections, view, renderer,
                    Vec3.ZERO, true, 0.25f, 0.75f, 14, 2, 3, 16, 2, 3);

            assertEquals(3, renderer.calls);
            assertEquals(12, translucent.vertices.size());
            assertEquals(44, outline.vertices.size()); // Two cubes without their shared face, plus the fence quad.
            assertEquals(40, outline.vertices.stream().filter(v -> v.u == 0.25f && v.v == 0.75f).count());
            assertEquals(4, outline.vertices.stream().filter(v -> v.u == 0.0f && v.v == 0.0f).count());
            float scale = 1.002f;
            assertEquals(15.5f - 0.5f * scale,
                    outline.vertices.stream().filter(v -> v.u == 0.25f).mapToDouble(v -> v.x).min().orElseThrow(), 0.00001);
            assertEquals(16.5f + 0.5f * scale,
                    outline.vertices.stream().filter(v -> v.u == 0.25f).mapToDouble(v -> v.x).max().orElseThrow(), 0.00001);
            assertEquals(0x946080A0, translucent.vertices.getFirst().color);
            assertEquals(0xFF6AD6FF, outline.vertices.getFirst().color);
            var moved = new RecordingVertices();
            PreviewRenderer.renderSections(new PoseStack().last(), moved, sections, view, renderer,
                    new Vec3(5, -4, 2), true, 0.25f, 0.75f, 14, 2, 3, 16, 2, 3);
            assertEquals(3, renderer.calls);
            for (int i = 0; i < outline.vertices.size(); i++) {
                assertEquals(outline.vertices.get(i).x - 5, moved.vertices.get(i).x, 0.00001f);
                assertEquals(outline.vertices.get(i).y + 4, moved.vertices.get(i).y, 0.00001f);
                assertEquals(outline.vertices.get(i).z - 2, moved.vertices.get(i).z, 0.00001f);
            }
        }
    }

    @Test
    void blockEntitiesUseFullBlockOutlinesEvenWithoutModelQuads() {
        var chest = Blocks.CHEST.defaultBlockState();
        var sign = Blocks.OAK_SIGN.defaultBlockState();
        var states = Map.of(new BlockPos(15, 2, 3), chest,
                new BlockPos(16, 2, 3), chest, new BlockPos(18, 2, 3), sign);
        var view = new MovingBlockRenderState() {
            @Override public BlockState getBlockState(BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }
        };
        var first = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(0, 0, 0));
        var second = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(1, 0, 0));
        first.blocks.add(new PreviewRenderer.PreparedBlock(
                new PreviewRenderer.PreviewBlock(15, 2, 3, chest), new BlockPos(15, 2, 3), null, 0));
        second.blocks.add(new PreviewRenderer.PreparedBlock(
                new PreviewRenderer.PreviewBlock(16, 2, 3, chest), new BlockPos(16, 2, 3), null, 0));
        second.blocks.add(new PreviewRenderer.PreparedBlock(
                new PreviewRenderer.PreviewBlock(18, 2, 3, sign), new BlockPos(18, 2, 3), null, 0));
        var renderer = new CountingRenderer();
        renderer.skipOutput = true;
        var sections = List.of(first, second);
        var translucent = new RecordingVertices();
        var outline = new RecordingVertices();
        PreviewRenderer.renderSections(new PoseStack().last(), translucent, sections, view, renderer,
                Vec3.ZERO, false, 0.25f, 0.75f, 15, 2, 3, 18, 2, 3);
        PreviewRenderer.renderSections(new PoseStack().last(), outline, sections, view, renderer,
                Vec3.ZERO, true, 0.25f, 0.75f, 15, 2, 3, 18, 2, 3);

        assertEquals(3, renderer.calls);
        assertEquals(0, translucent.vertices.size());
        assertEquals(64, outline.vertices.size());
        assertEquals(14.999, outline.vertices.stream().mapToDouble(v -> v.x).min().orElseThrow(), 0.0001);
        assertEquals(19.001, outline.vertices.stream().mapToDouble(v -> v.x).max().orElseThrow(), 0.0001);
        assertEquals(64, outline.vertices.stream()
                .filter(v -> v.color == 0xFF6AD6FF && v.u == 0.25f && v.v == 0.75f).count());

        second.invalidate();
        renderer.skipOutput = false;
        var withModels = new RecordingVertices();
        var modelOutline = new RecordingVertices();
        PreviewRenderer.renderSections(new PoseStack().last(), withModels, List.of(second), view, renderer,
                Vec3.ZERO, false, 0.25f, 0.75f, 16, 2, 3, 18, 2, 3);
        PreviewRenderer.renderSections(new PoseStack().last(), modelOutline, List.of(second), view, renderer,
                Vec3.ZERO, true, 0.25f, 0.75f, 16, 2, 3, 18, 2, 3);
        assertEquals(8, withModels.vertices.size());
        assertEquals(44, modelOutline.vertices.size());
    }

    @Test
    void opaqueFullBlockRetainsModelOutlineAfterMeshInvalidation() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        try (SpriteContents contents = MissingTextureAtlasSprite.create()) {
            var leaves = Blocks.OAK_LEAVES.defaultBlockState();
            var pos = new BlockPos(0, 0, 0);
            var section = new PreviewRenderer.PreviewSection(new PreviewRenderer.SectionKey(0, 0, 0));
            section.blocks.add(new PreviewRenderer.PreparedBlock(
                    new PreviewRenderer.PreviewBlock(0, 0, 0, leaves), pos, null, 0));
            var view = new MovingBlockRenderState();
            var cutoutRenderer = new CountingRenderer(new TestSprite(contents, Transparency.TRANSPARENT));
            var cutout = new RecordingVertices();
            PreviewRenderer.renderSections(new PoseStack().last(), cutout, List.of(section), view,
                    cutoutRenderer, Vec3.ZERO, true, 0.25f, 0.75f, 0, 0, 0, 0, 0, 0);
            assertEquals(24, cutout.vertices.size());

            section.invalidate();
            var opaqueRenderer = new CountingRenderer(new TestSprite(contents, Transparency.NONE));
            var opaque = new RecordingVertices();
            PreviewRenderer.renderSections(new PoseStack().last(), opaque, List.of(section), view,
                    opaqueRenderer, Vec3.ZERO, true, 0.25f, 0.75f, 0, 0, 0, 0, 0, 0);
            assertEquals(4, opaque.vertices.size());
            assertEquals(0.0f, opaque.vertices.getFirst().u);
            assertEquals(0.0f, opaque.vertices.getFirst().v);
        }
    }

    @Test
    void hitboxVerticesMatchOriginalOutlineBufferFormat() {
        var mesh = new PreviewRenderer.SectionMesh();
        mesh.addHitbox(0, 3, 4, 5, 1 << Direction.DOWN.ordinal());
        var pose = new PoseStack();
        pose.translate(1.25f, -2.0f, 3.5f);
        pose.scale(1.2f, 1.2f, 1.2f);
        try (var expectedBytes = new ByteBufferBuilder(1024);
             var actualBytes = new ByteBufferBuilder(1024)) {
            var expected = new BufferBuilder(expectedBytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            var actual = new BufferBuilder(actualBytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            float[][] corners = {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}};
            for (float[] corner : corners) {
                var vertex = pose.last().pose().transformPosition(3.5f + (corner[0] - 0.5f) * 1.002f,
                        4.5f + (corner[1] - 0.5f) * 1.002f, 5.5f + (corner[2] - 0.5f) * 1.002f, new Vector3f());
                expected.addVertex(vertex.x, vertex.y, vertex.z, 0xFF6AD6FF, 0.25f, 0.75f, 0, 0, 0, 1, 0);
            }
            mesh.renderHitboxes(pose.last(), actual, 0.25f, 0.75f);
            try (var expectedMesh = expected.buildOrThrow(); var actualMesh = actual.buildOrThrow()) {
                assertEquals(expectedMesh.vertexBuffer(), actualMesh.vertexBuffer());
            }
        }
    }

    @Test
    void invalidatesOnlyNeighboringSectionsForLightAndBiomeChanges() {
        var nearKey = new PreviewRenderer.SectionKey(-2, 1, 0);
        var farKey = new PreviewRenderer.SectionKey(2, 1, 0);
        var verticalKey = new PreviewRenderer.SectionKey(-2, 10, 0);
        var near = section(nearKey);
        var far = section(farKey);
        var vertical = section(verticalKey);
        var index = new PreviewRenderer.SectionIndex(Map.of(nearKey, near, farKey, far, verticalKey, vertical));
        var renderer = new CountingRenderer();
        render(near, renderer, new RecordingVertices(), false);
        render(far, renderer, new RecordingVertices(), false);
        render(vertical, renderer, new RecordingVertices(), false);
        assertEquals(3, renderer.calls);

        index.invalidateLight(-1, 2, 1);
        render(near, renderer, new RecordingVertices(), false);
        render(far, renderer, new RecordingVertices(), false);
        render(vertical, renderer, new RecordingVertices(), false);
        assertEquals(4, renderer.calls);

        index.invalidateBiome(-1, 1);
        render(near, renderer, new RecordingVertices(), false);
        render(far, renderer, new RecordingVertices(), false);
        render(vertical, renderer, new RecordingVertices(), false);
        assertEquals(6, renderer.calls);

        index.invalidateAll();
        render(near, renderer, new RecordingVertices(), false);
        render(far, renderer, new RecordingVertices(), false);
        render(vertical, renderer, new RecordingVertices(), false);
        assertEquals(9, renderer.calls);
    }

    @Test
    void invalidationDuringTessellationIsNotLost() {
        var section = section(new PreviewRenderer.SectionKey(0, 0, 0));
        var renderer = new CountingRenderer();
        renderer.duringTessellation = section::invalidate;
        render(section, renderer, new RecordingVertices(), false);
        assertEquals(1, renderer.calls);
        renderer.duringTessellation = null;
        render(section, renderer, new RecordingVertices(), false);
        assertEquals(2, renderer.calls);
        render(section, renderer, new RecordingVertices(), false);
        assertEquals(2, renderer.calls);
    }

    @Test
    void queuedLightDataInvalidatesBothNonemptyAndEmptyMaskSections() {
        var firstKey = new PreviewRenderer.SectionKey(0, -4, 0);
        var secondKey = new PreviewRenderer.SectionKey(0, 4, 0);
        var untouchedKey = new PreviewRenderer.SectionKey(0, 12, 0);
        var first = section(firstKey);
        var second = section(secondKey);
        var untouched = section(untouchedKey);
        var index = new PreviewRenderer.SectionIndex(Map.of(firstKey, first, secondKey, second, untouchedKey, untouched));
        var renderer = new CountingRenderer();
        render(first, renderer, new RecordingVertices(), false);
        render(second, renderer, new RecordingVertices(), false);
        render(untouched, renderer, new RecordingVertices(), false);

        BitSet mask = new BitSet();
        BitSet emptyMask = new BitSet();
        mask.set(1);
        emptyMask.set(9);
        emptyMask.set(17);
        index.invalidateLightUpdates(0, 0, -5, 16, mask, emptyMask);
        render(first, renderer, new RecordingVertices(), false);
        render(second, renderer, new RecordingVertices(), false);
        render(untouched, renderer, new RecordingVertices(), false);
        assertEquals(5, renderer.calls);
    }

    @Test
    void reusesOnlySectionsUnaffectedByChangedBlocksAndTheirAmbientOcclusion() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var state = Blocks.STONE.defaultBlockState();
        var nearKey = new PreviewRenderer.SectionKey(0, 0, 0);
        var farKey = new PreviewRenderer.SectionKey(3, 0, 0);
        var negativeKey = new PreviewRenderer.SectionKey(-2, 0, 0);
        var near = section(nearKey);
        var far = section(farKey);
        var negative = section(negativeKey);
        var oldIndex = new PreviewRenderer.SectionIndex(Map.of(nearKey, near, farKey, far, negativeKey, negative));
        var oldStates = Map.of(new BlockPos(17, 0, 0), state, new BlockPos(-15, 0, 0), state);
        var newStates = Map.<BlockPos, BlockState>of();
        var replacementNear = section(nearKey);
        var replacementNegative = section(negativeKey);
        var replacementFar = section(farKey);
        var sections = new HashMap<>(Map.of(nearKey, replacementNear, farKey, replacementFar, negativeKey, replacementNegative));

        PreviewRenderer.reuseUnchangedSections(oldIndex, oldStates, sections, newStates);
        assertSame(replacementNear, sections.get(nearKey)); // Two-block positive boundary halo.
        assertSame(replacementNegative, sections.get(negativeKey));
        assertSame(far, sections.get(farKey));

        var renderer = new CountingRenderer();
        render(far, renderer, new RecordingVertices(), false);
        render(sections.get(farKey), renderer, new RecordingVertices(), false);
        assertEquals(1, renderer.calls);
        oldIndex.invalidateLight(3, 0, 0);
        render(sections.get(farKey), renderer, new RecordingVertices(), false);
        assertEquals(2, renderer.calls);

        var additions = new HashMap<>(Map.of(nearKey, section(nearKey), farKey, section(farKey), negativeKey, section(negativeKey)));
        PreviewRenderer.reuseUnchangedSections(oldIndex, newStates, additions, oldStates);
        assertNotSame(near, additions.get(nearKey));
        assertNotSame(negative, additions.get(negativeKey));
        assertSame(far, additions.get(farKey));
    }

    @Test
    void reusesEquivalentAirButNotChangedSectionContents() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var key = new PreviewRenderer.SectionKey(0, 0, 0);
        var old = section(key);
        var same = section(key);
        var index = new PreviewRenderer.SectionIndex(Map.of(key, old));
        var sections = new HashMap<>(Map.of(key, same));
        PreviewRenderer.reuseUnchangedSections(index, Map.of(new BlockPos(2, 2, 2), Blocks.AIR.defaultBlockState()),
                sections, Map.of());
        assertSame(old, sections.get(key));

        var changed = section(key);
        changed.blocks.add(new PreviewRenderer.PreparedBlock(
                new PreviewRenderer.PreviewBlock(1, 0, 0, Blocks.STONE.defaultBlockState()), null, null, 0));
        sections.put(key, changed);
        PreviewRenderer.reuseUnchangedSections(index, Map.of(), sections, Map.of());
        assertNotSame(old, sections.get(key));
    }

    private static PreviewRenderer.PreviewSection section(PreviewRenderer.SectionKey key) {
        var section = new PreviewRenderer.PreviewSection(key);
        section.blocks.add(new PreviewRenderer.PreparedBlock(
                new PreviewRenderer.PreviewBlock(key.x() * 16, key.y() * 16, key.z() * 16,
                        Blocks.STONE.defaultBlockState()), null, null, 0));
        return section;
    }

    private static void render(PreviewRenderer.PreviewSection section, CountingRenderer renderer,
                               RecordingVertices vertices, boolean outline) {
        PreviewRenderer.renderSections(new PoseStack().last(), vertices, List.of(section), null, renderer,
                Vec3.ZERO, outline, 0.25f, 0.75f, -17, 18, 3, -17, 18, 3);
    }

    private static final class CountingRenderer extends ModelBlockRenderer {
        private int calls;
        private Runnable duringTessellation;
        private final BakedQuad quad;
        private boolean skipOutput;

        private CountingRenderer() {
            this(null);
        }

        private CountingRenderer(TextureAtlasSprite sprite) {
            super(false, false, null);
            quad = new BakedQuad(new Vector3f(0, 0, 0), new Vector3f(1, 0, 0),
                    new Vector3f(1, 1, 0), new Vector3f(0, 1, 0),
                    0, 0, 0, 0, Direction.NORTH,
                    new BakedQuad.MaterialInfo(sprite, null, null, null, null, -1, null, 0));
        }

        @Override
        public void tesselateBlock(BlockQuadOutput output, float x, float y, float z, BlockAndTintGetter level,
                                   BlockPos pos, BlockState state, BlockStateModel model, long seed) {
            QuadInstance instance = new QuadInstance();
            for (int i = 0; i < 4; i++) {
                instance.setColor(i, 0xFF6080A0 + calls);
                instance.setLightCoords(i, 0x00A000B0 + i);
            }
            calls++;
            if (duringTessellation != null) duringTessellation.run();
            if (!skipOutput) output.put(x, y, z, quad, instance);
        }
    }

    private static final class TestSprite extends TextureAtlasSprite {
        private final Transparency transparency;

        private TestSprite(SpriteContents contents, Transparency transparency) {
            super(Identifier.withDefaultNamespace("test"), contents, 16, 16, 0, 0, 0);
            this.transparency = transparency;
        }

        @Override public Transparency transparency() { return transparency; }
    }

    private record Vertex(float x, float y, float z, int color, int light, float u, float v) { }

    private static final class RecordingVertices implements VertexConsumer {
        private final List<Vertex> vertices = new ArrayList<>();
        private float x, y, z;
        private int color;

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v, int overlay,
                              int light, float nx, float ny, float nz) {
            vertices.add(new Vertex(x, y, z, color, light, u, v));
        }

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x; this.y = y; this.z = z;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setColor(int color) { this.color = color; return this; }
        @Override public VertexConsumer setUv(float u, float v) {
            vertices.add(new Vertex(x, y, z, color, 0, u, v));
            return this;
        }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setUv3(float u, float v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
