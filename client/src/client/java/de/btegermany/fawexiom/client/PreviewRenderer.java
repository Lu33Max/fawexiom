package de.btegermany.fawexiom.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Local ghost geometry, rendered without fake server block updates. */
public final class PreviewRenderer {
    private static final float PREVIEW_OPACITY = 0.58f;
    private static final int OUTLINE_COLOR = 0xE66AD6FF;
    private static final float OUTLINE_WIDTH = 2.0f;

    private PreviewRenderer() { }

    public static void collect(LevelRenderContext context) {
        List<PreviewBlock> blocks = List.copyOf(ClientController.previewBlocks());
        if (blocks.isEmpty()) return;

        Minecraft client = Minecraft.getInstance();
        if (client.level == null) return;
        Vec3 camera = context.levelState().cameraRenderState.pos;
        Map<BlockPos, BlockState> states = new HashMap<>(blocks.size());
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (PreviewBlock block : blocks) {
            BlockPos pos = new BlockPos(block.x, block.y, block.z);
            states.put(pos, block.state);
            minX = Math.min(minX, block.x); minY = Math.min(minY, block.y); minZ = Math.min(minZ, block.z);
            maxX = Math.max(maxX, block.x); maxY = Math.max(maxY, block.y); maxZ = Math.max(maxZ, block.z);
        }

        PreviewBlockView view = new PreviewBlockView(client, states);
        ModelBlockRenderer renderer = new ModelBlockRenderer(true, true, client.getBlockColors());
        context.submitNodeCollector().submitCustomGeometry(context.poseStack(), RenderTypes.translucentMovingBlock(), (pose, vertices) -> {
            BlockQuadOutput output = (x, y, z, quad, instance) -> {
                for (int vertex = 0; vertex < 4; vertex++) {
                    int color = instance.getColor(vertex);
                    int alpha = Math.round(((color >>> 24) & 0xFF) * PREVIEW_OPACITY);
                    instance.setColor(vertex, (color & 0x00FFFFFF) | (alpha << 24));
                }
                vertices.putBlockBakedQuad(x, y, z, quad, instance);
            };

            for (PreviewBlock block : blocks) {
                BlockPos pos = new BlockPos(block.x, block.y, block.z);
                BlockStateModel model = client.getModelManager().getBlockStateModelSet().get(block.state);
                renderer.tesselateBlock(output,
                        (float) (block.x - camera.x), (float) (block.y - camera.y), (float) (block.z - camera.z),
                        view, pos, block.state, model, block.state.getSeed(pos));
            }
        });

        DrawableGizmoPrimitives outline = new DrawableGizmoPrimitives();
        addOutline(outline, minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
        outline.submit(context.submitNodeCollector(), context.levelState().cameraRenderState, true);
    }

    private static void addOutline(DrawableGizmoPrimitives outline,
                                   double minX, double minY, double minZ,
                                   double maxX, double maxY, double maxZ) {
        Vec3 a = new Vec3(minX, minY, minZ), b = new Vec3(maxX, minY, minZ);
        Vec3 c = new Vec3(maxX, minY, maxZ), d = new Vec3(minX, minY, maxZ);
        Vec3 e = new Vec3(minX, maxY, minZ), f = new Vec3(maxX, maxY, minZ);
        Vec3 g = new Vec3(maxX, maxY, maxZ), h = new Vec3(minX, maxY, maxZ);
        outline.addLine(a, b, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(b, c, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(c, d, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(d, a, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(e, f, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(f, g, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(g, h, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(h, e, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(a, e, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(b, f, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(c, g, OUTLINE_COLOR, OUTLINE_WIDTH);
        outline.addLine(d, h, OUTLINE_COLOR, OUTLINE_WIDTH);
    }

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
