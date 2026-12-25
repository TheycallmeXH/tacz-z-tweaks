package com.ztweaks.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.api.DefaultAssets;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.client.model.BedrockGunModel;
import com.tacz.guns.client.model.bedrock.BedrockCube;
import com.tacz.guns.client.model.bedrock.BedrockCubeBox;
import com.tacz.guns.client.model.bedrock.BedrockCubePerFace;
import com.tacz.guns.client.model.bedrock.BedrockPart;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;

/**
 * 实时 3D → 2D 枪械配件挂点投影（同时服务概览旋转态与 TACZ 原生特写镜头态）。
 *
 * <p>核心特性：</p>
 * <ul>
 *   <li>完整乘入 {@code RenderSystem.getProjectionMatrix() * RenderSystem.getModelViewMatrix() * poseStack}，
 *       与第一人称渲染着色器严格一致，概览旋转与特写缩放时锚点始终紧贴枪身真实骨骼；</li>
 *   <li>针对弹匣（{@code EXTENDED_MAG}）等内置网格组（{@code mag_standard / mag_extended_1..3 / magazine}），
 *       不再直接投影往往留在世界原点的 Blockbench 空组枢轴，而是预计算当前生效弹匣子树所有
 *       {@link BedrockCube} 的真实 3D 包围盒中心，在任意枪包与任意视角下锚点都稳落弹匣正中；</li>
 *   <li>保留真实未裁剪屏幕坐标 {@code rawX / rawY}，便于 UI 在特写镜下精准判断视口可见性与平滑裁切。</li>
 * </ul>
 */
public final class AttachmentAnchors {

    public record ScreenPoint(float x, float y, float rawX, float rawY, boolean projected) {
        /** 真实投影点是否落在指定 3D 可视区域内（不越出画面、不落到右侧抽屉背后）。 */
        public boolean inside(float left, float top, float right, float bottom) {
            if (!projected) {
                return true;
            }
            return rawX >= left && rawX <= right && rawY >= top && rawY <= bottom;
        }
    }

    /** 骨骼路径 + 该骨骼局部空间中的目标点（空定位骨骼为 0,0,0；弹匣网格组为实际方块包围盒中心）。 */
    private record AnchorTarget(List<BedrockPart> path, float localX, float localY, float localZ) {
        static AnchorTarget pivot(List<BedrockPart> path) {
            return new AnchorTarget(path, 0f, 0f, 0f);
        }
    }

    private static final long STALE_NANOS = 500_000_000L;

    @Nullable
    private static BedrockGunModel cachedModel;
    private static final EnumMap<AttachmentType, AnchorTarget> TARGETS = new EnumMap<>(AttachmentType.class);
    /** 弹匣分级目标：0=standard, 1=extended_1, 2=extended_2, 3=extended_3。 */
    private static final AnchorTarget[] MAG_LEVEL_TARGETS = new AnchorTarget[4];
    @Nullable
    private static AnchorTarget magFallbackTarget;
    @Nullable
    private static List<BedrockPart> rootPath;

    private static final float[] NORM_U = new float[AttachmentType.values().length];
    private static final float[] NORM_V = new float[AttachmentType.values().length];
    private static final boolean[] VALID = new boolean[AttachmentType.values().length];
    private static float rootU = 0.5f;
    private static float rootV = 0.52f;
    private static boolean rootValid = false;
    private static long lastCaptureNanos = 0L;

    private static final Vector4f SCRATCH_VEC = new Vector4f();
    private static final Matrix4f SCRATCH_PROJ_MV = new Matrix4f();

    private AttachmentAnchors() {
    }

    public static void clear() {
        cachedModel = null;
        TARGETS.clear();
        for (int i = 0; i < MAG_LEVEL_TARGETS.length; i++) {
            MAG_LEVEL_TARGETS[i] = null;
        }
        magFallbackTarget = null;
        rootPath = null;
        for (int i = 0; i < VALID.length; i++) {
            VALID[i] = false;
        }
        rootValid = false;
        lastCaptureNanos = 0L;
    }

    public static void capture(PoseStack poseStack, BedrockGunModel model) {
        if (!(Minecraft.getInstance().screen instanceof ZtRefitScreen)) {
            return;
        }
        if (model != cachedModel) {
            rebuildPaths(model);
            cachedModel = model;
        }
        SCRATCH_PROJ_MV.set(RenderSystem.getProjectionMatrix()).mul(RenderSystem.getModelViewMatrix());

        rootValid = false;
        if (rootPath != null && !rootPath.isEmpty() && projectTarget(poseStack, AnchorTarget.pivot(rootPath))) {
            float u = SCRATCH_VEC.x;
            float v = SCRATCH_VEC.y;
            if (u >= -0.35f && u <= 1.35f && v >= -0.35f && v <= 1.35f) {
                rootU = clamp(u, 0.1f, 0.9f);
                rootV = clamp(v, 0.2f, 0.85f);
                rootValid = true;
            }
        }

        int activeMagLevel = resolveCurrentMagLevel();

        for (AttachmentType type : AttachmentType.values()) {
            if (type == AttachmentType.NONE) {
                continue;
            }
            int idx = type.ordinal();
            AnchorTarget target = type == AttachmentType.EXTENDED_MAG
                    ? selectMagTarget(activeMagLevel)
                    : TARGETS.get(type);
            if (target == null || target.path().isEmpty()) {
                VALID[idx] = false;
                continue;
            }
            if (projectTarget(poseStack, target)) {
                NORM_U[idx] = SCRATCH_VEC.x;
                NORM_V[idx] = SCRATCH_VEC.y;
                VALID[idx] = true;
            } else {
                // 位于相机近平面背后时标记不可见（不把背后骨骼乱投影到画面内）
                VALID[idx] = false;
            }
        }
        lastCaptureNanos = System.nanoTime();
    }

    @Nullable
    private static AnchorTarget selectMagTarget(int level) {
        // 如果枪包显式提供了空的 extended_mag_pos 定位骨骼，优先用它
        AnchorTarget explicit = TARGETS.get(AttachmentType.EXTENDED_MAG);
        if (explicit != null) {
            return explicit;
        }
        int clamped = Math.max(0, Math.min(MAG_LEVEL_TARGETS.length - 1, level));
        if (MAG_LEVEL_TARGETS[clamped] != null) {
            return MAG_LEVEL_TARGETS[clamped];
        }
        for (AnchorTarget candidate : MAG_LEVEL_TARGETS) {
            if (candidate != null) {
                return candidate;
            }
        }
        return magFallbackTarget;
    }

    /** 读取当前正在渲染的武器（含悬停虚拟预览）的扩容弹匣等级 0..3。 */
    private static int resolveCurrentMagLevel() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return 0;
        }
        ItemStack gun = VirtualAssembly.previewStack(player.getMainHandItem());
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            return 0;
        }
        ResourceLocation magId = iGun.getAttachmentId(gun, AttachmentType.EXTENDED_MAG);
        if (magId == null || DefaultAssets.EMPTY_ATTACHMENT_ID.equals(magId)) {
            return 0;
        }
        return TimelessAPI.getClientAttachmentIndex(magId)
                .map(idx -> idx.getData().getExtendedMagLevel())
                .orElse(0);
    }

    private static boolean projectTarget(PoseStack poseStack, AnchorTarget target) {
        poseStack.pushPose();
        List<BedrockPart> path = target.path();
        for (int i = 0; i < path.size(); i++) {
            path.get(i).translateAndRotateAndScale(poseStack);
        }
        Matrix4f modelMat = poseStack.last().pose();
        SCRATCH_VEC.set(target.localX(), target.localY(), target.localZ(), 1f);
        modelMat.transform(SCRATCH_VEC);
        poseStack.popPose();

        SCRATCH_PROJ_MV.transform(SCRATCH_VEC);
        if (SCRATCH_VEC.w <= 0.08f) {
            return false;
        }
        float u = (SCRATCH_VEC.x / SCRATCH_VEC.w) * 0.5f + 0.5f;
        float v = 0.5f - (SCRATCH_VEC.y / SCRATCH_VEC.w) * 0.5f;
        if (!Float.isFinite(u) || !Float.isFinite(v)) {
            return false;
        }
        SCRATCH_VEC.x = u;
        SCRATCH_VEC.y = v;
        return true;
    }

    /** 获取某槽位的实时屏幕锚点（同时保留未裁剪 rawX/rawY 与边界夹取 x/y）。 */
    public static ScreenPoint get(AttachmentType type, int screenW, int screenH) {
        int idx = type.ordinal();
        boolean fresh = (System.nanoTime() - lastCaptureNanos) < STALE_NANOS;
        if (fresh && VALID[idx]) {
            float rawX = NORM_U[idx] * screenW;
            float rawY = NORM_V[idx] * screenH;
            float x = clamp(rawX, 8f, screenW - 8f);
            float y = clamp(rawY, 24f, screenH - 12f);
            return new ScreenPoint(x, y, rawX, rawY, true);
        }
        float cx = (fresh && rootValid ? rootU : 0.48f) * screenW;
        float cy = (fresh && rootValid ? rootV : 0.52f) * screenH;
        float fx;
        float fy;
        switch (type) {
            case MUZZLE -> {
                fx = Math.max(16f, cx - screenW * 0.26f);
                fy = cy - screenH * 0.02f;
            }
            case LASER -> {
                fx = cx - screenW * 0.14f;
                fy = cy - screenH * 0.04f;
            }
            case GRIP -> {
                fx = cx - screenW * 0.11f;
                fy = cy + screenH * 0.05f;
            }
            case SCOPE -> {
                fx = cx + screenW * 0.02f;
                fy = cy - screenH * 0.07f;
            }
            case EXTENDED_MAG -> {
                fx = cx + screenW * 0.03f;
                fy = cy + screenH * 0.09f;
            }
            case STOCK -> {
                fx = Math.min(screenW - 16f, cx + screenW * 0.24f);
                fy = cy;
            }
            default -> {
                fx = cx;
                fy = cy;
            }
        }
        return new ScreenPoint(fx, fy, fx, fy, false);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void rebuildPaths(BedrockGunModel model) {
        TARGETS.clear();
        for (int i = 0; i < MAG_LEVEL_TARGETS.length; i++) {
            MAG_LEVEL_TARGETS[i] = null;
        }
        magFallbackTarget = null;

        rootPath = pathOf(model.getRootNode());
        putPivot(AttachmentType.SCOPE, firstNonEmpty(
                pathOf(realNode(model, "scope_pos")),
                model.getScopePosPath()));
        putPivot(AttachmentType.MUZZLE, firstNonEmpty(
                pathOf(realNode(model, "muzzle_pos")),
                model.getMuzzleFlashPosPath(),
                pathOf(realNode(model, "muzzle_flash"))));
        putPivot(AttachmentType.STOCK, pathOf(realNode(model, "stock_pos")));
        putPivot(AttachmentType.GRIP, pathOf(realNode(model, "grip_pos")));
        putPivot(AttachmentType.LASER, pathOf(realNode(model, "laser_pos")));

        // 弹匣挂点：必须用 realNode 过滤掉 BedrockAnimatedModel.setFunctionalRenderer 为不存在的
        // "extended_mag_pos" 自动创建的无父节点空 FunctionalBedrockPart(0,0,0)！
        // 只有 geo.json 中真正存在且无方块的空定位骨骼 extended_mag_pos 才取枢轴；
        // 绝大多数枪包使用内置网格组（mag_standard / mag_extended_1..3 / magazine），按真实方块包围盒求中心！
        BedrockPart explicitMagPos = realNode(model, "extended_mag_pos");
        if (explicitMagPos != null && !hasAnyCube(explicitMagPos, 0)) {
            putPivot(AttachmentType.EXTENDED_MAG, pathOf(explicitMagPos));
            return;
        }

        MAG_LEVEL_TARGETS[0] = buildMeshCentroidTarget(realNode(model, "mag_standard"));
        MAG_LEVEL_TARGETS[1] = buildMeshCentroidTarget(realNode(model, "mag_extended_1"));
        MAG_LEVEL_TARGETS[2] = buildMeshCentroidTarget(realNode(model, "mag_extended_2"));
        MAG_LEVEL_TARGETS[3] = buildMeshCentroidTarget(realNode(model, "mag_extended_3"));

        magFallbackTarget = firstNonNull(
                buildMeshCentroidTarget(realNode(model, "magazine")),
                buildMeshCentroidTarget(realNode(model, "mag")),
                buildMeshCentroidTarget(realNode(model, "bullet_in_mag")),
                pivotTarget(realNode(model, "magazine")),
                pivotTarget(realNode(model, "mag_standard")),
                pivotTarget(realNode(model, "mag")),
                pivotTarget(realNode(model, "bullet_in_mag")));
    }

    /**
     * 仅返回真正存在于枪械 geo.json 骨架树中的 {@link BedrockPart}。
     *
     * <p>TACZ 的 {@code BedrockAnimatedModel.setFunctionalRenderer} 会对所有 {@code <type>_pos}
     * 名称（含绝大多数枪械并不存在的 {@code extended_mag_pos}）自动塞入一个无父节点、坐标为
     * {@code (0,0,0)} 的占位 {@code FunctionalBedrockPart}；用 {@code model.getBone(name)} 与父链校验
     * 可彻底排除这类幽灵占位节点。</p>
     */
    @Nullable
    private static BedrockPart realNode(BedrockGunModel model, String name) {
        if (model.getBone(name) == null) {
            return null;
        }
        BedrockPart part = model.getNode(name);
        if (part == null) {
            return null;
        }
        if (part.getParent() == null && part != model.getRootNode()) {
            return null;
        }
        return part;
    }

    /**
     * 计算指定 {@link BedrockPart} 子树内所有实际方块（{@link BedrockCube}）在节点局部空间中的
     * 3D 包围盒几何中心（单位：方块/米，已除以 16），彻底免疫 Blockbench 组枢轴位于原点或悬空的问题。
     */
    @Nullable
    private static AnchorTarget buildMeshCentroidTarget(@Nullable BedrockPart node) {
        if (node == null) {
            return null;
        }
        List<BedrockPart> path = pathOf(node);
        if (path == null || path.isEmpty()) {
            return null;
        }
        float[] bounds = new float[]{
                Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY
        };
        PoseStack localStack = new PoseStack();
        Vector3f tmpMin = new Vector3f();
        Vector3f tmpMax = new Vector3f();
        accumulateSubtreeBounds(node, localStack, true, bounds, tmpMin, tmpMax, 0);
        if (!Float.isFinite(bounds[0]) || !Float.isFinite(bounds[3])) {
            return null;
        }
        float cx = (bounds[0] + bounds[3]) * 0.5f;
        float cy = (bounds[1] + bounds[4]) * 0.5f;
        float cz = (bounds[2] + bounds[5]) * 0.5f;
        return new AnchorTarget(path, cx, cy, cz);
    }

    private static void accumulateSubtreeBounds(BedrockPart part, PoseStack localStack, boolean isRoot,
                                                float[] bounds, Vector3f tmpMin, Vector3f tmpMax, int depth) {
        if (depth > 24) {
            return;
        }
        if (!isRoot) {
            localStack.pushPose();
            part.translateAndRotateAndScale(localStack);
        }
        Matrix4f mat = localStack.last().pose();
        if (part.cubes != null && !part.cubes.isEmpty()) {
            for (int i = 0; i < part.cubes.size(); i++) {
                BedrockCube cube = part.cubes.get(i);
                float minX;
                float minY;
                float minZ;
                float maxX;
                float maxY;
                float maxZ;
                if (cube instanceof BedrockCubeBox box) {
                    minX = box.minX / 16f;
                    minY = box.minY / 16f;
                    minZ = box.minZ / 16f;
                    maxX = box.maxX / 16f;
                    maxY = box.maxY / 16f;
                    maxZ = box.maxZ / 16f;
                } else if (cube instanceof BedrockCubePerFace perFace) {
                    minX = perFace.minX / 16f;
                    minY = perFace.minY / 16f;
                    minZ = perFace.minZ / 16f;
                    maxX = perFace.maxX / 16f;
                    maxY = perFace.maxY / 16f;
                    maxZ = perFace.maxZ / 16f;
                } else {
                    continue;
                }
                mat.transformAab(minX, minY, minZ, maxX, maxY, maxZ, tmpMin, tmpMax);
                if (tmpMin.x < bounds[0]) bounds[0] = tmpMin.x;
                if (tmpMin.y < bounds[1]) bounds[1] = tmpMin.y;
                if (tmpMin.z < bounds[2]) bounds[2] = tmpMin.z;
                if (tmpMax.x > bounds[3]) bounds[3] = tmpMax.x;
                if (tmpMax.y > bounds[4]) bounds[4] = tmpMax.y;
                if (tmpMax.z > bounds[5]) bounds[5] = tmpMax.z;
            }
        }
        if (part.children != null && !part.children.isEmpty()) {
            for (int i = 0; i < part.children.size(); i++) {
                BedrockPart child = part.children.get(i);
                if (child != null) {
                    accumulateSubtreeBounds(child, localStack, false, bounds, tmpMin, tmpMax, depth + 1);
                }
            }
        }
        if (!isRoot) {
            localStack.popPose();
        }
    }

    private static boolean hasAnyCube(BedrockPart part, int depth) {
        if (depth > 24) {
            return false;
        }
        if (part.cubes != null && !part.cubes.isEmpty()) {
            return true;
        }
        if (part.children != null) {
            for (int i = 0; i < part.children.size(); i++) {
                BedrockPart child = part.children.get(i);
                if (child != null && hasAnyCube(child, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Nullable
    private static AnchorTarget pivotTarget(@Nullable BedrockPart node) {
        List<BedrockPart> path = pathOf(node);
        return (path == null || path.isEmpty()) ? null : AnchorTarget.pivot(path);
    }

    private static void putPivot(AttachmentType type, @Nullable List<BedrockPart> path) {
        if (path != null && !path.isEmpty()) {
            TARGETS.put(type, AnchorTarget.pivot(path));
        }
    }

    @SafeVarargs
    @Nullable
    private static <T> T firstNonNull(@Nullable T... candidates) {
        for (T item : candidates) {
            if (item != null) {
                return item;
            }
        }
        return null;
    }

    @SafeVarargs
    @Nullable
    private static List<BedrockPart> firstNonEmpty(@Nullable List<BedrockPart>... candidates) {
        for (List<BedrockPart> list : candidates) {
            if (list != null && !list.isEmpty()) {
                return list;
            }
        }
        return null;
    }

    @Nullable
    private static List<BedrockPart> pathOf(@Nullable BedrockPart leaf) {
        if (leaf == null) {
            return null;
        }
        List<BedrockPart> path = new ArrayList<>();
        BedrockPart current = leaf;
        int guard = 0;
        while (current != null && guard++ < 64) {
            path.add(current);
            current = current.getParent();
        }
        Collections.reverse(path);
        return path;
    }
}
