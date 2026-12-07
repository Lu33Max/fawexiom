package de.btegermany.fawexiom.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.data.AtlasIds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Local ghost geometry, rendered without fake server block updates. */
public final class PreviewRenderer {
    private static final float PREVIEW_OPACITY = 0.58f;
    private static final double PREVIEW_EDGE_PADDING = 0.001;
    private static final Direction[] DIRECTIONS = Direction.values();
    private static volatile OverlayOutline overlayOutline;
    private static volatile PreviewRenderData cachedRenderData;

    private PreviewRenderer() { }

    public static void invalidateLightSection(ClientLevel level, SectionPos pos) {
        PreviewRenderData data = cachedRenderData;
        if (data != null && data.level == level) data.sections.invalidateLight(pos.x(), pos.y(), pos.z());
    }

    public static void invalidateLightUpdates(ClientLevel level, int x, int z, int minY, int count,
                                              BitSet mask, BitSet emptyMask) {
        PreviewRenderData data = cachedRenderData;
        if (data != null && data.level == level) data.sections.invalidateLightUpdates(x, z, minY, count, mask, emptyMask);
    }

    public static void invalidateBiomeChunk(ClientLevel level, int x, int z) {
        PreviewRenderData data = cachedRenderData;
        if (data != null && data.level == level) data.sections.invalidateBiome(x, z);
    }

    public static void invalidateTintCaches(ClientLevel level) {
        PreviewRenderData data = cachedRenderData;
        if (data != null && data.level == level) data.sections.invalidateAll();
    }

    public static void clear() {
        cachedRenderData = null;
        overlayOutline = null;
    }

    public static void collect(LevelRenderContext context) {
        List<PreviewBlock> blocks = ClientController.previewBlocks();
        if (blocks.isEmpty()) {
            clear();
            return;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.level == null) return;
        PreviewRenderData data = cachedRenderData;
        var models = client.getModelManager().getBlockStateModelSet();
        if (data == null || data.blocks != blocks || data.level != client.level || data.models != models) {
            data = createRenderData(client, blocks, data);
            cachedRenderData = data;
        }
        Vec3 camera = context.levelState().cameraRenderState.pos;
        Frustum frustum = context.levelState().cameraRenderState.cullFrustum;
        List<PreviewSection> visibleSections = new ArrayList<>();
        for (PreviewSection section : data.sections.values()) {
            if (frustum == null || frustum.isVisible(section.bounds)) visibleSections.add(section);
        }
        if (visibleSections.isEmpty()) return;
        PreviewBlockView view = data.view;
        ModelBlockRenderer renderer = data.renderer;
        final int boundsMinX = data.minX, boundsMinY = data.minY, boundsMinZ = data.minZ;
        final int boundsMaxX = data.maxX, boundsMaxY = data.maxY, boundsMaxZ = data.maxZ;
        TextureAtlasSprite opaqueSprite = client.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).missingSprite();
        float opaqueU = opaqueSprite.getU(0.5f), opaqueV = opaqueSprite.getV(0.5f);
        context.submitNodeCollector().submitCustomGeometry(context.poseStack(), RenderTypes.translucentMovingBlock(), (pose, vertices) -> {
            renderSections(pose, vertices, visibleSections, view, renderer, camera, false, opaqueU, opaqueV,
                    boundsMinX, boundsMinY, boundsMinZ, boundsMaxX, boundsMaxY, boundsMaxZ);
        });
        context.submitNodeCollector().submitCustomGeometry(context.poseStack(),
                RenderTypes.outline(TextureAtlas.LOCATION_BLOCKS), (pose, vertices) -> {
                    renderSections(pose, vertices, visibleSections, view, renderer, camera, true, opaqueU, opaqueV,
                            boundsMinX, boundsMinY, boundsMinZ, boundsMaxX, boundsMaxY, boundsMaxZ);
                });
    }

    static void renderSections(PoseStack.Pose pose, VertexConsumer vertices, List<PreviewSection> sections,
                               BlockAndTintGetter view, ModelBlockRenderer renderer, Vec3 camera,
                               boolean outline, float opaqueU, float opaqueV,
                               int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        double width = maxX - (double) minX + 1.0;
        double height = maxY - (double) minY + 1.0;
        double depth = maxZ - (double) minZ + 1.0;
        float scale = (float) (1.0 + 2.0 * PREVIEW_EDGE_PADDING / Math.max(width, Math.max(height, depth)));
        float centerX = (float) (((double) minX + maxX + 1.0) * 0.5 - camera.x);
        float centerY = (float) (((double) minY + maxY + 1.0) * 0.5 - camera.y);
        float centerZ = (float) (((double) minZ + maxZ + 1.0) * 0.5 - camera.z);
        PoseStack.Pose original = pose.copy();
        try {
            pose.translate(centerX, centerY, centerZ);
            pose.scale(scale, scale, scale);
            pose.translate(-centerX, -centerY, -centerZ);
            PoseStack.Pose scaled = pose.copy();
            QuadInstance instance = new QuadInstance();
            for (PreviewSection section : sections) {
                SectionMesh mesh = section.mesh(view, renderer);
                pose.set(scaled);
                pose.translate((float) (section.x - camera.x), (float) (section.y - camera.y),
                        (float) (section.z - camera.z));
                PoseStack.Pose sectionPose = pose.copy();
                float lastX = Float.NaN, lastY = Float.NaN, lastZ = Float.NaN;
                for (int i = 0; i < mesh.size; i++) {
                    if (outline && mesh.hitboxOutline[i]) continue;
                    int position = i * 3;
                    int attributes = i * 9;
                    float x = mesh.positions[position], y = mesh.positions[position + 1], z = mesh.positions[position + 2];
                    if (x != lastX || y != lastY || z != lastZ) {
                        pose.set(sectionPose);
                        pose.translate(x, y, z);
                        lastX = x; lastY = y; lastZ = z;
                    }
                    for (int vertex = 0; vertex < 4; vertex++) {
                        instance.setColor(vertex, outline ? 0xFF6AD6FF : mesh.attributes[attributes + vertex]);
                        instance.setLightCoords(vertex, mesh.attributes[attributes + 4 + vertex]);
                    }
                    instance.setOverlayCoords(mesh.attributes[attributes + 8]);
                    vertices.putBakedQuad(pose, mesh.quads[i], instance);
                }
                if (outline) {
                    pose.set(sectionPose);
                    mesh.renderHitboxes(pose, vertices, opaqueU, opaqueV);
                }
            }
        } finally {
            pose.set(original);
        }
    }

    private static PreviewRenderData createRenderData(Minecraft client, List<PreviewBlock> blocks, PreviewRenderData previous) {
        Map<BlockPos, BlockState> states = new HashMap<>(blocks.size());
        Map<SectionKey, PreviewSection> sections = new LinkedHashMap<>();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        var models = client.getModelManager().getBlockStateModelSet();
        for (PreviewBlock block : blocks) {
            BlockPos pos = new BlockPos(block.x, block.y, block.z);
            states.put(pos, block.state);
            if (!block.state.isAir()) {
                SectionKey key = new SectionKey(block.x >> 4, block.y >> 4, block.z >> 4);
                PreviewSection section = sections.computeIfAbsent(key, PreviewSection::new);
                BlockStateModel model = models.get(block.state);
                section.blocks.add(new PreparedBlock(block, pos, model, block.state.getSeed(pos)));
            }
            minX = Math.min(minX, block.x); minY = Math.min(minY, block.y); minZ = Math.min(minZ, block.z);
            maxX = Math.max(maxX, block.x); maxY = Math.max(maxY, block.y); maxZ = Math.max(maxZ, block.z);
        }
        if (previous != null && previous.level == client.level && previous.models == models) {
            reuseUnchangedSections(previous.sections, previous.view.states, sections, states);
        }
        return new PreviewRenderData(blocks, client.level, models, new SectionIndex(sections),
                new PreviewBlockView(client, states), new ModelBlockRenderer(true, true, client.getBlockColors()),
                minX, minY, minZ, maxX, maxY, maxZ);
    }

    static void reuseUnchangedSections(SectionIndex previous, Map<BlockPos, BlockState> oldStates,
                                       Map<SectionKey, PreviewSection> sections, Map<BlockPos, BlockState> newStates) {
        Set<SectionKey> affected = new HashSet<>();
        for (var entry : oldStates.entrySet()) {
            if (entry.getValue() != newStates.getOrDefault(entry.getKey(), Blocks.AIR.defaultBlockState())) {
                markAffectedSections(affected, entry.getKey());
            }
        }
        for (var entry : newStates.entrySet()) {
            if (entry.getValue() != oldStates.getOrDefault(entry.getKey(), Blocks.AIR.defaultBlockState())) {
                markAffectedSections(affected, entry.getKey());
            }
        }
        for (var entry : sections.entrySet()) {
            PreviewSection old = previous.sections.get(entry.getKey());
            if (old != null && !affected.contains(entry.getKey()) && old.blocks.equals(entry.getValue().blocks)) {
                entry.setValue(old);
            }
        }
    }

    private static void markAffectedSections(Set<SectionKey> affected, BlockPos pos) {
        // Ambient occlusion may inspect two blocks along a face normal.
        for (int x = (pos.getX() - 2) >> 4; x <= (pos.getX() + 2) >> 4; x++) {
            for (int y = (pos.getY() - 2) >> 4; y <= (pos.getY() + 2) >> 4; y++) {
                for (int z = (pos.getZ() - 2) >> 4; z <= (pos.getZ() + 2) >> 4; z++) {
                    affected.add(new SectionKey(x, y, z));
                }
            }
        }
    }

    record PreparedBlock(PreviewBlock block, BlockPos pos, BlockStateModel model, long seed) { }

    private record PreviewRenderData(List<PreviewBlock> blocks, ClientLevel level, Object models,
                                     SectionIndex sections, PreviewBlockView view,
                                     ModelBlockRenderer renderer,
                                     int minX, int minY, int minZ, int maxX, int maxY, int maxZ) { }

    record SectionKey(int x, int y, int z) { }

    static final class SectionIndex {
        private final Map<SectionKey, PreviewSection> sections;

        SectionIndex(Map<SectionKey, PreviewSection> sections) {
            this.sections = Collections.unmodifiableMap(new LinkedHashMap<>(sections));
        }

        Iterable<PreviewSection> values() {
            return sections.values();
        }

        void invalidateLight(int x, int y, int z) {
            // Ambient occlusion can sample light in neighboring sections.
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                PreviewSection section = sections.get(new SectionKey(x + dx, y + dy, z + dz));
                if (section != null) section.invalidate();
            }
        }

        void invalidateLightUpdates(int x, int z, int minY, int count, BitSet mask, BitSet emptyMask) {
            for (int i = 0; i < count; i++) {
                if (mask.get(i) || emptyMask.get(i)) invalidateLight(x, minY + i, z);
            }
        }

        void invalidateBiome(int x, int z) {
            // Match Minecraft's tint-cache invalidation of the surrounding chunk columns.
            for (var entry : sections.entrySet()) {
                SectionKey key = entry.getKey();
                if (Math.abs((long) key.x - x) <= 1 && Math.abs((long) key.z - z) <= 1) {
                    entry.getValue().invalidate();
                }
            }
        }

        void invalidateAll() {
            sections.values().forEach(PreviewSection::invalidate);
        }
    }

    static final class PreviewSection {
        private final int x, y, z;
        private final AABB bounds;
        final List<PreparedBlock> blocks = new ArrayList<>();
        private final SectionMesh mesh = new SectionMesh();
        private final AtomicLong revision = new AtomicLong();
        private long meshRevision = -1;

        PreviewSection(SectionKey key) {
            x = key.x << 4;
            y = key.y << 4;
            z = key.z << 4;
            bounds = new AABB(x, y, z, x + 16.0, y + 16.0, z + 16.0).inflate(PREVIEW_EDGE_PADDING);
        }

        void invalidate() {
            revision.incrementAndGet();
        }

        private SectionMesh mesh(BlockAndTintGetter view, ModelBlockRenderer renderer) {
            long currentRevision = revision.get();
            if (meshRevision != currentRevision) {
                mesh.clear();
                BlockQuadOutput output = mesh::add;
                for (PreparedBlock prepared : blocks) {
                    PreviewBlock block = prepared.block;
                    int firstQuad = mesh.size;
                    renderer.tesselateBlock(output, block.x - x, block.y - y, block.z - z,
                            view, prepared.pos, block.state, prepared.model, prepared.seed);
                    if (mesh.hasTransparentTexture(firstQuad)
                            && block.state.isCollisionShapeFullBlock(view, prepared.pos)) {
                        int faces = 0;
                        for (Direction direction : DIRECTIONS) {
                            BlockState neighbor = view.getBlockState(prepared.pos.relative(direction));
                            if (neighbor != block.state) faces |= 1 << direction.ordinal();
                        }
                        mesh.addHitbox(firstQuad, block.x - x, block.y - y, block.z - z, faces);
                    }
                }
                meshRevision = currentRevision;
            }
            return mesh;
        }
    }

    static final class SectionMesh {
        private BakedQuad[] quads = new BakedQuad[0];
        private float[] positions = new float[0];
        private int[] attributes = new int[0];
        private boolean[] hitboxOutline = new boolean[0];
        private final List<OutlineHitbox> hitboxes = new ArrayList<>();
        private int size;

        private void clear() {
            Arrays.fill(quads, 0, size, null);
            size = 0;
            hitboxes.clear();
        }

        private void add(float x, float y, float z, BakedQuad quad, QuadInstance instance) {
            if (size == quads.length) {
                int capacity = Math.max(16, size + size / 2);
                quads = Arrays.copyOf(quads, capacity);
                positions = Arrays.copyOf(positions, capacity * 3);
                attributes = Arrays.copyOf(attributes, capacity * 9);
                hitboxOutline = Arrays.copyOf(hitboxOutline, capacity);
            }
            quads[size] = quad;
            hitboxOutline[size] = false;
            int position = size * 3;
            positions[position] = x;
            positions[position + 1] = y;
            positions[position + 2] = z;
            int attribute = size * 9;
            for (int vertex = 0; vertex < 4; vertex++) {
                int color = instance.getColor(vertex);
                int alpha = Math.round(((color >>> 24) & 0xFF) * PREVIEW_OPACITY);
                attributes[attribute + vertex] = (color & 0x00FFFFFF) | (alpha << 24);
                attributes[attribute + 4 + vertex] = instance.getLightCoords(vertex);
            }
            attributes[attribute + 8] = instance.overlayCoords();
            size++;
        }

        private boolean hasTransparentTexture(int firstQuad) {
            for (int i = firstQuad; i < size; i++) {
                TextureAtlasSprite sprite = quads[i].materialInfo().sprite();
                if (sprite != null && sprite.transparency().hasTransparent()) return true;
            }
            return false;
        }

        void addHitbox(int firstQuad, int x, int y, int z, int faces) {
            Arrays.fill(hitboxOutline, firstQuad, size, true);
            hitboxes.add(new OutlineHitbox(x, y, z, faces));
        }

        void renderHitboxes(PoseStack.Pose pose, VertexConsumer vertices, float u, float v) {
            Vector3f transformed = new Vector3f();
            for (OutlineHitbox hitbox : hitboxes) {
                for (Direction direction : DIRECTIONS) {
                    if ((hitbox.faces & (1 << direction.ordinal())) == 0) continue;
                    float[][] corners = CUBE_FACES[direction.ordinal()];
                    for (float[] corner : corners) {
                        pose.pose().transformPosition(hitbox.x + corner[0], hitbox.y + corner[1],
                                hitbox.z + corner[2], transformed);
                        vertices.addVertex(transformed.x, transformed.y, transformed.z)
                                .setColor(0xFF6AD6FF).setUv(u, v);
                    }
                }
            }
        }
    }

    private record OutlineHitbox(int x, int y, int z, int faces) { }

    private static final float[][][] CUBE_FACES = {
            {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}},
            {{0, 1, 1}, {1, 1, 1}, {1, 1, 0}, {0, 1, 0}},
            {{1, 0, 0}, {0, 0, 0}, {0, 1, 0}, {1, 1, 0}},
            {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}},
            {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0}},
            {{1, 0, 1}, {1, 0, 0}, {1, 1, 0}, {1, 1, 1}}
    };

    /** Draws the preview boundary in the HUD pass, so terrain depth cannot occlude it. */
    public static void renderHudOutline(GuiGraphicsExtractor graphics) {
        OverlayOutline outline = overlayOutline;
        if (outline == null) return;
        int width = graphics.guiWidth(), height = graphics.guiHeight();
        for (ScreenSegment segment : outline.segments) {
            float x0 = (segment.x0 * 0.5f + 0.5f) * width;
            float y0 = (0.5f - segment.y0 * 0.5f) * height;
            float x1 = (segment.x1 * 0.5f + 0.5f) * width;
            float y1 = (0.5f - segment.y1 * 0.5f) * height;
            drawHudLine(graphics, x0, y0, x1, y1, 4, 0x406AD6FF);
            drawHudLine(graphics, x0, y0, x1, y1, 2, 0xA06AD6FF);
            drawHudLine(graphics, x0, y0, x1, y1, 1, 0xFF6AD6FF);
        }
    }

    private static OverlayOutline projectBox(double minX, double minY, double minZ,
                                             double maxX, double maxY, double maxZ,
                                             Vec3 camera, Matrix4f view, Matrix4f projection) {
        double[][] corners = {
                {minX, minY, minZ}, {maxX, minY, minZ}, {maxX, minY, maxZ}, {minX, minY, maxZ},
                {minX, maxY, minZ}, {maxX, maxY, minZ}, {maxX, maxY, maxZ}, {minX, maxY, maxZ}
        };
        int[][] edges = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}};
        List<OutlineSegment> worldSegments = new ArrayList<>(edges.length);
        for (int[] edge : edges) {
            double[] a = corners[edge[0]], b = corners[edge[1]];
            worldSegments.add(new OutlineSegment(a[0], a[1], a[2], b[0], b[1], b[2]));
        }
        return projectSegments(worldSegments, camera, view, projection);
    }

    private static OverlayOutline projectSegments(List<OutlineSegment> worldSegments, Vec3 camera,
                                                  Matrix4f view, Matrix4f projection) {
        List<ScreenSegment> result = new ArrayList<>(worldSegments.size());
        for (OutlineSegment segment : worldSegments) {
            Vector4f a = toClip(segment.x0, segment.y0, segment.z0, camera, view, projection);
            Vector4f b = toClip(segment.x1, segment.y1, segment.z1, camera, view, projection);
            final float nearW = 0.001f;
            if (a.w <= nearW && b.w <= nearW) continue;
            if (a.w <= nearW) a = clipNear(a, b, nearW);
            if (b.w <= nearW) b = clipNear(b, a, nearW);
            float[] screen = {a.x / a.w, a.y / a.w, b.x / b.w, b.y / b.w};
            if (clipToViewport(screen)) result.add(new ScreenSegment(screen[0], screen[1], screen[2], screen[3]));
        }
        return new OverlayOutline(result);
    }

    private static Vector4f toClip(double x, double y, double z, Vec3 camera, Matrix4f view, Matrix4f projection) {
        return new Vector4f((float) (x - camera.x), (float) (y - camera.y), (float) (z - camera.z), 1.0f)
                .mul(view).mul(projection);
    }

    private static Vector4f clipNear(Vector4f outside, Vector4f inside, float nearW) {
        float t = (nearW - outside.w) / (inside.w - outside.w);
        return new Vector4f(outside.x + (inside.x - outside.x) * t,
                outside.y + (inside.y - outside.y) * t,
                outside.z + (inside.z - outside.z) * t, nearW);
    }

    private static boolean clipToViewport(float[] line) {
        float x0 = line[0], y0 = line[1], dx = line[2] - x0, dy = line[3] - y0;
        float start = 0.0f, end = 1.0f;
        float[] p = {-dx, dx, -dy, dy};
        float[] q = {x0 + 1.0f, 1.0f - x0, y0 + 1.0f, 1.0f - y0};
        for (int i = 0; i < 4; i++) {
            if (Math.abs(p[i]) < 1.0e-6f) {
                if (q[i] < 0.0f) return false;
            } else {
                float t = q[i] / p[i];
                if (p[i] < 0.0f) start = Math.max(start, t);
                else end = Math.min(end, t);
                if (start > end) return false;
            }
        }
        line[0] = x0 + start * dx;
        line[1] = y0 + start * dy;
        line[2] = x0 + end * dx;
        line[3] = y0 + end * dy;
        return true;
    }

    private static void drawHudLine(GuiGraphicsExtractor graphics, float x0, float y0, float x1, float y1,
                                    int thickness, int color) {
        float dx = x1 - x0, dy = y1 - y0;
        float length = (float) Math.sqrt(dx * dx + dy * dy);
        if (length < 0.5f || length > Math.max(graphics.guiWidth(), graphics.guiHeight()) * 4.0f) return;
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate((x0 + x1) * 0.5f, (y0 + y1) * 0.5f);
        pose.rotate((float) Math.atan2(dy, dx));
        graphics.fill((int) (-length * 0.5f), -thickness / 2,
                (int) (length * 0.5f + 1), (thickness + 1) / 2, color);
        pose.popMatrix();
    }

    private record Point(float x, float y) { }
    private record ScreenSegment(float x0, float y0, float x1, float y1) { }
    private record OverlayOutline(List<ScreenSegment> segments) { }

    public record OutlineSegment(double x0, double y0, double z0, double x1, double y1, double z1) { }

    public record PreviewBlock(int x, int y, int z, BlockState state) { }

    private static final class PreviewBlockView extends MovingBlockRenderState {
        private final Minecraft client;
        private final Map<BlockPos, BlockState> states;

        private PreviewBlockView(Minecraft client, Map<BlockPos, BlockState> states) {
            this.client = client;
            this.states = states;
            this.lightEngine = client.level.getLightEngine();
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
        }

        @Override
        public int getBlockTint(BlockPos pos, net.minecraft.world.level.ColorResolver color) {
            return client.level.getBlockTint(pos, color);
        }

        @Override
        public net.minecraft.world.level.CardinalLighting cardinalLighting() {
            return client.level.cardinalLighting();
        }

        @Override
        public int getMinY() {
            return client.level.getMinY();
        }

        @Override
        public int getHeight() {
            return client.level.getHeight();
        }
    }
}
