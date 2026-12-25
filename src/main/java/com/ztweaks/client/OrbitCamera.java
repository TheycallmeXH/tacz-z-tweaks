package com.ztweaks.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.ztweaks.config.ZtConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;

/**
 * 模型级轨道相机：
 * <ul>
 *   <li><b>概览态（未选中槽位）</b>：默认以 {@link #OVERVIEW_ZOOM} 略微拉远让长步枪首尾完整入镜，
 *       支持左键旋转、右键平移、滚轮缩放自由审视武器，按 R 或中键平滑复位；</li>
 *   <li><b>特写改装态（选中任意槽位）</b>：交由 TACZ 原生 {@code RefitTransform} 平滑切至该配件的固定特写视角，
 *       同时自动把用户手动拖拽偏移归零并温和左移避让右侧抽屉，锁定特写视角不跑偏。</li>
 * </ul>
 */
public final class OrbitCamera {

    public static final float DEFAULT_YAW = 0f;
    public static final float DEFAULT_ROLL = 0f;
    /** 概览默认缩放：适度拉远至约 86% 尺寸，长步枪首尾完整入镜。 */
    public static final float OVERVIEW_ZOOM = 1.16f;
    /** 特写改装态基础缩放：1.0 与 TACZ 各枪包手工调校的配件特写镜头完全契合。 */
    public static final float CLOSEUP_ZOOM = 1.0f;

    private static float yaw = DEFAULT_YAW;
    private static float roll = DEFAULT_ROLL;
    private static float zoom = OVERVIEW_ZOOM;
    private static float offsetX = 0f;
    private static float offsetY = 0f;

    /** 右侧抽屉展开时附带的视图空间避让左移（0 = 概览居中，负值 = 向左微移避让抽屉）。 */
    private static float drawerShiftX = 0f;
    /** 是否处于固定配件特写模式（为 true 时锁定旋转/平移，避免破坏特写构图）。 */
    private static boolean closeupLocked = false;

    /** 平滑归位动画（220ms cubic ease-out）。 */
    private static final long RESET_DURATION_NS = 220_000_000L;
    private static boolean resetting = false;
    private static long resetStartNs = 0L;
    private static float resetFromYaw;
    private static float resetFromRoll;
    private static float resetFromZoom;
    private static float resetFromX;
    private static float resetFromY;
    private static float resetTargetZoom = OVERVIEW_ZOOM;

    private static final float PAN_LIMIT = 2.5f;
    private static boolean enabled = true;
    private static int applyCount = 0;
    private static float lastPivotX = 0f;
    private static float lastPivotY = 0f;

    private static final Matrix4f SCRATCH_CAM = new Matrix4f();
    private static final Matrix4f SCRATCH_PIVOT = new Matrix4f();
    private static final Matrix4f SCRATCH_PAN = new Matrix4f();

    private OrbitCamera() {
    }

    public static boolean active() {
        return ZtConfig.ORBIT_CAMERA.get() && enabled
                && Minecraft.getInstance().screen instanceof ZtRefitScreen;
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void toggle() {
        enabled = !enabled;
    }

    public static boolean isCloseupLocked() {
        return closeupLocked;
    }

    public static int applyCount() {
        return applyCount;
    }

    public static float lastPivotX() {
        return lastPivotX;
    }

    public static float lastPivotY() {
        return lastPivotY;
    }

    public static float yaw() {
        return yaw;
    }

    public static float roll() {
        return roll;
    }

    public static float zoom() {
        return zoom;
    }

    public static float offsetX() {
        return offsetX;
    }

    public static float offsetY() {
        return offsetY;
    }

    /** 设置右侧抽屉展开带来的轻微左移避让。 */
    public static void setDrawerShiftX(float shiftX) {
        drawerShiftX = shiftX;
    }

    /** 切换是否进入固定配件特写模式：进入/退出时平滑归位到对应标准缩放与零偏转。 */
    public static void setCloseupLocked(boolean locked) {
        if (closeupLocked == locked) {
            return;
        }
        closeupLocked = locked;
        smoothResetTo(locked ? CLOSEUP_ZOOM : OVERVIEW_ZOOM);
    }

    /** 当前是否偏离概览/特写默认视角（用于显示「复位视角」按钮）。 */
    public static boolean isDisplaced() {
        if (closeupLocked || !ZtConfig.ORBIT_CAMERA.get() || !enabled) {
            return false;
        }
        return Math.abs(Mth.wrapDegrees(yaw)) > 1.2f
                || Math.abs(Mth.wrapDegrees(roll)) > 1.2f
                || Math.abs(offsetX) > 0.02f
                || Math.abs(offsetY) > 0.02f
                || Math.abs(zoom - OVERVIEW_ZOOM) > 0.04f;
    }

    public static void rotateRoll(float degrees) {
        if (closeupLocked) {
            return;
        }
        resetting = false;
        roll = Mth.wrapDegrees(roll + degrees);
    }

    public static void rotateY(float degrees) {
        if (closeupLocked) {
            return;
        }
        resetting = false;
        yaw = Mth.wrapDegrees(yaw + degrees);
    }

    public static void pan(float dx, float dy) {
        if (closeupLocked) {
            return;
        }
        resetting = false;
        offsetX = clamp(offsetX + dx);
        offsetY = clamp(offsetY + dy);
    }

    private static float clamp(float value) {
        return Math.max(-PAN_LIMIT, Math.min(PAN_LIMIT, value));
    }

    public static void addZoom(float delta) {
        if (closeupLocked) {
            return;
        }
        resetting = false;
        zoom = Math.max(0.45f, Math.min(2.8f, zoom + delta));
    }

    /** 立即复位到概览标准视角。 */
    public static void reset() {
        resetting = false;
        closeupLocked = false;
        yaw = DEFAULT_YAW;
        roll = DEFAULT_ROLL;
        zoom = OVERVIEW_ZOOM;
        offsetX = 0f;
        offsetY = 0f;
        drawerShiftX = 0f;
    }

    /** 平滑归位到当前模式的默认视角（概览或特写）。 */
    public static void smoothReset() {
        smoothResetTo(closeupLocked ? CLOSEUP_ZOOM : OVERVIEW_ZOOM);
    }

    private static void smoothResetTo(float targetZoom) {
        if (ZtConfig.MOTION.get() == ZtConfig.Motion.OFF) {
            resetting = false;
            yaw = DEFAULT_YAW;
            roll = DEFAULT_ROLL;
            zoom = targetZoom;
            offsetX = 0f;
            offsetY = 0f;
            return;
        }
        resetFromYaw = Mth.wrapDegrees(yaw);
        resetFromRoll = Mth.wrapDegrees(roll);
        resetFromZoom = zoom;
        resetFromX = offsetX;
        resetFromY = offsetY;
        resetTargetZoom = targetZoom;
        resetStartNs = System.nanoTime();
        resetting = true;
    }

    /** 每帧推进平滑归位插值。 */
    public static void tickAnimation() {
        if (!resetting) {
            return;
        }
        float t = Math.min(1f, (System.nanoTime() - resetStartNs) / (float) RESET_DURATION_NS);
        float eased = 1f - (1f - t) * (1f - t) * (1f - t);
        yaw = Mth.lerp(eased, resetFromYaw, DEFAULT_YAW);
        roll = Mth.lerp(eased, resetFromRoll, DEFAULT_ROLL);
        zoom = Mth.lerp(eased, resetFromZoom, resetTargetZoom);
        offsetX = Mth.lerp(eased, resetFromX, 0f);
        offsetY = Mth.lerp(eased, resetFromY, 0f);
        if (t >= 1f) {
            resetting = false;
            yaw = DEFAULT_YAW;
            roll = DEFAULT_ROLL;
            zoom = resetTargetZoom;
            offsetX = 0f;
            offsetY = 0f;
        }
    }

    public static void applyTo(PoseStack poseStack, float pivotX, float pivotY) {
        if (!active()) {
            return;
        }
        tickAnimation();
        applyCount++;
        lastPivotX = pivotX;
        lastPivotY = pivotY;
        float scale = 1f / Math.max(zoom, 0.05f);
        SCRATCH_CAM.identity()
                .rotateY((float) Math.toRadians(yaw))
                .rotateZ((float) Math.toRadians(roll))
                .scale(scale, scale, scale);
        if (pivotX != 0f || pivotY != 0f) {
            SCRATCH_PIVOT.identity()
                    .translate(pivotX, pivotY, 0f)
                    .mul(SCRATCH_CAM)
                    .translate(-pivotX, -pivotY, 0f);
            poseStack.mulPoseMatrix(SCRATCH_PIVOT);
        } else {
            poseStack.mulPoseMatrix(SCRATCH_CAM);
        }
        float totalX = offsetX + drawerShiftX;
        if (totalX != 0f || offsetY != 0f) {
            Matrix4f pose = poseStack.last().pose();
            SCRATCH_PAN.identity().translate(totalX, offsetY, 0f).mul(pose);
            pose.set(SCRATCH_PAN);
        }
    }
}
