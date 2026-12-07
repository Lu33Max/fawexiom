package de.btegermany.fawexiom.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Local ghost geometry, rendered without fake server block updates. */
public final class PreviewRenderer {
    private static final float PREVIEW_OPACITY = 0.58f;
    private static final double PREVIEW_EDGE_PADDING = 0.001;
    private static volatile OverlayOutline overlayOutline;
    private static PreviewRenderData cachedRenderData;

    private PreviewRenderer() { }

    public static void collect(LevelRenderContext context) {
        List<PreviewBlock> blocks = ClientController.previewBlocks();
        if (blocks.isEmpty()) {
            overlayOutline = null;
            return;
        }

        Minecraft client = Minecraft.getInstance();
        if (client.level == null) return;
        PreviewRenderData data = cachedRenderData;
        if (data == null || data.blocks != blocks || data.level != client.level || data.modelManager != client.getModelManager()) {
            data = createRenderData(client, blocks);
            cachedRenderData = data;
        }
        Vec3 camera = context.levelState().cameraRenderState.pos;
        Frustum frustum = context.levelState().cameraRenderState.cullFrustum;
        List<PreparedBlock> visibleBlocks = new ArrayList<>(data.prepared.size());
        for (PreparedBlock block : data.prepared) {
            if (frustum == null || frustum.isVisible(new AABB(block.pos))) visibleBlocks.add(block);
        }
        if (visibleBlocks.isEmpty()) return;
        PreviewBlockView view = data.view;
        ModelBlockRenderer renderer = data.renderer;
        final int boundsMinX = data.minX, boundsMinY = data.minY, boundsMinZ = data.minZ;
        final int boundsMaxX = data.maxX, boundsMaxY = data.maxY, boundsMaxZ = data.maxZ;
        context.submitNodeCollector().submitCustomGeometry(context.poseStack(), RenderTypes.translucentMovingBlock(), (pose, vertices) -> {
            double width = boundsMaxX - boundsMinX + 1.0;
            double height = boundsMaxY - boundsMinY + 1.0;
            double depth = boundsMaxZ - boundsMinZ + 1.0;
            float scale = (float) (1.0 + 2.0 * PREVIEW_EDGE_PADDING / Math.max(width, Math.max(height, depth)));
            float centerX = (float) ((boundsMinX + boundsMaxX + 1.0) * 0.5 - camera.x);
            float centerY = (float) ((boundsMinY + boundsMaxY + 1.0) * 0.5 - camera.y);
            float centerZ = (float) ((boundsMinZ + boundsMaxZ + 1.0) * 0.5 - camera.z);
            com.mojang.blaze3d.vertex.PoseStack.Pose originalPose = pose.copy();
            BlockQuadOutput output = (x, y, z, quad, instance) -> {
                for (int vertex = 0; vertex < 4; vertex++) {
                    int color = instance.getColor(vertex);
                    int alpha = Math.round(((color >>> 24) & 0xFF) * PREVIEW_OPACITY);
                    instance.setColor(vertex, (color & 0x00FFFFFF) | (alpha << 24));
                }
                pose.set(originalPose);
                pose.translate(centerX, centerY, centerZ);
                pose.scale(scale, scale, scale);
                pose.translate(-centerX, -centerY, -centerZ);
                pose.translate(x, y, z);
                vertices.putBakedQuad(pose, quad, instance);
            };

            try {
                for (PreparedBlock prepared : visibleBlocks) {
                    PreviewBlock block = prepared.block;
                    renderer.tesselateBlock(output,
                            (float) (block.x - camera.x), (float) (block.y - camera.y), (float) (block.z - camera.z),
                            view, prepared.pos, block.state, prepared.model, prepared.seed);
                }
            } finally {
                pose.set(originalPose);
            }
        });

        context.submitNodeCollector().submitCustomGeometry(context.poseStack(),
                RenderTypes.outline(TextureAtlas.LOCATION_BLOCKS), (pose, vertices) -> {
                    double width = boundsMaxX - boundsMinX + 1.0;
                    double height = boundsMaxY - boundsMinY + 1.0;
                    double depth = boundsMaxZ - boundsMinZ + 1.0;
                    float scale = (float) (1.0 + 2.0 * PREVIEW_EDGE_PADDING / Math.max(width, Math.max(height, depth)));
                    float centerX = (float) ((boundsMinX + boundsMaxX + 1.0) * 0.5 - camera.x);
                    float centerY = (float) ((boundsMinY + boundsMaxY + 1.0) * 0.5 - camera.y);
                    float centerZ = (float) ((boundsMinZ + boundsMaxZ + 1.0) * 0.5 - camera.z);
                    com.mojang.blaze3d.vertex.PoseStack.Pose originalPose = pose.copy();
                    BlockQuadOutput output = (x, y, z, quad, instance) -> {
                        for (int vertex = 0; vertex < 4; vertex++) instance.setColor(vertex, 0xFF6AD6FF);
                        pose.set(originalPose);
                        pose.translate(centerX, centerY, centerZ);
                        pose.scale(scale, scale, scale);
                        pose.translate(-centerX, -centerY, -centerZ);
                        pose.translate(x, y, z);
                        vertices.putBakedQuad(pose, quad, instance);
                    };
                    try {
                        for (PreparedBlock prepared : visibleBlocks) {
                            PreviewBlock block = prepared.block;
                            renderer.tesselateBlock(output,
                                    (float) (block.x - camera.x), (float) (block.y - camera.y), (float) (block.z - camera.z),
                                    view, prepared.pos, block.state, prepared.model, prepared.seed);
                        }
                    } finally {
                        pose.set(originalPose);
                    }
                });

    }

    private static PreviewRenderData createRenderData(Minecraft client, List<PreviewBlock> blocks) {
        Map<BlockPos, BlockState> states = new HashMap<>(blocks.size());
        List<PreparedBlock> prepared = new ArrayList<>(blocks.size());
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        var modelManager = client.getModelManager();
        for (PreviewBlock block : blocks) {
            BlockPos pos = new BlockPos(block.x, block.y, block.z);
            states.put(pos, block.state);
            BlockStateModel model = modelManager.getBlockStateModelSet().get(block.state);
            prepared.add(new PreparedBlock(block, pos, model, block.state.getSeed(pos)));
            minX = Math.min(minX, block.x); minY = Math.min(minY, block.y); minZ = Math.min(minZ, block.z);
            maxX = Math.max(maxX, block.x); maxY = Math.max(maxY, block.y); maxZ = Math.max(maxZ, block.z);
        }
        return new PreviewRenderData(blocks, client.level, modelManager, prepared,
                new PreviewBlockView(client, states), new ModelBlockRenderer(true, true, client.getBlockColors()),
                minX, minY, minZ, maxX, maxY, maxZ);
    }

    private record PreparedBlock(PreviewBlock block, BlockPos pos, BlockStateModel model, long seed) { }

    private record PreviewRenderData(List<PreviewBlock> blocks, Object level, Object modelManager,
                                     List<PreparedBlock> prepared, PreviewBlockView view,
                                     ModelBlockRenderer renderer,
                                     int minX, int minY, int minZ, int maxX, int maxY, int maxZ) { }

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
