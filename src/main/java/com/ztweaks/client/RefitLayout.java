package com.ztweaks.client;

import com.ztweaks.client.ZtUi.Rect;

/**
 * 一次布局计算的结果（塔科夫图三风格布局：顶部居中标题 + 环绕 3D 枪身浮动挂点槽位 +
 * 左下紧凑条形属性面板 + 右侧按需展开的配件/增高架/变体抽屉）。
 */
public record RefitLayout(
        int width, int height,
        boolean compact,
        int pad,
        float infoScale,
        int rowH, int menuRowH, int menuSepH,
        int listHeader, int listFooter,
        int slotSize,
        Rect presetButton, Rect themeButton, Rect presetName, Rect presetSave,
        Rect statPanel, Rect statToggle,
        Rect list, Rect search, Rect sortButton,
        Rect install, Rect unload) {
}
