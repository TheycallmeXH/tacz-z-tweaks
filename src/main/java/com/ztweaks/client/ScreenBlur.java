package com.ztweaks.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

/**
 * 纯 GPU 多级金字塔高斯模糊（零 {@code glReadPixels} 回读、零自定义 GLSL 冲突）：
 *
 * <ul>
 *   <li><b>3D 枪械背后世界景深虚化（{@link #blurWorldInPlace}）</b>：在第一人称主手枪械渲染前，
 *       将刚绘完的世界场景经 {@code main → 1/3 → 1/6 → 1/12 → 1/6 → 1/3 → main} 渐进双线性金字塔滤波，
 *       呈现类似《逃离塔科夫》改装界面的柔和景深虚化，随后 TACZ 3D 枪械锐利地绘制在虚化背景之上；
 *       仅在当前绑定 FBO 确为 {@code mainRenderTarget} 时执行，自动兼容 Oculus/Iris 光影管线；</li>
 *   <li><b>半透明 UI 面板毛玻璃（{@link #update}）</b>：在枪械渲染完成后捕获最终画面，
 *       经三级降采样 + 一级回升平滑后暴露给 {@link ZtUi#blurBackdrop} 做 5 点梅花形高斯多采样，
 *       使属性面板、配件抽屉、预设管理器与浮动槽位卡均具备细腻无锯齿的磨砂玻璃质感。</li>
 * </ul>
 */
public final class ScreenBlur {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ResourceLocation TEXTURE_ID =
            new ResourceLocation("z_tweaks", "dynamic/glass_blur");
    /** 纯 GPU blit 耗时极低，每帧同步更新，转枪与抽屉滑动时无拖影延迟。 */
    private static final int INTERVAL = 1;

    private int mid1Framebuffer = -1;
    private int mid1Texture = -1;
    private int mid1Width;
    private int mid1Height;

    private int mid2Framebuffer = -1;
    private int mid2Texture = -1;
    private int mid2Width;
    private int mid2Height;

    private int framebuffer = -1;
    private int framebufferTexture = -1;
    private int frameWidth;
    private int frameHeight;
    private int blurWidth;
    private int blurHeight;
    private float cachedStrength = -1f;
    private int screenWidth;
    private int screenHeight;
    private int frameCounter;

    private FboTextureWrapper textureWrapper;
    private boolean ready;
    private boolean disabled;

    /**
     * 在主手 3D 枪械绘制前对当前世界主帧缓冲做一次纯 GPU 金字塔高斯虚化（只动颜色缓冲，不碰深度缓冲）。
     */
    public void blurWorldInPlace(Minecraft minecraft, float strength) {
        if (disabled) {
            return;
        }
        RenderTarget main = minecraft.getMainRenderTarget();
        if (main == null || main.width <= 0 || main.height <= 0) {
            return;
        }
        // 光影开启时 RenderHandEvent 期间绑定的是光影自身的 gbuffer FBO，而非 mainRenderTarget，直接跳过保安全
        int currentDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (currentDraw != main.frameBufferId) {
            return;
        }
        if (framebuffer == -1
                || main.width != frameWidth
                || main.height != frameHeight
                || Math.abs(strength - cachedStrength) > 0.01f) {
            int guiW = Math.max(1, minecraft.getWindow().getGuiScaledWidth());
            int guiH = Math.max(1, minecraft.getWindow().getGuiScaledHeight());
            rebuild(minecraft, main, guiW, guiH, strength);
        }
        if (framebuffer == -1 || mid1Framebuffer == -1 || mid2Framebuffer == -1) {
            return;
        }

        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int previousReadBuf = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        boolean scissorWasEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        if (scissorWasEnabled) {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }

        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // drain
        }

        // 渐进降采样：main → mid1 → mid2 → blur（保持原始朝向不翻转）
        blitColor(main.frameBufferId, mid1Framebuffer, main.width, main.height, mid1Width, mid1Height, false);
        blitColor(mid1Framebuffer, mid2Framebuffer, mid1Width, mid1Height, mid2Width, mid2Height, false);
        blitColor(mid2Framebuffer, framebuffer, mid2Width, mid2Height, blurWidth, blurHeight, false);

        // 渐进平滑升采样：blur → mid2 → mid1 → main（三级双线性重构，柔和奶油景深无块状马赛克）
        blitColor(framebuffer, mid2Framebuffer, blurWidth, blurHeight, mid2Width, mid2Height, false);
        blitColor(mid2Framebuffer, mid1Framebuffer, mid2Width, mid2Height, mid1Width, mid1Height, false);
        blitColor(mid1Framebuffer, main.frameBufferId, mid1Width, mid1Height, main.width, main.height, false);

        int err = GL11.glGetError();
        if (scissorWasEnabled) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);
        GL11.glReadBuffer(previousReadBuf);

        if (err != GL11.GL_NO_ERROR) {
            LOGGER.warn("World backdrop GPU blur failed with GL error 0x{}, disabling blur", Integer.toHexString(err));
            disabled = true;
            close();
        }
    }

    /**
     * 每帧 GUI 绘制前调用；{@code enabled} 为 false 时不采样并清空纹理引用。
     *
     * @param strength 0.1–1.0，越大降采样倍率越高、模糊半径越大
     */
    public void update(Minecraft minecraft, int guiWidth, int guiHeight, float strength, boolean enabled) {
        if (!enabled || disabled) {
            ZtUi.clearBlur();
            return;
        }
        RenderTarget main = minecraft.getMainRenderTarget();
        if (main == null || main.width <= 0 || main.height <= 0) {
            ZtUi.clearBlur();
            return;
        }
        screenWidth = Math.max(1, guiWidth);
        screenHeight = Math.max(1, guiHeight);
        if (framebuffer == -1
                || main.width != frameWidth
                || main.height != frameHeight
                || Math.abs(strength - cachedStrength) > 0.01f) {
            rebuild(minecraft, main, guiWidth, guiHeight, strength);
        }
        if (textureWrapper == null || framebuffer == -1) {
            ZtUi.clearBlur();
            return;
        }
        if (ready && frameCounter % INTERVAL != 0) {
            frameCounter++;
            ZtUi.setBlur(TEXTURE_ID, mid2Width, mid2Height, screenWidth, screenHeight);
            return;
        }
        if (!capture(main)) {
            ZtUi.clearBlur();
            return;
        }
        ready = true;
        frameCounter++;
        ZtUi.setBlur(TEXTURE_ID, mid2Width, mid2Height, screenWidth, screenHeight);
    }

    private void rebuild(Minecraft minecraft, RenderTarget main, int guiWidth, int guiHeight, float strength) {
        close();
        frameWidth = main.width;
        frameHeight = main.height;
        cachedStrength = strength;
        screenWidth = Math.max(1, guiWidth);
        screenHeight = Math.max(1, guiHeight);

        int factor = Math.max(5, Math.min(16, Math.round(5f + strength * 9f)));
        blurWidth = Math.max(72, Math.min(260, frameWidth / factor));
        blurHeight = Math.max(1, Math.round(blurWidth * (frameHeight / (float) frameWidth)));

        mid2Width = Math.max(blurWidth + 1, Math.min(frameWidth / 3, blurWidth * 2));
        mid2Height = Math.max(blurHeight + 1, Math.round(mid2Width * (frameHeight / (float) frameWidth)));

        mid1Width = Math.max(mid2Width + 1, Math.min(frameWidth / 2, mid2Width * 2));
        mid1Height = Math.max(mid2Height + 1, Math.round(mid1Width * (frameHeight / (float) frameWidth)));

        int previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);

        mid1Texture = createLinearTexture(mid1Width, mid1Height);
        mid1Framebuffer = createFramebuffer(mid1Texture);
        mid2Texture = createLinearTexture(mid2Width, mid2Height);
        mid2Framebuffer = createFramebuffer(mid2Texture);
        framebufferTexture = createLinearTexture(blurWidth, blurHeight);
        framebuffer = createFramebuffer(framebufferTexture);

        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);

        if (mid1Framebuffer == -1 || mid2Framebuffer == -1 || framebuffer == -1) {
            LOGGER.warn("Glass blur framebuffer setup failed, disabling blur");
            disabled = true;
            close();
            return;
        }

        // 将平滑回升后的 mid2Texture 注册给 TextureManager，兼顾清晰柔滑的边缘与无马赛克的渐变过渡
        TextureManager textureManager = minecraft.getTextureManager();
        textureManager.release(TEXTURE_ID);
        textureWrapper = new FboTextureWrapper(mid2Texture);
        textureManager.register(TEXTURE_ID, textureWrapper);

        frameCounter = 0;
        ready = false;
        ZtUi.clearBlur();
    }

    private static int createLinearTexture(int width, int height) {
        int tex = TextureUtil.generateTextureId();
        TextureUtil.prepareImage(tex, width, height);
        GlStateManager._bindTexture(tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._bindTexture(0);
        return tex;
    }

    private static int createFramebuffer(int colorTex) {
        int fbo = GlStateManager.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GlStateManager._glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTex, 0);
        int status = GlStateManager.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOGGER.warn("Glass blur framebuffer incomplete (status 0x{})", Integer.toHexString(status));
            GlStateManager._glDeleteFramebuffers(fbo);
            return -1;
        }
        return fbo;
    }

    private static void blitColor(int srcFbo, int dstFbo, int srcW, int srcH,
                                  int dstW, int dstH, boolean flipY) {
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dstFbo);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        int srcY0 = flipY ? srcH : 0;
        int srcY1 = flipY ? 0 : srcH;
        GlStateManager._glBlitFrameBuffer(0, srcY0, srcW, srcY1,
                0, 0, dstW, dstH, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
    }

    private boolean capture(RenderTarget main) {
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int previousReadBuf = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        boolean scissorWasEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        if (scissorWasEnabled) {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }

        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // drain
        }

        // 三级降采样（Pass 1 顺带完成 Y 轴翻转以匹配 GUI 坐标系）+ 一级平滑升采样回 mid2
        blitColor(main.frameBufferId, mid1Framebuffer, main.width, main.height, mid1Width, mid1Height, true);
        blitColor(mid1Framebuffer, mid2Framebuffer, mid1Width, mid1Height, mid2Width, mid2Height, false);
        blitColor(mid2Framebuffer, framebuffer, mid2Width, mid2Height, blurWidth, blurHeight, false);
        blitColor(framebuffer, mid2Framebuffer, blurWidth, blurHeight, mid2Width, mid2Height, false);

        int err = GL11.glGetError();
        if (scissorWasEnabled) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);
        GL11.glReadBuffer(previousReadBuf);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);

        if (err != GL11.GL_NO_ERROR) {
            LOGGER.warn("Glass blur GPU blit failed with GL error 0x{}, disabling blur", Integer.toHexString(err));
            disabled = true;
            close();
            return false;
        }
        return true;
    }

    /** 屏幕关闭 / 重建前释放纹理与 FBO；保持 GlStateManager 状态一致。 */
    public void close() {
        ZtUi.clearBlur();
        if (textureWrapper != null) {
            Minecraft.getInstance().getTextureManager().release(TEXTURE_ID);
            textureWrapper = null;
        }
        if (framebuffer != -1) {
            GlStateManager._glDeleteFramebuffers(framebuffer);
            framebuffer = -1;
        }
        if (framebufferTexture != -1) {
            TextureUtil.releaseTextureId(framebufferTexture);
            framebufferTexture = -1;
        }
        if (mid2Framebuffer != -1) {
            GlStateManager._glDeleteFramebuffers(mid2Framebuffer);
            mid2Framebuffer = -1;
        }
        if (mid2Texture != -1) {
            TextureUtil.releaseTextureId(mid2Texture);
            mid2Texture = -1;
        }
        if (mid1Framebuffer != -1) {
            GlStateManager._glDeleteFramebuffers(mid1Framebuffer);
            mid1Framebuffer = -1;
        }
        if (mid1Texture != -1) {
            TextureUtil.releaseTextureId(mid1Texture);
            mid1Texture = -1;
        }
        frameWidth = 0;
        frameHeight = 0;
        cachedStrength = -1f;
        ready = false;
        frameCounter = 0;
    }

    /** 把 FBO 颜色附件直接暴露给 {@link TextureManager}，避免 CPU 回读与二次上传。 */
    private static final class FboTextureWrapper extends AbstractTexture {
        private final int glId;

        private FboTextureWrapper(int glId) {
            this.glId = glId;
            this.id = glId;
        }

        @Override
        public int getId() {
            return glId;
        }

        @Override
        public void load(ResourceManager manager) {
            // 纹理内容由 GPU FBO blit 维护，不从资源包加载
        }

        @Override
        public void releaseId() {
            // 生命周期由 ScreenBlur.close() 统一释放，防止 TextureManager 重复 delete
        }
    }
}
