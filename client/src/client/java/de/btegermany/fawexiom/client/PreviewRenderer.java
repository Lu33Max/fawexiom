package de.btegermany.fawexiom.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;

import java.util.List;

/** Local ghost geometry, rendered without fake server block updates. */
public final class PreviewRenderer {
    private static final Vector4fState COLOR = new Vector4fState(0.35f, 0.75f, 1.0f, 0.28f);
    private PreviewRenderer() { }

    public static void collect(LevelRenderContext context) {
        List<GhostBlock> blocks = List.copyOf(ClientController.previewBlocks());
        if (blocks.isEmpty()) return;

        Vec3 camera = context.levelState().cameraRenderState.pos;
        var pose = context.poseStack();
        pose.pushPose();
        pose.translate(-camera.x, -camera.y, -camera.z);
        context.submitNodeCollector().submitCustomGeometry(pose, RenderTypes.debugQuads(), (matrix, vertices) -> {
            for (GhostBlock block : blocks) {
                filledBox(matrix.pose(), vertices, block.x, block.y, block.z,
                        block.x + 1, block.y + 1, block.z + 1,
                        COLOR.red, COLOR.green, COLOR.blue, COLOR.alpha);
            }
        });
        pose.popPose();
    }

    private static void filledBox(org.joml.Matrix4fc matrix, VertexConsumer out,
                                  float minX, float minY, float minZ, float maxX, float maxY, float maxZ,
                                  float red, float green, float blue, float alpha) {
        face(out, matrix, minX, minY, maxZ, maxX, minY, maxZ, maxX, maxY, maxZ, minX, maxY, maxZ, red, green, blue, alpha);
        face(out, matrix, maxX, minY, minZ, minX, minY, minZ, minX, maxY, minZ, maxX, maxY, minZ, red, green, blue, alpha);
        face(out, matrix, minX, minY, minZ, minX, minY, maxZ, minX, maxY, maxZ, minX, maxY, minZ, red, green, blue, alpha);
        face(out, matrix, maxX, minY, maxZ, maxX, minY, minZ, maxX, maxY, minZ, maxX, maxY, maxZ, red, green, blue, alpha);
        face(out, matrix, minX, maxY, maxZ, maxX, maxY, maxZ, maxX, maxY, minZ, minX, maxY, minZ, red, green, blue, alpha);
        face(out, matrix, minX, minY, minZ, maxX, minY, minZ, maxX, minY, maxZ, minX, minY, maxZ, red, green, blue, alpha);
    }

    private static void face(VertexConsumer out, org.joml.Matrix4fc matrix,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz,
                             float red, float green, float blue, float alpha) {
        out.addVertex(matrix, ax, ay, az).setColor(red, green, blue, alpha);
        out.addVertex(matrix, bx, by, bz).setColor(red, green, blue, alpha);
        out.addVertex(matrix, cx, cy, cz).setColor(red, green, blue, alpha);
        out.addVertex(matrix, dx, dy, dz).setColor(red, green, blue, alpha);
    }

    public record GhostBlock(int x, int y, int z) { }
    private record Vector4fState(float red, float green, float blue, float alpha) { }
}
