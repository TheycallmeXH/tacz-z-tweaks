package com.ztweaks.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.ztweaks.config.ZtConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL14;

import java.util.Locale;

/**
 * 自绘界面的调色板与绘制原语。
 *
 * <p><b>调色板是"活动值"</b>（见 ADR-0007 第 3 条）：这里的字段不是编译期常量，而是"当前主题"的
 * 一份展开，由 {@link #refresh()} 一个地方写入 —— 全项目只有它能改这些字段，其它地方一律只读。
 * 调用方 {@code import static com.ztweaks.client.ZtUi.*;} 之后按原名使用，主题化之前的调用点
 * 一行都不用改。</p>
 *
 * <p>几何参数（{@link #CORNER}、{@link #SURFACE}）也跟着主题走，但**布局**（行高、面板宽、字号、
 * 内边距）不跟 —— 那些数字同时参与绘制、裁剪与命中检测，主题化等于每个主题一套点击判定。</p>
 *
 * <p>面板与圆角都是纯像素画法，不引入任何贴图依赖；半透明由 GUI 渲染管线正常混合（GUI pass 默认
 * 开 blend）。1.20.1 的 GUI 默认不采样背景；真实玻璃模糊由 {@link ScreenBlur}（ADR-0009）
 * 提供，未启用或采样失败时退回半透明 + 高光描边 + 渐变。</p>
 */
public final class ZtUi {

    private ZtUi() {
    }

    // ------------------------------------------------------------------ 活动调色板
    // 字段名与主题化之前一致，值是当前主题的一份展开；只在 apply(...) 里写入。

    /** 面板主体（上浅下深）。 */
    public static int PANEL_TOP = 0xD2181C21;
    public static int PANEL_BOTTOM = 0xD20C0E11;
    /** 面板外描边（发丝线）与强调描边。 */
    public static int HAIRLINE = 0x38FFFFFF;
    public static int BORDER_STRONG = 0xFF353B42;
    /**
     * 强调色（选中态、标题、焦点）。默认主题的出厂值取 TACZ HUD 里标注"虚拟"备弹的 0x55FFFF ——
     * 本模组主打虚拟装配，"虚拟"用 TACZ 认的那个颜色最不违和。
     */
    public static int ACCENT = 0xFF55FFFF;
    public static int ACCENT_SOFT = 0x4055FFFF;
    /** 弹条正文那一档：强调色的提亮版（强调了当正文太刺眼）。 */
    public static int ACCENT_LIGHT = 0xFFBFF7FF;
    /** 压在强调色上的文字：按强调色亮度自动切黑 / 白。 */
    public static int ON_ACCENT = 0xFF11141A;
    /** 文字三级灰阶：正文、次要、失效。 */
    public static int TEXT = 0xFFE8E8E8;
    public static int TEXT_DIM = 0xFFA8AEB5;
    public static int TEXT_MUTED = 0xFF6E7479;
    /** Pros/Cons 的红绿语义（不随主题的调性走，只随主题的深浅微调）。 */
    public static int GOOD = 0xFF5FD96A;
    public static int BAD = 0xFFFF6E6E;
    /**
     * 不可安装（{@code Compat} 非 OK）的角标与提示文字：与"不支持的槽位"同一族的红褐，
     * 一眼是"这里不行"，而不是"次要信息"。
     */
    public static int BLOCKED = 0xFF8A5A5A;
    /** 悬停行叠加与不可用底色、滚动条槽。 */
    public static int HOVER_OVERLAY = 0x22FFFFFF;
    public static int TRACK_BG = 0x33FFFFFF;
    /** 暗色衬底（槽位底、暗角）与行间分隔线。 */
    public static int SHADOW = 0x88000000;
    public static int DIVIDER = 0x99FFFFFF;
    /** 弹层三件套：底、描边、悬停行。 */
    public static int MENU_BG = 0xF0101010;
    public static int MENU_BORDER = 0x88FFFFFF;
    public static int MENU_HOVER = 0x20FFFFFF;
    /** "当前项"标记（勾选、滚动条滑块）与悬停白条。 */
    public static int MENU_MARK = 0xAAFFFFFF;
    public static int WHITE_OVERLAY = 0x88FFFFFF;
    /** 3D 预览区的上下暗角。 */
    public static int VIGNETTE = 0x99000000;
    /** 诊断 HUD 的底衬与文字。 */
    public static int HUD_BG = 0x90000000;
    public static int HUD_TEXT = 0xFF7FE7FF;
    /** 弹条（toast）三件套。 */
    public static int TOAST_BG = 0xF0121720;
    public static int TOAST_BORDER = 0xAA55FFFF;
    public static int TOAST_TEXT = 0xFFE8E8E8;
    /** 失效槽位（枪不支持）的边框与文字。 */
    public static int BROKEN_BORDER = 0xFF3A2424;
    public static int BROKEN_TEXT = 0xFF5A3A3A;
    /** 槽位底、徽标底与按钮底、按钮激活底（浅色面板会换成压暗的那一档）。 */
    public static int SLOT_BG = 0x22000000;
    public static int BADGE_BG = 0x40000000;
    public static int BADGE_BG_ACTIVE = 0x40FFFFFF;
    /** 图标上的灰罩（行点不动）、强调色滑块、弹层滚动提示条、弹条描边。 */
    public static int ICON_DIM = 0x80000000;
    public static int ACCENT_MARK = 0xAA55FFFF;
    public static int MENU_SCROLL_HINT = 0x66000000;
    public static int TOAST_EDGE = 0xFF4A5158;
    /** 面板 / 弹出层的内侧高光与暗边、栏间软分隔线（都由主题派生，见 {@link ZtTheme}）。 */
    public static int PANEL_HIGHLIGHT = 0x14FFFFFF;
    public static int PANEL_SHADE = 0x30000000;
    public static int MENU_HIGHLIGHT = 0x18FFFFFF;
    public static int MENU_SHADE = 0x30000000;
    public static int DIVIDER_SOFT = 0x33FFFFFF;

    /** 圆角半径（0 = 直角）与面板质感。 */
    public static int CORNER = 1;
    public static ZtTheme.Surface SURFACE = ZtTheme.Surface.GRADIENT;

    private static ZtTheme current = ThemeRegistry.fallbackTheme();
    private static ThemeMetrics metrics = ThemeMetrics.DEFAULT;
    private static ThemeChrome activeChrome = ThemeChrome.DEFAULT;
    private static ThemeEffect activeEffect = ThemeEffect.NONE;
    private static ThemeBlur activeBlur = ThemeBlur.DISABLED;

    /** 当前帧的模糊纹理（由 ScreenBlur 每 N 帧更新；未就绪时 panel 走原来的半透明底）。 */
    private static ResourceLocation blurTexture;
    private static int blurTexW;
    private static int blurTexH;
    private static int blurScreenW;
    private static int blurScreenH;
    private static boolean blurReady;

    /** 当前主题（按钮显示、弹层打勾用）。 */
    public static ZtTheme theme() {
        return current;
    }

    /** 当前主题的受控布局参数（布局快照的唯一来源）。 */
    public static ThemeMetrics metrics() {
        return metrics;
    }

    /** 当前主题的装饰层（外框 / 标题 / 角饰 / 底纹 / 选中态 / 按钮面）。 */
    public static ThemeChrome chrome() {
        return activeChrome;
    }

    /** 当前主题的氛围动效定义（是否播放由动效档位与自动降级决定）。 */
    public static ThemeEffect effect() {
        return activeEffect;
    }

    /** 当前主题的毛玻璃定义；是否真正启用还要看配置与帧率降级。 */
    public static ThemeBlur blur() {
        return activeBlur;
    }

    /** ScreenBlur 每 N 帧写入一张新的模糊纹理；面板绘制时按屏幕坐标取样。 */
    public static void setBlur(ResourceLocation texture, int texW, int texH, int screenW, int screenH) {
        blurTexture = texture;
        blurTexW = texW;
        blurTexH = texH;
        blurScreenW = screenW;
        blurScreenH = screenH;
        blurReady = texture != null && texW > 0 && texH > 0 && screenW > 0 && screenH > 0;
    }

    public static void clearBlur() {
        blurReady = false;
    }

    /** 切主题过渡到中点时换主题的模糊声明（调色板仍在插值，不能走 refresh）。 */
    public static void setBlurSpec(ThemeBlur value) {
        activeBlur = value;
    }

    // 过渡期的受控写入点：切主题时按 0.5 的切换点换 chrome / effect / metrics，
    // 调色板由 ZtTheme.lerp 每帧 apply。平常只有 refresh() 写这些字段。

    public static void setChrome(ThemeChrome value) {
        activeChrome = value;
    }

    public static void setEffect(ThemeEffect value) {
        activeEffect = value;
    }

    public static void setMetrics(ThemeMetrics value) {
        metrics = value;
    }

    /** 圆角半径的别名，读起来更顺（{@code ZtUi.corner()}）。 */
    public static int corner() {
        return CORNER;
    }

    /**
     * 从配置读当前主题与自定义强调色，重算整份调色板。**唯一的写入点**：模组初始化、进改装界面、
     * 配置屏改动后各调一次。
     *
     * <p>自定义强调色只对默认主题生效（其余主题的强调色是它调性的组成部分，见 ADR-0007 第 5 条）；
     * v1 配置里只有**一个**全局的 {@code accent_rgb}，并不是"每主题一份" —— 将来真要那样，
     * 在这里按主题 id 取色即可（那时的注释与 ADR 一起改）。</p>
     */
    public static void refresh() {
        ThemeSpec spec = ThemeRegistry.resolve(ZtConfig.THEME.get());
        ZtTheme theme = spec.theme();
        metrics = spec.metrics();
        activeChrome = spec.chrome();
        activeEffect = spec.effect();
        activeBlur = spec.blur();
        // 强调色只对声明了 accent_editable 的主题生效（目前只有默认主题，见 ADR-0008）
        int override = theme.accentEditable() ? ZtConfig.THEME_ACCENT.get() : -1;
        apply(theme, override);
    }

    /** 把一套主题展开成活动调色板。{@code accentRgb} 为 -1 表示用主题的出厂强调色。 */
    public static void apply(ZtTheme theme, int accentRgb) {
        current = theme;
        int accent = accentRgb < 0 ? theme.accent() : 0xFF000000 | (accentRgb & 0xFFFFFF);
        PANEL_TOP = theme.panelTop();
        PANEL_BOTTOM = theme.panelBottom();
        HAIRLINE = theme.border();
        BORDER_STRONG = theme.surface() == ZtTheme.Surface.SOLID
                ? ZtTheme.darken(theme.border(), 0.35f) : theme.border();
        ACCENT = accent;
        ACCENT_SOFT = ZtTheme.withAlpha(accent, 0x40);
        ACCENT_LIGHT = ZtTheme.mix(accent, 0xFFFFFFFF, 0.72f);
        ON_ACCENT = theme.onAccent();
        TEXT = theme.text();
        // 次要 / 失效两档按面板深浅换算法：浅色面板上往黑里走，否则字会被洗成"跟底差不多亮"
        TEXT_DIM = theme.textDimInk();
        TEXT_MUTED = theme.textMutedInk();
        GOOD = theme.good();
        BAD = theme.bad();
        BLOCKED = theme.blockedInk();
        HOVER_OVERLAY = theme.hoverOverlay();
        TRACK_BG = theme.controlBg();
        SHADOW = theme.shadow();
        DIVIDER = theme.divider();
        MENU_BG = theme.menuBg();
        MENU_BORDER = theme.menuBorder();
        MENU_HOVER = theme.menuHover();
        MENU_MARK = theme.mark();
        WHITE_OVERLAY = theme.whiteOverlay();
        VIGNETTE = theme.vignette();
        HUD_BG = theme.hudBg();
        HUD_TEXT = theme.hudText();
        TOAST_BG = theme.toastBg();
        TOAST_BORDER = theme.toastBorder();
        TOAST_TEXT = theme.toastText();
        BROKEN_BORDER = theme.brokenBorder();
        BROKEN_TEXT = theme.brokenText();
        SLOT_BG = theme.slotBg();
        BADGE_BG = theme.badgeBg();
        BADGE_BG_ACTIVE = theme.badgeBgActive();
        ICON_DIM = theme.iconDim();
        ACCENT_MARK = theme.accentMark();
        MENU_SCROLL_HINT = theme.menuScrollHint();
        TOAST_EDGE = theme.toastEdge();
        PANEL_HIGHLIGHT = theme.panelHighlight();
        PANEL_SHADE = theme.panelShade();
        MENU_HIGHLIGHT = theme.menuHighlight();
        MENU_SHADE = theme.menuShade();
        DIVIDER_SOFT = theme.dividerSoft();
        CORNER = theme.corner();
        SURFACE = theme.surface();
    }

    /** 屏幕坐标下的轴对齐矩形。绘制与命中检测共用同一份几何，避免两边各写一套。 */
    public record Rect(int x, int y, int w, int h) {
        public boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    /**
     * 圆角矩形填充：切掉四个角。半径来自当前主题（Win 经典是 0，也就是直角）。
     * 1–2px 的切角就足够柔和，且不引入任何贴图依赖。
     */
    public static void roundedFill(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0 || (color >>> 24) == 0) {
            return;
        }
        int r = Math.max(0, Math.min(CORNER, Math.min(w, h) / 2));
        if (r == 0) {
            graphics.fill(x, y, x + w, y + h, color);
            return;
        }
        graphics.fill(x + r, y, x + w - r, y + h, color);
        graphics.fill(x, y + r, x + r, y + h - r, color);
        graphics.fill(x + w - r, y + r, x + w, y + h - r, color);
    }

    /**
     * 圆角矩形 + 纵向渐变填充：与 {@link #roundedFill} 同样缺角，左中右三块各自铺同一段渐变，
     * 拼起来看不出接缝。选中行、当前槽位这类"要一点厚度"的小矩形用它。
     */
    public static void roundedFillGradient(GuiGraphics graphics, int x, int y, int w, int h, int top, int bottom) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int r = Math.max(0, Math.min(CORNER, Math.min(w, h) / 2));
        if (r == 0) {
            graphics.fillGradient(x, y, x + w, y + h, top, bottom);
            return;
        }
        graphics.fillGradient(x + r, y, x + w - r, y + h, top, bottom);
        graphics.fillGradient(x, y + r, x + r, y + h - r, top, bottom);
        graphics.fillGradient(x + w - r, y + r, x + w, y + h - r, top, bottom);
    }

    /** 圆角描边，与 {@link #roundedFill} 配套（r=0 时画闭合直角，r>0 才切角）。 */
    public static void roundedBorder(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        if (w <= 0 || h <= 0 || (color >>> 24) == 0) {
            return;
        }
        int r = Math.max(0, Math.min(CORNER, Math.min(w, h) / 2));
        if (r == 0) {
            graphics.fill(x, y, x + w, y + 1, color);
            graphics.fill(x, y + h - 1, x + w, y + h, color);
            graphics.fill(x, y + 1, x + 1, y + h - 1, color);
            graphics.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
            return;
        }
        if (r > 1) {
            // 半径大于 1 时，角上多出来的那一小段用逐行收窄来处理，保证边框跟着圆角走。
            for (int i = 0; i < r; i++) {
                int inset = r - i;
                graphics.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
                graphics.fill(x + inset, y + h - i - 1, x + w - inset, y + h - i, color);
            }
            graphics.fill(x, y + r, x + 1, y + h - r, color);
            graphics.fill(x + w - 1, y + r, x + w, y + h - r, color);
            return;
        }
        graphics.fill(x + 1, y, x + w - 1, y + 1, color);
        graphics.fill(x + 1, y + h - 1, x + w - 1, y + h, color);
        graphics.fill(x, y + 1, x + 1, y + h - 1, color);
        graphics.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    /**
     * 面板标准外观：底色（渐变 / 纯色 / 半透明）+ 圆角 + 内侧高光与暗边 + 描边。全场统一，
     * 各处不再自己调色。
     *
     * <p>内侧那一圈是这一轮加的"厚度"：默认 / MD3 只在上下各压 1px（很淡的环境光），
     * Win 经典四面都压（上下亮、下边暗，银灰浮雕），千禧航空再加一条渐隐高光带当玻璃反光。
     * 全部是画在底色之上的像素，不碰布局、不碰命中。</p>
     */
    public static void panel(GuiGraphics graphics, int x, int y, int w, int h) {
        boolean frosted = blurReady && activeBlur.enabled() && SURFACE != ZtTheme.Surface.SOLID;
        if (SURFACE == ZtTheme.Surface.GLASS || frosted) {
            shadow(graphics, x, y, w, h);
        }
        if (frosted) {
            blurBackdrop(graphics, x, y, w, h);
        }
        if (SURFACE == ZtTheme.Surface.SOLID || PANEL_TOP == PANEL_BOTTOM) {
            roundedFill(graphics, x, y, w, h, PANEL_TOP);
        } else if (frosted) {
            // 有高斯毛玻璃底时适度压薄面板色，使模糊后的背景自然透出且文字保持高对比度
            int topAlpha = SURFACE == ZtTheme.Surface.GLASS ? 0x86 : 0x9C;
            int botAlpha = SURFACE == ZtTheme.Surface.GLASS ? 0x8C : 0xAE;
            roundedFillGradient(graphics, x, y, w, h,
                    ZtTheme.withAlpha(PANEL_TOP, topAlpha), ZtTheme.withAlpha(PANEL_BOTTOM, botAlpha));
        } else {
            // 渐变面板也按主题圆角切角：九宫格外框的圆角要能对得上，不然角上会露出方形底色
            roundedFillGradient(graphics, x, y, w, h, PANEL_TOP, PANEL_BOTTOM);
        }
        int r = Math.max(0, Math.min(CORNER, Math.min(w, h) / 2));
        if (SURFACE == ZtTheme.Surface.GLASS) {
            // 顶部一条渐隐高光带：模糊层之上再加一层反光，玻璃才有厚度
            // 高度封顶 28px —— 面板一高就整片泛白，白字会先糊掉。
            int band = Math.min(28, Math.max(4, h / 3));
            graphics.fillGradient(x + 1, y + 1, x + w - 1, y + band,
                    ZtTheme.withAlpha(0xFFFFFF, 0x26), ZtTheme.withAlpha(0xFFFFFF, 0x00));
        }
        int inset = 1 + r;
        graphics.fill(x + inset, y + 1, x + w - inset, y + 2, PANEL_HIGHLIGHT);
        graphics.fill(x + inset, y + h - 2, x + w - inset, y + h - 1, PANEL_SHADE);
        if (SURFACE == ZtTheme.Surface.SOLID) {
            graphics.fill(x + 1, y + inset, x + 2, y + h - inset, PANEL_HIGHLIGHT);
            graphics.fill(x + w - 2, y + inset, x + w - 1, y + h - inset, PANEL_SHADE);
        }
        pattern(graphics, x, y, w, h);
        frame(graphics, x, y, w, h, activeChrome.frame().panel(), activeChrome.frame().panelSlice(),
                HAIRLINE, PANEL_HIGHLIGHT, PANEL_SHADE);
        corners(graphics, x, y, w, h);
    }

    /** 当前是否已就绪可用的屏幕空间高斯毛玻璃纹理。 */
    public static boolean blurActive() {
        return blurReady && activeBlur.enabled() && SURFACE != ZtTheme.Surface.SOLID;
    }

    /**
     * 在指定矩形下方绘制真正的 5 点梅花形（Quincunx）高斯毛玻璃背景：
     * 使用精确浮点 UV 采样 {@link ScreenBlur} 预平滑的金字塔纹理，并叠加 4 个对角亚像素偏移 + 中心权重，
     * 无论是大面板还是 28×22 的小浮卡都平滑细腻、零 UV 抖动、零马赛克感。
     */
    public static void blurBackdrop(GuiGraphics graphics, int x, int y, int w, int h) {
        if (!blurReady || blurTexture == null || w <= 0 || h <= 0) {
            return;
        }
        float u0 = x / (float) blurScreenW;
        float v0 = y / (float) blurScreenH;
        float u1 = (x + w) / (float) blurScreenW;
        float v1 = (y + h) / (float) blurScreenH;
        float du = 1.25f / blurTexW;
        float dv = 1.25f / blurTexH;

        graphics.flush();
        Matrix4f mat = graphics.pose().last().pose();
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, blurTexture);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);

        // Tap 1 关闭混合直接覆写底层锐利像素（免疫主帧缓冲天空/半透像素 alpha < 1 的透穿问题）
        RenderSystem.disableBlend();
        drawBlurQuad(mat, x, y, x + w, y + h, u0 - du, v0 - dv, u1 - du, v1 - dv);

        // Tap 2..5 使用 CONSTANT_ALPHA 做 5 点梅花形等权高斯合成（1/2, 1/3, 1/4, 1/5 → 严格 5×0.2 权重）
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.CONSTANT_ALPHA,
                GlStateManager.DestFactor.ONE_MINUS_CONSTANT_ALPHA);
        GL14.glBlendColor(1f, 1f, 1f, 0.5f);
        drawBlurQuad(mat, x, y, x + w, y + h, u0 + du, v0 - dv, u1 + du, v1 - dv);
        GL14.glBlendColor(1f, 1f, 1f, 1f / 3f);
        drawBlurQuad(mat, x, y, x + w, y + h, u0 - du, v0 + dv, u1 - du, v1 + dv);
        GL14.glBlendColor(1f, 1f, 1f, 0.25f);
        drawBlurQuad(mat, x, y, x + w, y + h, u0 + du, v0 + dv, u1 + du, v1 + dv);
        GL14.glBlendColor(1f, 1f, 1f, 0.20f);
        drawBlurQuad(mat, x, y, x + w, y + h, u0, v0, u1, v1);

        GL14.glBlendColor(1f, 1f, 1f, 1f);
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
    }

    private static void drawBlurQuad(Matrix4f mat, float x0, float y0, float x1, float y1,
                                     float u0, float v0, float u1, float v1) {
        BufferBuilder buf = Tesselator.getInstance().getBuilder();
        buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        buf.vertex(mat, x0, y1, 0f).uv(u0, v1).endVertex();
        buf.vertex(mat, x1, y1, 0f).uv(u1, v1).endVertex();
        buf.vertex(mat, x1, y0, 0f).uv(u1, v0).endVertex();
        buf.vertex(mat, x0, y0, 0f).uv(u0, v0).endVertex();
        BufferUploader.drawWithShader(buf.end());
    }

    /**
     * 面板底纹：横向扫描线 / 细网格，颜色取自重主题的次要文字色，透明度由主题声明。
     * 画在内容之下、边框之上，用 scissor 裁在面板内。
     */
    private static void pattern(GuiGraphics graphics, int x, int y, int w, int h) {
        ThemeChrome.Pattern pattern = activeChrome.pattern();
        if (pattern.style() == ThemeChrome.PatternStyle.NONE || pattern.alpha() <= 0f) {
            return;
        }
        int alpha = Math.max(0, Math.min(255, Math.round(pattern.alpha() * 255f)));
        int line = ZtTheme.withAlpha(TEXT_MUTED, alpha);
        graphics.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
        if (pattern.style() == ThemeChrome.PatternStyle.SCANLINE) {
            for (int yy = y + 2; yy < y + h - 2; yy += 4) {
                graphics.fill(x + 1, yy, x + w - 1, yy + 1, line);
            }
        } else {
            for (int yy = y + 2; yy < y + h - 2; yy += 8) {
                graphics.fill(x + 1, yy, x + w - 1, yy + 1, line);
            }
            for (int xx = x + 4; xx < x + w - 2; xx += 8) {
                graphics.fill(xx, y + 1, xx + 1, y + h - 1, line);
            }
        }
        graphics.disableScissor();
    }

    /** 外框：有贴图九宫格就用贴图，否则按样式程序化绘制。 */
    private static void frame(GuiGraphics graphics, int x, int y, int w, int h,
                              ThemeChrome.FrameStyle style, ThemeChrome.NineSlice slice,
                              int border, int highlight, int shade) {
        if (slice != null) {
            graphics.blitNineSliced(slice.texture(), x, y, w, h,
                    slice.left(), slice.top(), slice.right(), slice.bottom(),
                    slice.width(), slice.height(), slice.u(), slice.v());
            return;
        }
        switch (style) {
            case NONE -> {
            }
            case BEVEL -> {
                roundedBorder(graphics, x, y, w, h, border);
                int inset = 2;
                graphics.fill(x + inset, y + inset, x + w - inset, y + inset + 1, highlight);
                graphics.fill(x + inset, y + h - inset - 1, x + w - inset, y + h - inset, shade);
                graphics.fill(x + inset, y + inset, x + inset + 1, y + h - inset, highlight);
                graphics.fill(x + w - inset - 1, y + inset, x + w - inset, y + h - inset, shade);
            }
            case DOUBLE -> {
                roundedBorder(graphics, x, y, w, h, border);
                roundedBorder(graphics, x + 2, y + 2, w - 4, h - 4, ZtTheme.withAlpha(ACCENT, 0x55));
            }
            default -> roundedBorder(graphics, x, y, w, h, border);
        }
    }

    /** 四角 L 形角标：精炼 4px 短线，克制且具军工精密仪器质感。 */
    private static void corners(GuiGraphics graphics, int x, int y, int w, int h) {
        if (activeChrome.corners().style() != ThemeChrome.CornerStyle.BRACKETS) {
            return;
        }
        int len = 4;
        int color = ZtTheme.withAlpha(ACCENT, 0xB8);
        graphics.fill(x, y, x + len, y + 1, color);
        graphics.fill(x, y, x + 1, y + len, color);
        graphics.fill(x + w - len, y, x + w, y + 1, color);
        graphics.fill(x + w - 1, y, x + w, y + len, color);
        graphics.fill(x, y + h - 1, x + len, y + h, color);
        graphics.fill(x, y + h - len, x + 1, y + h, color);
        graphics.fill(x + w - len, y + h - 1, x + w, y + h, color);
        graphics.fill(x + w - 1, y + h - len, x + w, y + h, color);
    }

    /**
     * 浮层投影：两层错位的半透明黑，让弹层 / 弹条从 3D 画面上浮起来。
     * 只画在元素背后，不占布局；画完再由调用方铺自己的底。
     */
    public static void shadow(GuiGraphics graphics, int x, int y, int w, int h) {
        roundedFill(graphics, x + 2, y + 3, w, h, 0x33000000);
        roundedFill(graphics, x + 1, y + 1, w, h, 0x1C000000);
    }

    /**
     * 弹层标准外框：投影 + {@code MENU_BG} 底 + 内侧高光/暗边 + 描边。
     *
     * <p>只负责"外框"这一层 —— 行序列、内容高、命中与逐行绘制仍留在各自的弹层里
     * （三套弹层骨架合一已确认不做，这里不碰那部分）。</p>
     */
    public static void popup(GuiGraphics graphics, int x, int y, int w, int h) {
        boolean frosted = blurActive();
        shadow(graphics, x, y, w, h);
        if (frosted) {
            blurBackdrop(graphics, x, y, w, h);
            roundedFill(graphics, x, y, w, h, ZtTheme.withAlpha(MENU_BG, 0xB4));
        } else {
            roundedFill(graphics, x, y, w, h, MENU_BG);
        }
        if (SURFACE == ZtTheme.Surface.GLASS) {
            int band = Math.min(20, Math.max(4, h / 3));
            graphics.fillGradient(x + 1, y + 1, x + w - 1, y + band,
                    ZtTheme.withAlpha(0xFFFFFF, 0x1A), ZtTheme.withAlpha(0xFFFFFF, 0x00));
        }
        int r = Math.max(0, Math.min(CORNER, Math.min(w, h) / 2));
        int inset = 1 + r;
        graphics.fill(x + inset, y + 1, x + w - inset, y + 2, MENU_HIGHLIGHT);
        graphics.fill(x + inset, y + h - 2, x + w - inset, y + h - 1, MENU_SHADE);
        if (SURFACE == ZtTheme.Surface.SOLID) {
            graphics.fill(x + 1, y + inset, x + 2, y + h - inset, MENU_HIGHLIGHT);
            graphics.fill(x + w - 2, y + inset, x + w - 1, y + h - inset, MENU_SHADE);
        }
        frame(graphics, x, y, w, h, activeChrome.frame().popup(), activeChrome.frame().popupSlice(),
                MENU_BORDER, MENU_HIGHLIGHT, MENU_SHADE);
    }

    /** 在内侧上沿压一条 1px 高光：让"预设 / 主题 / 排序"这类平面小按钮也有一点点凸起感。 */
    public static void innerBevel(GuiGraphics graphics, Rect rect, boolean raised) {
        int r = Math.max(0, Math.min(CORNER, Math.min(rect.w(), rect.h()) / 2));
        graphics.fill(rect.x() + 1 + r, rect.y() + 1, rect.x() + rect.w() - 1 - r, rect.y() + 2,
                ZtTheme.withAlpha(0xFFFFFF, raised ? 0x3A : 0x1C));
    }

    /**
     * 按钮：常态/悬停/禁用三态。禁用态压暗并去饱和 —— 直接对应"这个动作现在做不了"，
     * 而不是让玩家点了没反应。{@code primary} 是绿=确认、红=取消这套语义。
     */
    public static void button(GuiGraphics graphics, Font font, Rect rect, String label, boolean hovered,
                              boolean primary, boolean enabled) {
        int top;
        int bottom;
        int borderColor;
        int textColor;
        if (!enabled) {
            top = ZtTheme.withAlpha(PANEL_TOP, 0x80);
            bottom = ZtTheme.withAlpha(PANEL_BOTTOM, 0x80);
            borderColor = ZtTheme.withAlpha(HAIRLINE, 0x40);
            textColor = TEXT_MUTED;
        } else {
            // 绿=确认 / 红=取消是语义，但**深浅**必须跟着主题走：这十来个色值原先写死在这里，
            // 切成浅色主题后按钮还是深底（ADR-0007 第 3 条，review 也点了这一条）。
            int semantic = primary ? GOOD : BAD;
            top = current.buttonTop(semantic, hovered);
            bottom = current.buttonBottom(semantic, hovered);
            borderColor = current.buttonBorder(semantic, hovered);
            textColor = hovered ? current.buttonText() : TEXT;
        }
        int textY = rect.y() + Math.max(1, (rect.h() - font.lineHeight) / 2 + 1);
        if (buttonSlice(graphics, rect, hovered, enabled)) {
            if (enabled) {
                int semantic = primary ? GOOD : BAD;
                // 贴图按钮面保留语义色左标，确保安装（绿）/ 卸下（红）一眼可辨
                graphics.fill(rect.x() + 1, rect.y() + 2, rect.x() + 3, rect.y() + rect.h() - 2,
                        ZtTheme.withAlpha(semantic, hovered ? 0xF0 : 0xB0));
            }
            graphics.drawCenteredString(font, label, rect.x() + rect.w() / 2, textY, textColor);
            return;
        }

        ThemeChrome.ButtonStyle style = activeChrome.button().style();
        if (style == ThemeChrome.ButtonStyle.FLAT) {
            int fill = enabled && hovered ? ZtTheme.mix(top, 0xFFFFFFFF, 0.10f) : top;
            roundedFill(graphics, rect.x(), rect.y(), rect.w(), rect.h(), fill);
        } else {
            roundedFillGradient(graphics, rect.x(), rect.y(), rect.w(), rect.h(), top, bottom);
            if (enabled) {
                // 上沿一层高光 = 按键的"受光面"；悬停时更亮，配合底色变化，三态更容易分辨。
                // BEVEL 再把高光提一档，和 FLAT 拉开差别。
                int alpha = style == ThemeChrome.ButtonStyle.BEVEL
                        ? (hovered ? 0x5A : 0x38)
                        : (hovered ? 0x3C : 0x20);
                int r = Math.max(0, Math.min(CORNER, Math.min(rect.w(), rect.h()) / 2));
                graphics.fill(rect.x() + 1 + r, rect.y() + 1, rect.x() + rect.w() - 1 - r,
                        rect.y() + 2, ZtTheme.withAlpha(0xFFFFFF, alpha));
            }
        }
        roundedBorder(graphics, rect.x(), rect.y(), rect.w(), rect.h(), borderColor);
        graphics.drawCenteredString(font, label, rect.x() + rect.w() / 2, textY, textColor);
    }

    /** 按钮面贴图：三态有图就画并返回 true；没有图交给调用方的程序化路径。 */
    private static boolean buttonSlice(GuiGraphics graphics, Rect rect, boolean hovered, boolean enabled) {
        ThemeChrome.Button button = activeChrome.button();
        ThemeChrome.NineSlice face = !enabled ? button.disabled()
                : (hovered ? button.hover() : button.normal());
        if (face == null) {
            return false;
        }
        graphics.blitNineSliced(face.texture(), rect.x(), rect.y(), rect.w(), rect.h(),
                face.left(), face.top(), face.right(), face.bottom(),
                face.width(), face.height(), face.u(), face.v());
        return true;
    }

    /**
     * 中性按钮面（预设 / 主题）：有贴图就套主题的按钮面，没有就沿用原来的徽标底。
     * 只画面、不画字 —— 这两个按钮的内容是自定义的（色块 + 缩写 / 居中文本）。
     */
    public static void neutralButtonFace(GuiGraphics graphics, Rect rect, boolean hovered, boolean enabled) {
        if (buttonSlice(graphics, rect, hovered, enabled)) {
            return;
        }
        roundedFill(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                enabled && hovered ? BADGE_BG_ACTIVE : BADGE_BG);
        innerBevel(graphics, rect, enabled && hovered);
        roundedBorder(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                enabled && hovered ? WHITE_OVERLAY : HAIRLINE);
    }

    /**
     * 战术物品格（塔科夫式内凹装备格）：用于配件图标托底、槽位格等，让图标稳稳嵌在军工格子内。
     */
    public static void itemCell(GuiGraphics graphics, int x, int y, int size,
                                boolean active, boolean hovered, boolean blocked) {
        int bg = blocked ? SHADOW : (active ? ZtTheme.withAlpha(ACCENT, 0x26)
                : (hovered ? HOVER_OVERLAY : SLOT_BG));
        roundedFill(graphics, x, y, size, size, bg);
        // 内凹暗边（上/左）+ 轻微反光（下/右），营造金属装备槽深度
        graphics.fill(x + 1, y + 1, x + size - 1, y + 2, ZtTheme.withAlpha(0x000000, 0x44));
        graphics.fill(x + 1, y + 1, x + 2, y + size - 1, ZtTheme.withAlpha(0x000000, 0x30));
        int border = blocked ? BROKEN_BORDER
                : (active ? ACCENT : (hovered ? WHITE_OVERLAY : HAIRLINE));
        roundedBorder(graphics, x, y, size, size, border);
    }

    /**
     * 战术微标签（Pill）：展示口径、已装 / 外部容器 / 未解锁等状态，紧凑清晰。
     */
    public static int tacticalPill(GuiGraphics graphics, Font font, int x, int y,
                                   String text, int fg, int border) {
        int w = font.width(text) + 6;
        int h = 9;
        roundedFill(graphics, x, y, w, h, BADGE_BG);
        roundedBorder(graphics, x, y, w, h, border);
        graphics.drawString(font, text, x + 3, y + 1, fg, false);
        return w;
    }

    /**
     * 战术属性微进度条（塔科夫检视风格）：暗底槽 + 清晰填充 + 细边框。
     */
    public static void statBar(GuiGraphics graphics, int x, int y, int w, int h,
                               float ratio, int fillColor) {
        if (w <= 2 || h <= 0) {
            return;
        }
        float clamped = Math.max(0f, Math.min(1f, ratio));
        graphics.fill(x, y, x + w, y + h, TRACK_BG);
        int fillW = Math.round(w * clamped);
        if (fillW > 0) {
            graphics.fill(x, y, x + fillW, y + h, fillColor);
        }
    }

    /**
     * 主题化输入框外框：配合 {@code EditBox.setBordered(false)} 替换 MC 原版灰黑边框。
     */
    public static void inputBoxFrame(GuiGraphics graphics, Rect rect, boolean focused) {
        roundedFill(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                ZtTheme.withAlpha(PANEL_BOTTOM, 0xD8));
        graphics.fill(rect.x() + 1, rect.y() + 1, rect.x() + rect.w() - 1, rect.y() + 2,
                ZtTheme.withAlpha(0x000000, 0x48));
        roundedBorder(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                focused ? ACCENT : HAIRLINE);
    }

    /**
     * 3D 武器检视室四角微准星标：极低透明度细 L 线，勾勒塔科夫改枪检视框质感，绝不遮枪。
     */
    public static void viewportReticle(GuiGraphics graphics, int x, int y, int w, int h) {
        if (w < 64 || h < 48) {
            return;
        }
        int len = 7;
        int color = ZtTheme.withAlpha(ACCENT, 0x38);
        // 左上
        graphics.fill(x, y, x + len, y + 1, color);
        graphics.fill(x, y, x + 1, y + len, color);
        // 右上
        graphics.fill(x + w - len, y, x + w, y + 1, color);
        graphics.fill(x + w - 1, y, x + w, y + len, color);
        // 左下
        graphics.fill(x, y + h - 1, x + len, y + h, color);
        graphics.fill(x, y + h - len, x + 1, y + h, color);
        // 右下
        graphics.fill(x + w - len, y + h - 1, x + w, y + h, color);
        graphics.fill(x + w - 1, y + h - len, x + w, y + h, color);
    }

    /**
     * 任意角度细线（用于《逃离塔科夫》改装界面挂点引导线）：
     * 通过 {@link PoseStack} 旋转对齐线段方向并直接调用原版 {@link GuiGraphics#fill} 绘制，
     * 100% 复用 MC 原生 GUI 批处理与着色器状态，彻底免疫背面剔除及 Oculus/Embeddium/ModernUI 批处理冲突。
     */
    public static void drawLine(GuiGraphics graphics, float x1, float y1, float x2, float y2,
                                float thickness, int argb) {
        if ((argb >>> 24) == 0) {
            return;
        }
        float w = Math.max(1.25f, thickness);
        int alpha = (argb >>> 24) & 0xFF;
        int shadow = (alpha * 120 / 255) << 24;
        drawLineSegment(graphics, x1, y1 + 1.0f, x2, y2 + 1.0f, w + 0.5f, shadow, 0.25f);
        drawLineSegment(graphics, x1, y1, x2, y2, w, argb, 0.25f);
    }

    /**
     * 无缝两段式折线引导线：先统一画两段底影 + 拐点底影，再统一画两段前景主线 + 拐点接头补片，
     * 彻底消除折线转弯处缺口、错位或第二段暗影切穿第一段主线的问题。
     */
    public static void drawLeaderPolyline(GuiGraphics graphics,
                                          float x0, float y0, float x1, float y1, float x2, float y2,
                                          float thickness, int argb) {
        if ((argb >>> 24) == 0) {
            return;
        }
        float w = Math.max(1.25f, thickness);
        int alpha = (argb >>> 24) & 0xFF;
        int shadow = (alpha * 120 / 255) << 24;
        float capPad = w * 0.45f;

        // Pass 1：统一暗色底影
        drawLineSegment(graphics, x0, y0 + 1.0f, x1, y1 + 1.0f, w + 0.5f, shadow, capPad);
        drawLineSegment(graphics, x1, y1 + 1.0f, x2, y2 + 1.0f, w + 0.5f, shadow, capPad);
        drawJointCap(graphics, x1, y1 + 1.0f, w + 0.5f, shadow);

        // Pass 2：统一前景亮线与拐点封口
        drawLineSegment(graphics, x0, y0, x1, y1, w, argb, capPad);
        drawLineSegment(graphics, x1, y1, x2, y2, w, argb, capPad);
        drawJointCap(graphics, x1, y1, w, argb);
    }

    private static void drawLineSegment(GuiGraphics graphics, float x1, float y1, float x2, float y2,
                                        float width, int argb, float endExtend) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float len = (float) Math.hypot(dx, dy);
        if (len < 0.35f) {
            return;
        }
        float angle = (float) Math.atan2(dy, dx);
        float totalLen = len + endExtend * 2f;
        int lenPx = Math.max(1, Math.round(totalLen));
        float sx = totalLen / lenPx;

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(x1, y1, 0f);
        pose.mulPose(Axis.ZP.rotation(angle));
        pose.translate(-endExtend, -width * 0.5f, 0f);
        pose.scale(sx, width, 1f);
        graphics.fill(0, 0, lenPx, 1, argb);
        pose.popPose();
    }

    private static void drawJointCap(GuiGraphics graphics, float cx, float cy, float size, int argb) {
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx - size * 0.5f, cy - size * 0.5f, 0f);
        pose.scale(size, size, 1f);
        graphics.fill(0, 0, 1, 1, argb);
        pose.popPose();
    }

    /**
     * 塔科夫挂点目标锚点：外圈暗边 + 精炼发丝环 + 中心实心亮点（激活态叠加精密菱形外框）。
     */
    public static void drawAnchorDot(GuiGraphics graphics, int cx, int cy, int color, boolean active) {
        int a = (color >>> 24) & 0xFF;
        if (a <= 4) {
            return;
        }
        int rim = (a * 0xB8 / 255) << 24;
        if (active) {
            int ring = ZtTheme.withAlpha(color, (a * 0x88) / 255);
            graphics.fill(cx - 4, cy, cx - 3, cy + 1, ring);
            graphics.fill(cx + 4, cy, cx + 5, cy + 1, ring);
            graphics.fill(cx, cy - 4, cx + 1, cy - 3, ring);
            graphics.fill(cx, cy + 4, cx + 1, cy + 5, ring);
            graphics.fill(cx - 3, cy - 3, cx + 4, cy + 4, ZtTheme.withAlpha(color, (a * 0x36) / 255));
        } else {
            graphics.fill(cx - 2, cy - 2, cx + 3, cy + 3, ZtTheme.withAlpha(color, (a * 0x26) / 255));
        }
        graphics.fill(cx - 2, cy - 2, cx + 3, cy + 3, rim);
        graphics.fill(cx - 1, cy - 1, cx + 2, cy + 2, color);
    }

    // ------------------------------------------------------------------ 塔科夫精密程序化微图标库（像素级锐利）

    /** 顶部「武器改装」左侧 9×9 塔科夫齿轮准星徽记。 */
    public static void drawIconModdingEmblem(GuiGraphics g, int x, int y, int color) {
        int dim = ZtTheme.withAlpha(color, 0x90);
        // 8 个外齿
        g.fill(x + 4, y, x + 5, y + 2, color);
        g.fill(x + 4, y + 7, x + 5, y + 9, color);
        g.fill(x, y + 4, x + 2, y + 5, color);
        g.fill(x + 7, y + 4, x + 9, y + 5, color);
        g.fill(x + 1, y + 1, x + 2, y + 2, dim);
        g.fill(x + 7, y + 1, x + 8, y + 2, dim);
        g.fill(x + 1, y + 7, x + 2, y + 8, dim);
        g.fill(x + 7, y + 7, x + 8, y + 8, dim);
        // 内环与中芯
        g.fill(x + 2, y + 2, x + 7, y + 3, color);
        g.fill(x + 2, y + 6, x + 7, y + 7, color);
        g.fill(x + 2, y + 2, x + 3, y + 7, color);
        g.fill(x + 6, y + 2, x + 7, y + 7, color);
        g.fill(x + 4, y + 4, x + 5, y + 5, color);
    }

    /** 7×7 设置齿轮微图标（替代字体不统一的 Unicode 字符）。 */
    public static void drawIconGear(GuiGraphics g, int x, int y, int color) {
        g.fill(x + 3, y, x + 4, y + 1, color);
        g.fill(x + 3, y + 6, x + 4, y + 7, color);
        g.fill(x, y + 3, x + 1, y + 4, color);
        g.fill(x + 6, y + 3, x + 7, y + 4, color);
        g.fill(x + 1, y + 1, x + 6, y + 2, color);
        g.fill(x + 1, y + 5, x + 6, y + 6, color);
        g.fill(x + 1, y + 1, x + 2, y + 6, color);
        g.fill(x + 5, y + 1, x + 6, y + 6, color);
        g.fill(x + 3, y + 3, x + 4, y + 4, ZtTheme.withAlpha(color, 0x80));
    }

    /** 7×6 配装预设蓝图叠层微图标。 */
    public static void drawIconPresets(GuiGraphics g, int x, int y, int color) {
        int dim = ZtTheme.withAlpha(color, 0x99);
        g.fill(x + 1, y, x + 6, y + 1, color);
        g.fill(x, y + 1, x + 7, y + 2, color);
        g.fill(x + 1, y + 3, x + 6, y + 4, dim);
        g.fill(x + 1, y + 5, x + 6, y + 6, dim);
    }

    /** 5×5 像素级锐利关闭叉号 ×。 */
    public static void drawIconClose(GuiGraphics g, int x, int y, int color) {
        for (int i = 0; i < 5; i++) {
            g.fill(x + i, y + i, x + i + 1, y + i + 1, color);
            g.fill(x + 4 - i, y + i, x + 5 - i, y + i + 1, color);
        }
    }

    /** 4×7 像素级三角箭头（◀ / ▶），用于属性面板侧边拉手。 */
    public static void drawIconArrow(GuiGraphics g, int x, int y, boolean right, int color) {
        if (right) {
            g.fill(x, y, x + 1, y + 7, color);
            g.fill(x + 1, y + 1, x + 2, y + 6, color);
            g.fill(x + 2, y + 2, x + 3, y + 5, color);
            g.fill(x + 3, y + 3, x + 4, y + 4, color);
        } else {
            g.fill(x + 3, y, x + 4, y + 7, color);
            g.fill(x + 2, y + 1, x + 3, y + 6, color);
            g.fill(x + 1, y + 2, x + 2, y + 5, color);
            g.fill(x, y + 3, x + 1, y + 4, color);
        }
    }

    /** 5×5 搜索放大镜微图标。 */
    public static void drawIconSearch(GuiGraphics g, int x, int y, int color) {
        g.fill(x + 1, y, x + 3, y + 1, color);
        g.fill(x + 1, y + 3, x + 3, y + 4, color);
        g.fill(x, y + 1, x + 1, y + 3, color);
        g.fill(x + 3, y + 1, x + 4, y + 3, color);
        g.fill(x + 3, y + 3, x + 4, y + 4, color);
        g.fill(x + 4, y + 4, x + 5, y + 5, color);
    }

    /** 5×5 排序阶梯横杠微图标。 */
    public static void drawIconSort(GuiGraphics g, int x, int y, int color) {
        g.fill(x, y, x + 5, y + 1, color);
        g.fill(x, y + 2, x + 4, y + 3, color);
        g.fill(x, y + 4, x + 2, y + 5, color);
    }

    /** 5×5 安装对勾微图标。 */
    public static void drawIconCheck(GuiGraphics g, int x, int y, int color) {
        g.fill(x, y + 2, x + 1, y + 3, color);
        g.fill(x + 1, y + 3, x + 2, y + 4, color);
        g.fill(x + 2, y + 2, x + 3, y + 3, color);
        g.fill(x + 3, y + 1, x + 4, y + 2, color);
        g.fill(x + 4, y, x + 5, y + 1, color);
    }

    /** 5×5 卸下弹出微图标（⏏）。 */
    public static void drawIconEject(GuiGraphics g, int x, int y, int color) {
        g.fill(x + 2, y, x + 3, y + 1, color);
        g.fill(x + 1, y + 1, x + 4, y + 2, color);
        g.fill(x, y + 2, x + 5, y + 3, color);
        g.fill(x, y + 4, x + 5, y + 5, color);
    }

    /** 5×5 子弹弹头微图标（口径 / 弹容旁点缀）。 */
    public static void drawIconBullet(GuiGraphics g, int x, int y, int color) {
        g.fill(x + 2, y, x + 3, y + 1, color);
        g.fill(x + 1, y + 1, x + 4, y + 4, color);
        g.fill(x + 1, y + 4, x + 4, y + 5, ZtTheme.withAlpha(color, 0x99));
    }

    /** 5×5 配件槽位类型剪影微图标（瞄具准星 / 枪口消音 / 枪托 / 握把 / 镭射 / 弹匣）。 */
    public static void drawIconSlot(GuiGraphics g, int x, int y, AttachmentType type, int color) {
        switch (type) {
            case SCOPE -> {
                // 准星环
                g.fill(x + 1, y, x + 4, y + 1, color);
                g.fill(x + 1, y + 4, x + 4, y + 5, color);
                g.fill(x, y + 1, x + 1, y + 4, color);
                g.fill(x + 4, y + 1, x + 5, y + 4, color);
                g.fill(x + 2, y + 2, x + 3, y + 3, color);
            }
            case MUZZLE -> {
                // 消音器筒身 + 导气槽
                g.fill(x, y + 1, x + 5, y + 4, color);
                g.fill(x + 1, y + 2, x + 2, y + 3, 0xCC0A0C0A);
                g.fill(x + 3, y + 2, x + 4, y + 3, 0xCC0A0C0A);
            }
            case STOCK -> {
                // 战术枪托轮廓
                g.fill(x, y + 1, x + 5, y + 2, color);
                g.fill(x + 3, y + 1, x + 5, y + 5, color);
                g.fill(x + 1, y + 2, x + 3, y + 3, color);
            }
            case GRIP -> {
                // 垂直/斜握把
                g.fill(x, y, x + 5, y + 1, color);
                g.fill(x + 2, y + 1, x + 4, y + 5, color);
            }
            case LASER -> {
                // 激光盒子 + 细射束
                g.fill(x, y + 1, x + 3, y + 4, color);
                g.fill(x + 3, y + 2, x + 5, y + 3, ZtTheme.withAlpha(color, 0xAA));
            }
            case EXTENDED_MAG -> {
                // 弯弹匣轮廓
                g.fill(x + 1, y, x + 4, y + 3, color);
                g.fill(x, y + 3, x + 3, y + 5, color);
            }
            default -> g.fill(x + 1, y + 1, x + 4, y + 4, color);
        }
    }

    /** 5×5 塔科夫规格表属性微图标（按属性名语义自动匹配图三同款战术符号）。 */
    public static void drawIconStat(GuiGraphics g, int x, int y, String title, int color) {
        String s = title == null ? "" : title.toLowerCase(Locale.ROOT);
        if (s.contains("开镜") || s.contains("ads") || s.contains("aim") || s.contains("瞄") || s.contains("散布") || s.contains("精准") || s.contains("accuracy") || s.contains("inaccuracy")) {
            // 十字准星
            g.fill(x + 2, y, x + 3, y + 5, color);
            g.fill(x, y + 2, x + 5, y + 3, color);
            g.fill(x + 2, y + 2, x + 3, y + 3, 0xCC0A0C0A);
        } else if (s.contains("后坐") || s.contains("recoil") || s.contains("pitch") || s.contains("yaw")) {
            // 双向后坐箭头
            g.fill(x + 2, y, x + 3, y + 5, color);
            g.fill(x + 1, y + 1, x + 4, y + 2, color);
            g.fill(x + 1, y + 3, x + 4, y + 4, color);
        } else if (s.contains("伤害") || s.contains("damage") || s.contains("爆头") || s.contains("head")) {
            // 菱形冲击星
            g.fill(x + 2, y, x + 3, y + 5, color);
            g.fill(x + 1, y + 1, x + 4, y + 4, color);
            g.fill(x, y + 2, x + 5, y + 3, color);
        } else if (s.contains("弹速") || s.contains("speed") || s.contains("velocity") || s.contains("射速") || s.contains("rpm")) {
            // 双右疾速折箭 >>
            g.fill(x, y + 1, x + 1, y + 2, color);
            g.fill(x + 1, y + 2, x + 2, y + 3, color);
            g.fill(x, y + 3, x + 1, y + 4, color);
            g.fill(x + 3, y + 1, x + 4, y + 2, color);
            g.fill(x + 4, y + 2, x + 5, y + 3, color);
            g.fill(x + 3, y + 3, x + 4, y + 4, color);
        } else if (s.contains("护甲") || s.contains("穿") || s.contains("armor") || s.contains("pierce")) {
            // 战术盾牌
            g.fill(x, y, x + 5, y + 3, color);
            g.fill(x + 1, y + 3, x + 4, y + 4, color);
            g.fill(x + 2, y + 4, x + 3, y + 5, color);
        } else if (s.contains("重") || s.contains("weight") || s.contains("移速") || s.contains("move")) {
            // 砝码梯形
            g.fill(x + 1, y, x + 4, y + 1, color);
            g.fill(x + 1, y + 1, x + 4, y + 2, color);
            g.fill(x, y + 2, x + 5, y + 5, color);
        } else if (s.contains("射程") || s.contains("range") || s.contains("距离")) {
            // 测距标尺
            g.fill(x, y + 2, x + 5, y + 3, color);
            g.fill(x, y + 1, x + 1, y + 4, color);
            g.fill(x + 4, y + 1, x + 5, y + 4, color);
            g.fill(x + 2, y + 1, x + 3, y + 3, color);
        } else if (s.contains("弹") || s.contains("mag") || s.contains("ammo")) {
            // 弹匣/弹药
            drawIconBullet(g, x, y, color);
        } else {
            // 通用微刻度柱
            g.fill(x, y + 3, x + 1, y + 5, color);
            g.fill(x + 2, y + 1, x + 3, y + 5, color);
            g.fill(x + 4, y + 2, x + 5, y + 5, color);
        }
    }
}
