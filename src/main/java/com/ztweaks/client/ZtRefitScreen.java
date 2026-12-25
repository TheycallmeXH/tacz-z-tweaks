package com.ztweaks.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IAttachment;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.api.item.builder.AmmoItemBuilder;
import com.tacz.guns.api.item.builder.AttachmentItemBuilder;
import com.tacz.guns.api.modifier.IAttachmentModifier;
import com.tacz.guns.client.animation.screen.RefitTransform;
import com.tacz.guns.client.gui.GunRefitScreen;
import com.tacz.guns.client.gui.components.refit.GunPropertyDiagrams;
import com.tacz.guns.client.gui.components.refit.HSVSliderGroup;
import com.tacz.guns.client.resource.GunDisplayInstance;
import com.tacz.guns.client.resource.index.ClientAttachmentIndex;
import com.tacz.guns.client.resource.pojo.display.LaserConfig;
import com.tacz.guns.client.sound.SoundPlayManager;
import com.tacz.guns.network.NetworkHandler;
import com.tacz.guns.network.message.ClientMessageRefitGun;
import com.tacz.guns.network.message.ClientMessageUnloadAttachment;
import com.tacz.guns.resource.CommonAssetsManager;
import com.tacz.guns.resource.index.CommonAttachmentIndex;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.modifier.AttachmentCacheProperty;
import com.tacz.guns.resource.modifier.AttachmentPropertyManager;
import com.tacz.guns.resource.pojo.data.attachment.AttachmentData;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import com.tacz.guns.sound.SoundManager;
import com.ztweaks.config.ZtConfig;
import com.ztweaks.preset.PresetStore;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.ztweaks.client.ZtUi.*;

/**
 * 接管后的 TACZ 改装界面 ——《逃离塔科夫》武器改装（Weapon Modding）风格重构版：
 * <ul>
 *   <li><b>顶部居中标题</b>：武器改装标识 + 武器全称 / 口径 / 装配计数；</li>
 *   <li><b>3D 环绕浮动槽位 + 实时引导线</b>：基于 {@link AttachmentAnchors} 实时投影枪械骨骼挂点，
 *       以 1px 细引导线与目标锚点连向环绕枪身的暗色装备格；</li>
 *   <li><b>左下紧凑条形属性面板</b>：基于 TACZ 原生 {@link IAttachmentModifier.DiagramsData}
 *       绘制塔科夫式横条，悬停候选件时将变动属性置顶并直接在进度条上用红/绿段高亮对比，可折叠、可切换开火模式；</li>
 *   <li><b>右侧按需配件抽屉</b>：支持 TACZ 1.2.0 瞄准镜增高架（Slot Adapters）、配件变体（Variants）与
 *       原厂虚拟配件（Virtual OEM）及 3D 实时悬停预览；背包已有件高亮置顶，创造模式任选直装，
 *       完整兼容 TACZ Addon 1.x / 2.x（随意配件、解锁制与精妙背包/外部容器）。</li>
 * </ul>
 */
public class ZtRefitScreen extends GunRefitScreen {

    /** 常量槽位列表（不含 NONE），避免每帧分配 ArrayList。 */
    private static final List<AttachmentType> SLOT_TYPES = java.util.Arrays.stream(AttachmentType.values())
            .filter(t -> t != AttachmentType.NONE)
            .toList();

    /** 顶部弧线槽位顺序（对应枪身从左到右：枪口 → 镭射 → 瞄具 → 枪托）。 */
    private static final List<AttachmentType> TOP_CALLOUT_ORDER = List.of(
            AttachmentType.MUZZLE, AttachmentType.LASER, AttachmentType.SCOPE, AttachmentType.STOCK);
    /** 底部弧线槽位顺序（握把 → 弹匣）。 */
    private static final List<AttachmentType> BOTTOM_CALLOUT_ORDER = List.of(
            AttachmentType.GRIP, AttachmentType.EXTENDED_MAG);

    // ---- 语义辅助色（克制高对比军工色阶）
    private static final int OWNED_HIGHLIGHT = 0xFF52D26E;
    private static final int OWNED_ROW_TINT = 0x163EB85A;
    private static final int EXTERNAL_COLOR = 0xFF6EA5D6;
    private static final int OEM_COLOR = 0xFFA5C2D4;
    private static final int STAT_BAR_BASE = 0xFF6C96B4;
    private static final int STAT_BAR_GOOD = 0xFF4ED86A;
    private static final int STAT_BAR_BAD = 0xFFE65A54;

    // ---- 布局基准常量（精致紧凑比例，把 80%+ 视野留给 3D 武器）
    private static final int ROW_H = 17;
    private static final int LIST_W = 178;
    private static final int LIST_HEADER = 15;
    private static final int SEARCH_H = 12;
    private static final int SORT_W = 54;
    private static final int SORT_GAP = 3;
    private static final int ACTION_H = 13;
    private static final int MINI_CARD_H = 29;
    private static final int STAT_ROW_H = 10;
    private static final int STAT_HEADER_H = 15;
    private static final int STAT_HANDLE_W = 9;
    private static final long PANEL_ANIM_NS = 190_000_000L;

    // ---- 排序编码
    private static final int SORT_NAME = 0;
    private static final int SORT_MOD = 1;
    private static final int SORT_STAT_BASE = 2;

    private record SortKey(int code) {
        static final SortKey NAME = new SortKey(SORT_NAME);
        static final SortKey MOD = new SortKey(SORT_MOD);

        static SortKey stat(int index) {
            return new SortKey(SORT_STAT_BASE + index);
        }

        static SortKey of(int code) {
            return new SortKey(code);
        }

        boolean isOption() {
            return isName() || isMod() || stat() != null;
        }

        boolean isName() {
            return code == SORT_NAME;
        }

        boolean isMod() {
            return code == SORT_MOD;
        }

        @Nullable
        StatCatalog.StatDef stat() {
            int index = code - SORT_STAT_BASE;
            return index >= 0 && index < StatCatalog.SORTABLE.size() ? StatCatalog.SORTABLE.get(index) : null;
        }
    }

    private static final int MENU_W = 134;
    private static final int MENU_ROW_H = 11;
    private static final int MENU_PAD = 4;
    private static final int MENU_SEP_H = 4;
    private static final int MENU_DIR = -1;
    private static final int MENU_FILTER = -2;
    private static final int MENU_SEP = -3;
    private static final int MENU_NONE = -4;
    private static final long DOUBLE_CLICK_MS = 250L;

    private static final List<SortKey> SORT_MENU_ROWS = buildSortMenuRows();

    private static List<SortKey> buildSortMenuRows() {
        List<SortKey> rows = new ArrayList<>();
        rows.add(SortKey.NAME);
        rows.add(SortKey.MOD);
        rows.add(SortKey.of(MENU_SEP));
        for (int i = 0; i < StatCatalog.SORTABLE.size(); i++) {
            rows.add(SortKey.stat(i));
        }
        rows.add(SortKey.of(MENU_SEP));
        rows.add(SortKey.of(MENU_DIR));
        rows.add(SortKey.of(MENU_FILTER));
        return List.copyOf(rows);
    }

    // ---- 浮层 tooltip（帧末统一绘制）
    private Component pendingTooltip = null;
    private int tooltipX = 0;
    private int tooltipY = 0;

    // ---- 当前选中槽位（不再驱动 TACZ RefitTransform 乱切偏心特写镜头，始终保持塔科夫标准全身固定视角）
    private AttachmentType activeSlot = AttachmentType.NONE;
    /** 上一次展开的槽位：用于在抽屉 190ms 收起动画期间保持内容渲染不瞬间变空。 */
    private AttachmentType drawerRenderSlot = AttachmentType.NONE;

    // ---- 面板平滑展开/收起动画（0 = 收起，1 = 展开；cubic ease-out）
    private float statAnimValue = 1f;
    private float statAnimFrom = 1f;
    private float statAnimTarget = 1f;
    private long statAnimStartNs = 0L;

    private float drawerAnimValue = 0f;
    private float drawerAnimFrom = 0f;
    private float drawerAnimTarget = 0f;
    private long drawerAnimStartNs = 0L;

    // ---- 右下角复位视角快捷按钮命中矩形
    private Rect resetViewButtonRect = new Rect(0, 0, 0, 0);

    // ---- 候选列表与缓存键
    private final List<Candidate> candidates = new ArrayList<>();
    private AttachmentType cachedType = null;
    private boolean cachedLiberate;
    private boolean cachedUnlockMode;
    private boolean cachedOwnedOnly;
    private long cachedExternalSnapshotId = Long.MIN_VALUE;
    @Nullable
    private CompoundTag cachedCandidateGunTag = null;
    private int cachedInventorySig = 0;
    private int cachedFirstCreative = -1;
    private int cachedFirstBlocked = -1;
    private boolean cachedHasNoWhitelist = false;
    private int selected = 0;
    private int scroll = 0;
    private int hoveredRow = -1;

    // ---- TACZ 1.2.0 增高架 & 变体面板状态
    private List<Tacz120Compat.AdapterOption> adapterOptions = List.of();
    private List<Tacz120Compat.VariantOption> variantOptions = List.of();
    private final List<PillHit> adapterHits = new ArrayList<>();
    private final List<PillHit> variantHits = new ArrayList<>();
    @Nullable
    private Tacz120Compat.AdapterOption hoveredAdapter = null;
    @Nullable
    private Tacz120Compat.VariantOption hoveredVariant = null;
    private int subPanelHeight = 0;

    // ---- 浮动塔科夫槽位卡片几何（每帧随 3D 骨骼平滑动态排版，绘制与命中共用）
    private final List<CalloutNode> calloutNodes = new ArrayList<>();
    private final EnumMap<AttachmentType, float[]> smoothedBoxPos = new EnumMap<>(AttachmentType.class);
    private long lastCalloutFrameNs = 0L;
    /** 各槽位当前增高架短名缓存（随 buildGunInfo 更新，避免每帧查 SlotAdapterHelper）。 */
    private final EnumMap<AttachmentType, String> activeAdapterNames = new EnumMap<>(AttachmentType.class);

    // ---- 左下塔科夫条形属性面板状态
    private boolean statsCollapsed = false;
    private int statScroll = 0;
    private Rect fireModeButtonRect = new Rect(0, 0, 0, 0);
    private final List<StatBarRow> statBars = new ArrayList<>();
    private final List<String> pros = new ArrayList<>();
    private final List<String> cons = new ArrayList<>();
    private final List<String> neutral = new ArrayList<>();
    private final List<String> samples = new ArrayList<>();

    // ---- 枪械信息与预览对比缓存
    @Nullable
    private ResourceLocation gunInfoId = null;
    @Nullable
    private CompoundTag gunInfoTag = null;
    @Nullable
    private AttachmentCacheProperty cachedGunBaseCache = null;
    private String headerGunName = "";
    private String headerCaliber = "";
    private String headerGunType = "";
    private int headerInstalledCount = 0;
    private int headerAllowedCount = 0;
    private int headerAmmoCapacity = 0;
    private String headerFireMode = "";

    @Nullable
    private ResourceLocation deltaGunId = null;
    @Nullable
    private CompoundTag deltaGunTag = null;
    @Nullable
    private ResourceLocation deltaItemId = null;
    private boolean previewingCandidate = false;

    // ---- 悬停配件小卡折行缓存
    private final List<FormattedCharSequence> cachedMiniDesc = new ArrayList<>();
    @Nullable
    private String miniCardKey = null;
    private int cachedMiniWidth = -1;

    // ---- 相机 / 调试 / 主题 / 动效 / 模糊
    private boolean dragging = false;
    private int dragButton = -1;
    private boolean showNativeBars = false;
    private boolean samplesDirty = true;

    @Nullable
    private EditBox searchBox = null;
    private String searchQuery = "";
    private RefitLayout layout;
    private HSVSliderGroup laserSliders;

    private final AmbientEffects ambientEffects = new AmbientEffects();
    private final ScreenBlur screenBlur = new ScreenBlur();
    private long fpsWindowNanos;
    private int fpsFrames;
    private int lowFpsSeconds;
    private boolean motionDegraded;

    private static final long THEME_TRANSITION_MS = 180L;
    private ZtTheme transitionFrom;
    private ZtTheme transitionTo;
    private int transitionFromAccent;
    private int transitionToAccent;
    private long transitionStartNanos;
    private boolean transitionChromeSwapped;

    // ---- 排序 / 预设 / 主题弹层状态
    private SortKey sortKey = SortKey.NAME;
    private boolean sortBestFirst = true;
    private boolean onlyImproving = false;
    private boolean sortMenuOpen = false;
    private int sortMenuScroll = 0;

    private boolean presetMenuOpen = false;
    private int presetMenuScroll = 0;
    private int hoveredPresetIndex = -1;
    @Nullable
    private String deleteArmedPreset = null;
    private long deleteArmedUntil = 0L;
    private final List<PresetView> presetViews = new ArrayList<>();
    private final List<PresetStore.Preset> presets = new ArrayList<>();
    private String presetName = "";
    @Nullable
    private EditBox presetNameBox = null;
    @Nullable
    private PresetPlan pendingPlan = null;
    @Nullable
    private PresetStore.Preset pendingImport = null;
    private boolean liberateWarned = false;
    @Nullable
    private String lastPresetName = null;

    // ---- 双击判定
    private long lastRowClickTime = 0L;
    private int lastRowClickIndex = -1;
    private int lastRowClickButton = -1;
    private long lastSlotClickTime = 0L;
    @Nullable
    private AttachmentType lastSlotClickType = null;
    private int lastSlotClickButton = -1;
    private long lastPresetClickTime = 0L;
    private int lastPresetClickIndex = -1;

    // ---- 反馈弹条
    private String popup = "";
    private long popupUntil = 0;

    public ZtRefitScreen() {
        super();
        OrbitCamera.reset();
    }

    // ---------------------------------------------------------------- 生命周期

    @Override
    public void init() {
        this.clearWidgets();
        this.laserSliders = null;
        ZtUi.refresh();
        rebuildLayout();
        this.fpsWindowNanos = 0L;
        this.fpsFrames = 0;
        this.lowFpsSeconds = 0;
        this.motionDegraded = false;
        this.transitionFrom = null;
        this.transitionTo = null;
        this.transitionChromeSwapped = false;
        this.invalidateCandidates();
        this.gunInfoId = null;
        this.deltaGunId = null;
        this.sortMenuOpen = false;
        this.sortMenuScroll = 0;
        this.hoveredRow = -1;
        this.hoveredAdapter = null;
        this.hoveredVariant = null;
        this.lastRowClickTime = 0L;
        this.lastRowClickIndex = -1;
        this.lastRowClickButton = -1;
        this.miniCardKey = null;
        this.cachedMiniWidth = -1;
        this.smoothedBoxPos.clear();
        this.lastCalloutFrameNs = 0L;
        this.hoveredPresetIndex = -1;
        this.deleteArmedPreset = null;
        // 与 TACZ 原生特写镜头状态保持同步：概览态自由观察，选中槽位即保持该槽位特写视角
        activeSlot = RefitTransform.getCurrentTransformType();
        OrbitCamera.setCloseupLocked(activeSlot != AttachmentType.NONE);
        // 重建（如安装/卸下后服务端刷新）时保持当前展开/收起终态，不闪烁重播动画
        statAnimValue = statsCollapsed ? 0f : 1f;
        statAnimFrom = statAnimValue;
        statAnimTarget = statAnimValue;
        drawerAnimValue = activeSlot != AttachmentType.NONE ? 1f : 0f;
        drawerAnimFrom = drawerAnimValue;
        drawerAnimTarget = drawerAnimValue;
        drawerRenderSlot = activeSlot;
        OrbitCamera.setDrawerShiftX(0f);
        VirtualAssembly.clear();
        refreshSlotSubOptions();
        addLaserSliders();
        addSearchBox();
        if (presetMenuOpen) {
            reloadPresets();
            mountPresetNameBox();
        }
    }

    @Override
    public void onClose() {
        VirtualAssembly.clear();
        AttachmentAnchors.clear();
        OrbitCamera.setDrawerShiftX(0f);
        OrbitCamera.setCloseupLocked(false);
        super.onClose();
    }

    @Override
    public void removed() {
        screenBlur.close();
        AttachmentAnchors.clear();
        OrbitCamera.setDrawerShiftX(0f);
        OrbitCamera.setCloseupLocked(false);
        super.removed();
    }

    private void addSearchBox() {
        if (activeSlot == AttachmentType.NONE) {
            this.searchBox = null;
            return;
        }
        Rect rect = animatedSearchRect();
        EditBox box = new EditBox(this.font, rect.x() + 12, rect.y() + 2,
                Math.max(8, rect.w() - 15), Math.max(8, rect.h() - 3),
                Component.translatable("gui.z_tweaks.refit.search.hint"));
        box.setBordered(false);
        box.setTextColor(TEXT);
        box.setTextColorUneditable(TEXT_MUTED);
        box.setMaxLength(32);
        box.setValue(searchQuery);
        box.setResponder(value -> {
            searchQuery = value;
            selected = 0;
            scroll = 0;
            invalidateCandidates();
        });
        this.searchBox = box;
        addWidget(box);
    }

    private void addLaserSliders() {
        LocalPlayer player = getMinecraft().player;
        if (player == null) {
            return;
        }
        Inventory inventory = player.getInventory();
        ItemStack gun = player.getMainHandItem();
        AttachmentType current = activeSlot;
        if (current == AttachmentType.NONE) {
            TimelessAPI.getGunDisplay(gun)
                    .map(GunDisplayInstance::getLaserConfig)
                    .filter(LaserConfig::canEdit)
                    .ifPresent(config -> addLaserSliders(inventory, AttachmentType.NONE));
            return;
        }
        if (current != AttachmentType.LASER) {
            return;
        }
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            return;
        }
        ItemStack laser = iGun.getAttachment(gun, current);
        if (laser.getItem() instanceof IAttachment attachment) {
            TimelessAPI.getClientAttachmentIndex(attachment.getAttachmentId(laser))
                    .map(ClientAttachmentIndex::getLaserConfig)
                    .filter(LaserConfig::canEdit)
                    .ifPresent(config -> addLaserSliders(inventory, current));
        }
    }

    private void addLaserSliders(Inventory inventory, AttachmentType type) {
        Rect stat = layout().statPanel();
        int sliderY = Math.max(26, stat.y() - 38);
        this.laserSliders = new HSVSliderGroup(layout().pad(), sliderY, 124, 14,
                inventory, inventory.selected, type);
        addRenderableWidget(this.laserSliders.getHueSlider());
        addRenderableWidget(this.laserSliders.getSaturationSlider());
    }

    // ---------------------------------------------------------------- 布局快照

    private void rebuildLayout() {
        ThemeMetrics metrics = ZtUi.metrics();
        boolean compact = this.width < 560 || this.height < 320;
        int pad = compact ? Math.min(metrics.panelPadding(), 4) : metrics.panelPadding();
        int rowBase = compact ? 16 : ROW_H;
        int rowH = Math.max(13, Math.round(rowBase * metrics.density()));
        int menuRowH = Math.max(9, Math.round(MENU_ROW_H * metrics.density()));
        int menuSepH = Math.max(2, Math.round(MENU_SEP_H * metrics.density()));
        int slotSize = compact ? 19 : 22;

        Rect preset = new Rect(pad, 4, compact ? 42 : 48, 12);
        Rect settings = new Rect(preset.x() + preset.w() + 3, preset.y(), 14, preset.h());
        Rect presetName = new Rect(preset.x(), preset.y() + preset.h() + 2, 108, 12);
        Rect presetSave = new Rect(presetName.x() + presetName.w() + 4, presetName.y(), 40, 12);

        // 左下角塔科夫式精致条形属性面板（收起时保持完全相同的上下位置与高度，只向左平滑缩入边缘）
        int statW = compact ? 168 : Math.min(204, Math.max(182, Math.round(this.width * 0.24f)));
        int maxStatH = Math.max(76, Math.min(compact ? 118 : 152, this.height - 96));
        int statY = this.height - maxStatH - pad;
        Rect statPanel = new Rect(pad, statY, statW, maxStatH);
        Rect statToggle = new Rect(statPanel.x() + statPanel.w(), statPanel.y(), STAT_HANDLE_W, maxStatH);

        // 右侧按需展开的配件抽屉（修长克制比例）
        int listW = compact ? Math.max(146, Math.round(this.width * 0.33f)) : LIST_W;
        int listX = this.width - listW - pad;
        int listTop = 22;
        int listH = Math.max(106, this.height - listTop - pad);
        Rect list = new Rect(listX, listTop, listW, listH);

        int actionY = list.y() + list.h() - ACTION_H - 4;
        int btnW = (list.w() - 11) / 2;
        Rect install = new Rect(list.x() + 4, actionY, btnW, ACTION_H);
        Rect unload = new Rect(install.x() + btnW + 3, actionY, list.w() - 11 - btnW, ACTION_H);

        int searchY = actionY - SEARCH_H - 3;
        int sortW = compact ? 46 : SORT_W;
        Rect search = new Rect(list.x() + 4, searchY, list.w() - 8 - sortW - SORT_GAP, SEARCH_H);
        Rect sort = new Rect(search.x() + search.w() + SORT_GAP, searchY, sortW, SEARCH_H);

        int listFooter = (list.y() + list.h()) - (searchY - MINI_CARD_H - 4);

        this.layout = new RefitLayout(this.width, this.height, compact, pad,
                metrics.infoFontScale(), rowH, menuRowH, menuSepH,
                LIST_HEADER, listFooter, slotSize,
                preset, settings, presetName, presetSave,
                statPanel, statToggle,
                list, search, sort, install, unload);
    }

    private RefitLayout layout() {
        if (layout == null) {
            rebuildLayout();
        }
        return layout;
    }

    private void relayoutWidgets() {
        if (this.searchBox != null) {
            Rect search = animatedSearchRect();
            this.searchBox.setX(search.x() + 12);
            this.searchBox.setY(search.y() + 2);
            this.searchBox.setWidth(Math.max(8, search.w() - 15));
            this.searchBox.setTextColor(TEXT);
            this.searchBox.setTextColorUneditable(TEXT_MUTED);
        }
        if (this.presetNameBox != null) {
            Rect nameRect = presetManagerInputRect();
            this.presetNameBox.setX(nameRect.x() + 4);
            this.presetNameBox.setY(nameRect.y() + 2);
            this.presetNameBox.setWidth(Math.max(8, nameRect.w() - 8));
            this.presetNameBox.setTextColor(TEXT);
            this.presetNameBox.setTextColorUneditable(TEXT_MUTED);
        }
        if (this.laserSliders != null) {
            removeWidget(this.laserSliders.getHueSlider());
            removeWidget(this.laserSliders.getSaturationSlider());
            this.laserSliders = null;
            addLaserSliders();
        }
    }

    // ---------------------------------------------------------------- 数据与 TACZ 1.2.0 适配

    private ItemStack gunStack() {
        LocalPlayer player = getMinecraft().player;
        return player == null ? ItemStack.EMPTY : player.getMainHandItem();
    }

    private List<AttachmentType> slotTypes() {
        return SLOT_TYPES;
    }

    /** 刷新当前槽位的 TACZ 1.2.0 增高架（Slot Adapters）与变体（Variants）列表。 */
    private void refreshSlotSubOptions() {
        AttachmentType type = activeSlot;
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (type == AttachmentType.NONE || iGun == null || !Tacz120Compat.isAvailable()) {
            adapterOptions = List.of();
            variantOptions = List.of();
            adapterHits.clear();
            variantHits.clear();
            subPanelHeight = 0;
            return;
        }
        adapterOptions = Tacz120Compat.listSlotAdapters(gun, type);
        ItemStack installed = iGun.getAttachment(gun, type);
        variantOptions = installed.isEmpty() ? List.of() : Tacz120Compat.listVariants(installed);
        layoutSubOptions();
    }

    /** 计算增高架与变体胶囊在抽屉内的换行矩形，与绘制/命中共用。 */
    private void layoutSubOptions() {
        adapterHits.clear();
        variantHits.clear();
        if (adapterOptions.isEmpty() && variantOptions.isEmpty()) {
            subPanelHeight = 0;
            return;
        }
        Rect list = listRect();
        int left = list.x() + 5;
        int right = list.x() + list.w() - 5;
        int y = list.y() + layout().listHeader() + 2;
        int startY = y;

        if (!adapterOptions.isEmpty()) {
            String title = I18n.get("gui.z_tweaks.refit.adapter.title");
            int cx = left + this.font.width(title) + 6;
            for (int i = 0; i < adapterOptions.size(); i++) {
                Tacz120Compat.AdapterOption opt = adapterOptions.get(i);
                String label = truncate(opt.name(), right - left - 12);
                int w = Math.min(right - left, this.font.width(label) + 8);
                if (cx + w > right && cx > left) {
                    cx = left;
                    y += 12;
                }
                adapterHits.add(new PillHit(i, new Rect(cx, y, w, 10), label));
                cx += w + 3;
            }
            y += 13;
        }
        if (!variantOptions.isEmpty()) {
            String title = I18n.get("gui.z_tweaks.refit.variant.title");
            int cx = left + this.font.width(title) + 6;
            for (int i = 0; i < variantOptions.size(); i++) {
                Tacz120Compat.VariantOption opt = variantOptions.get(i);
                String label = truncate(opt.name(), right - left - 12);
                int w = Math.min(right - left, this.font.width(label) + 8);
                if (cx + w > right && cx > left) {
                    cx = left;
                    y += 12;
                }
                variantHits.add(new PillHit(i, new Rect(cx, y, w, 10), label));
                cx += w + 3;
            }
            y += 13;
        }
        subPanelHeight = (y - startY) + 3;
    }

    private void rebuildCandidates() {
        LocalPlayer player = getMinecraft().player;
        if (player == null) {
            return;
        }
        ResourceLocation previousId = selected >= 0 && selected < candidates.size()
                ? attachmentIdOf(candidates.get(selected).stack()) : null;
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        AttachmentType type = activeSlot;
        if (iGun == null || type == AttachmentType.NONE) {
            if (drawerAnimValue <= 0.01f) {
                candidates.clear();
                cachedType = type;
            }
            cachedLiberate = false;
            cachedUnlockMode = false;
            cachedExternalSnapshotId = Long.MIN_VALUE;
            cachedFirstCreative = -1;
            cachedFirstBlocked = -1;
            cachedHasNoWhitelist = false;
            return;
        }
        boolean liberate = LiberateBridge.isActive(player);
        boolean unlockMode = liberate && LiberateBridge.isUnlockMode();
        boolean ownedOnly = ZtConfig.SURVIVAL_OWNED_ONLY.get();
        long externalSnapId = liberate ? -1L : LiberateBridge.externalSnapshotId(this);
        CompoundTag gunTag = gun.getTag();
        int invSig = inventoryAttachmentSignature(player.getInventory());
        if (type == cachedType && liberate == cachedLiberate && ownedOnly == cachedOwnedOnly
                && unlockMode == cachedUnlockMode && externalSnapId == cachedExternalSnapshotId
                && invSig == cachedInventorySig && Objects.equals(gunTag, cachedCandidateGunTag)) {
            return;
        }
        cachedType = type;
        cachedLiberate = liberate;
        cachedUnlockMode = unlockMode;
        cachedOwnedOnly = ownedOnly;
        cachedExternalSnapshotId = externalSnapId;
        cachedInventorySig = invSig;
        cachedCandidateGunTag = gunTag == null ? null : gunTag.copy();
        refreshSlotSubOptions();

        boolean noWhitelist = whitelistEmpty(iGun.getGunId(gun));
        StatCatalog.StatDef stat = sortKey.stat();
        GunData gunData = null;
        AttachmentCacheProperty base = null;
        if (stat != null) {
            gunData = TimelessAPI.getCommonGunIndex(iGun.getGunId(gun))
                    .map(CommonGunIndex::getGunData).orElse(null);
            base = baseCache(gun, gunData);
            if (base == null) {
                stat = null;
            }
        }

        // 一次性建背包索引（O(41)）
        Inventory inventory = player.getInventory();
        Map<ResourceLocation, Integer> invSlots = new HashMap<>();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack item = inventory.getItem(i);
            IAttachment att = IAttachment.getIAttachmentOrNull(item);
            if (att != null) {
                ResourceLocation attId = att.getAttachmentId(item);
                if (attId != null) {
                    invSlots.putIfAbsent(attId, i);
                }
            }
        }
        // TACZ Addon 2.x 外部容器 / 精妙背包来源
        Map<ResourceLocation, LiberateBridge.ExternalCandidate> externalById = new HashMap<>();
        if (!liberate && LiberateBridge.externalReady()) {
            for (LiberateBridge.ExternalCandidate ext : LiberateBridge.externalCandidates(this)) {
                if (ext.type() == type) {
                    externalById.putIfAbsent(ext.id(), ext);
                }
            }
        }
        ItemStack equippedStack = iGun.getAttachment(gun, type);
        ResourceLocation equippedId = equippedStack.isEmpty() ? null : attachmentIdOf(equippedStack);
        String lowerQuery = searchQuery.isBlank() ? "" : searchQuery.toLowerCase(Locale.ROOT);
        boolean creative = player.isCreative();

        List<Candidate> found = new ArrayList<>();
        for (Map.Entry<ResourceLocation, CommonAttachmentIndex> entry : TimelessAPI.getAllCommonAttachmentIndex()) {
            CommonAttachmentIndex commonIndex = entry.getValue();
            if (commonIndex == null || commonIndex.getType() != type) {
                continue;
            }
            if (commonIndex.getPojo() != null && commonIndex.getPojo().isHidden()) {
                continue;
            }
            ResourceLocation attId = entry.getKey();
            ItemStack stack = AttachmentItemBuilder.create().setId(attId).build();
            boolean allowed = iGun.allowAttachment(gun, stack);
            if (!allowed && liberate) {
                continue;
            }
            AllowState allow = allowed
                    ? AllowState.OK
                    : (noWhitelist ? AllowState.NO_WHITELIST : AllowState.NOT_LISTED);
            String displayName = nameOf(stack);
            if (!lowerQuery.isEmpty() && !displayName.toLowerCase(Locale.ROOT).contains(lowerQuery)) {
                continue;
            }
            int invSlot = invSlots.getOrDefault(attId, -1);
            LiberateBridge.ExternalCandidate ext = externalById.get(attId);
            boolean virtualOem = allow == AllowState.OK && invSlot < 0 && ext == null
                    && !attId.equals(equippedId)
                    && Tacz120Compat.isVirtualOemAvailable(gun, iGun, type, attId);
            boolean locked = unlockMode && !LiberateBridge.isUnlocked(gun, attId);
            boolean isEquipped = attId.equals(equippedId);
            boolean hasOwnedAccess = isEquipped || invSlot >= 0 || ext != null || virtualOem;

            if (allow == AllowState.OK) {
                if (unlockMode) {
                    if (locked && !creative && !isEquipped) {
                        continue;
                    }
                } else if (!creative && !liberate && ownedOnly && !hasOwnedAccess) {
                    // 生存模式默认仅显示已拥有（背包 / 外部容器 / 原厂虚拟 / 已装配）配件，可在设置中切换
                    continue;
                }
            } else {
                // 仅在关闭「生存仅显示已拥有」时保留背包中不兼容件的提示，默认保持列表清爽
                if (invSlot < 0 || (!creative && !liberate && ownedOnly)) {
                    continue;
                }
            }
            double improvement = allow != AllowState.OK || stat == null
                    ? 0 : measureImprovement(stat, gun, iGun, gunData, base, stack);
            if (allow == AllowState.OK && stat != null && onlyImproving && improvement <= 0) {
                continue;
            }
            found.add(new Candidate(stack, invSlot, allow, displayName,
                    attId.getNamespace(), improvement, ext, virtualOem, locked, isEquipped));
        }

        found.sort(candidateComparator(creative, liberate));
        candidates.clear();
        candidates.addAll(found);

        cachedFirstCreative = -1;
        cachedFirstBlocked = -1;
        cachedHasNoWhitelist = false;
        boolean hasDirectOwned = false;
        for (int i = 0; i < candidates.size(); i++) {
            Candidate c = candidates.get(i);
            if (c.allow() != AllowState.OK) {
                if (cachedFirstBlocked < 0) {
                    cachedFirstBlocked = i;
                }
                if (c.allow() == AllowState.NO_WHITELIST) {
                    cachedHasNoWhitelist = true;
                }
                continue;
            }
            if (c.equipped() || c.invSlot() >= 0 || c.external() != null || c.virtualOem()) {
                hasDirectOwned = true;
            } else if (hasDirectOwned && cachedFirstCreative < 0 && !liberate && (creative || !ownedOnly)) {
                cachedFirstCreative = i;
            }
        }

        selected = 0;
        if (previousId != null) {
            for (int i = 0; i < candidates.size(); i++) {
                if (previousId.equals(attachmentIdOf(candidates.get(i).stack()))) {
                    selected = i;
                    break;
                }
            }
        }
        samplesDirty = true;
    }

    private Comparator<Candidate> candidateComparator(boolean creative, boolean liberate) {
        Comparator<Candidate> byField;
        if (sortKey.isName()) {
            byField = Comparator.comparing((Candidate c) -> c.name().toLowerCase(Locale.ROOT))
                    .thenComparing(c -> c.modId().toLowerCase(Locale.ROOT));
        } else if (sortKey.isMod()) {
            byField = Comparator.comparing((Candidate c) -> c.modId().toLowerCase(Locale.ROOT))
                    .thenComparing(c -> c.name().toLowerCase(Locale.ROOT));
        } else {
            byField = Comparator.comparingDouble(Candidate::improvement)
                    .thenComparing(c -> c.name().toLowerCase(Locale.ROOT));
        }
        boolean ascending = sortKey.isName() || sortKey.isMod() ? sortBestFirst : !sortBestFirst;
        if (!ascending) {
            byField = byField.reversed();
        }
        Comparator<Candidate> usable = Comparator.comparingInt((Candidate c) -> {
            if (c.locked()) {
                return 5;
            }
            if (c.equipped()) {
                return 0;
            }
            if (c.invSlot() >= 0) {
                return 1;
            }
            if (c.external() != null) {
                return 2;
            }
            if (c.virtualOem()) {
                return 3;
            }
            return (creative || liberate) ? 4 : 5;
        }).thenComparing(byField);
        Comparator<Candidate> blocked = Comparator.comparing(c -> c.name().toLowerCase(Locale.ROOT));
        return (a, b) -> {
            boolean okA = a.allow() == AllowState.OK;
            boolean okB = b.allow() == AllowState.OK;
            if (okA != okB) {
                return okA ? -1 : 1;
            }
            return okA ? usable.compare(a, b) : blocked.compare(a, b);
        };
    }

    private static boolean whitelistEmpty(@Nullable ResourceLocation gunId) {
        if (gunId == null) {
            return false;
        }
        Set<String> tags = CommonAssetsManager.get().getAllowAttachmentTags(gunId);
        return tags == null || tags.isEmpty();
    }

    @Nullable
    private static AttachmentCacheProperty baseCache(ItemStack gun, @Nullable GunData gunData) {
        if (gunData == null) {
            return null;
        }
        try {
            AttachmentCacheProperty cache = new AttachmentCacheProperty();
            cache.eval(gun, gunData);
            return cache;
        } catch (Exception e) {
            return null;
        }
    }

    private static double measureImprovement(StatCatalog.StatDef stat, ItemStack gun, IGun iGun,
                                             GunData gunData, AttachmentCacheProperty base,
                                             ItemStack candidate) {
        try {
            ItemStack modified = gun.copy();
            iGun.installAttachment(modified, candidate);
            AttachmentCacheProperty after = new AttachmentCacheProperty();
            after.eval(modified, gunData);
            return StatCatalog.marginal(stat, modified, gunData, base, after);
        } catch (Exception e) {
            return 0;
        }
    }

    /** 轻量 O(41) 背包配件签名：服务端安装/卸下回包后立即触发候选列表与增高架/变体自动刷新。 */
    private static int inventoryAttachmentSignature(Inventory inventory) {
        int hash = 1;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack item = inventory.getItem(i);
            IAttachment att = IAttachment.getIAttachmentOrNull(item);
            if (att != null) {
                ResourceLocation id = att.getAttachmentId(item);
                hash = 31 * hash + i;
                hash = 31 * hash + (id == null ? 0 : id.hashCode());
                hash = 31 * hash + item.getCount();
            }
        }
        return hash;
    }

    private static int findInventorySlot(Inventory inventory, ResourceLocation id) {
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            IAttachment attachment = IAttachment.getIAttachmentOrNull(inventory.getItem(i));
            if (attachment != null && id.equals(attachment.getAttachmentId(inventory.getItem(i)))) {
                return i;
            }
        }
        return -1;
    }

    /** 概览枪械信息缓存（顶部标题、开火模式、弹容与真枪基础属性缓存）。 */
    private void buildGunInfo() {
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            cachedGunBaseCache = null;
            headerGunName = "";
            headerCaliber = "";
            headerGunType = "";
            headerInstalledCount = 0;
            headerAllowedCount = 0;
            headerAmmoCapacity = 0;
            headerFireMode = "";
            gunInfoId = null;
            gunInfoTag = null;
            return;
        }
        ResourceLocation id = iGun.getGunId(gun);
        CompoundTag tag = gun.getTag();
        if (id.equals(gunInfoId) && Objects.equals(gunInfoTag, tag)) {
            return;
        }
        gunInfoId = id;
        gunInfoTag = tag == null ? null : tag.copy();
        headerGunName = gun.getHoverName().getString();
        headerFireMode = I18n.get("gui.tacz.gun_refit.property_diagrams."
                + iGun.getFireMode(gun).name().toLowerCase(Locale.ROOT));

        CommonGunIndex index = TimelessAPI.getCommonGunIndex(id).orElse(null);
        if (index == null) {
            cachedGunBaseCache = null;
            headerCaliber = "";
            headerGunType = "";
            headerAmmoCapacity = 0;
            headerInstalledCount = 0;
            headerAllowedCount = 0;
            return;
        }
        GunData gunData = index.getGunData();
        headerCaliber = AmmoItemBuilder.create().setId(gunData.getAmmoId()).build().getHoverName().getString();
        headerGunType = I18n.get("tacz.type." + index.getType() + ".name");
        headerAmmoCapacity = ammoCapacity(gun, gunData);
        cachedGunBaseCache = baseCache(gun, gunData);

        int installedCount = 0;
        int allowedCount = 0;
        for (AttachmentType slotType : SLOT_TYPES) {
            if (iGun.allowAttachmentType(gun, slotType)) {
                allowedCount++;
                if (!iGun.getAttachment(gun, slotType).isEmpty()) {
                    installedCount++;
                }
            }
        }
        headerInstalledCount = installedCount;
        headerAllowedCount = allowedCount;
        activeAdapterNames.clear();
        for (AttachmentType slotType : SLOT_TYPES) {
            if (iGun.allowAttachmentType(gun, slotType)) {
                String adapterName = Tacz120Compat.activeAdapterShortName(gun, slotType);
                if (adapterName != null) {
                    activeAdapterNames.put(slotType, adapterName);
                }
            }
        }
    }

    private static int ammoCapacity(ItemStack gun, GunData gunData) {
        int count = com.tacz.guns.util.AttachmentDataUtils.getAmmoCountWithAttachment(gun, gunData);
        IGun iGun = IGun.getIGunOrNull(gun);
        boolean inBarrel = gunData.getBolt() != Bolt.OPEN_BOLT && iGun != null && iGun.hasBulletInBarrel(gun);
        return inBarrel ? count + 1 : count;
    }

    @Nullable
    private Candidate previewCandidate() {
        if (!candidateListVisible()) {
            return null;
        }
        if (hoveredRow >= 0 && hoveredRow < candidates.size()) {
            return candidates.get(hoveredRow);
        }
        return selectedCandidate();
    }

    /**
     * 刷新左下塔科夫条形属性面板与悬停配件 Pros/Cons（按「枪 + NBT + 预览件」三元组缓存，零逐帧 eval）。
     */
    private void refreshPreview() {
        buildGunInfo();
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        Candidate preview = previewCandidate();
        boolean validPreview = preview != null && preview.allow() == AllowState.OK;
        ResourceLocation gunId = iGun == null ? null : iGun.getGunId(gun);
        CompoundTag tag = gun.getTag();
        ResourceLocation itemId = validPreview ? attachmentIdOf(preview.stack()) : null;
        if (Objects.equals(gunId, deltaGunId) && Objects.equals(deltaGunTag, tag)
                && Objects.equals(deltaItemId, itemId)) {
            return;
        }
        deltaGunId = gunId;
        deltaGunTag = tag == null ? null : tag.copy();
        deltaItemId = itemId;
        previewingCandidate = validPreview;
        statScroll = 0;
        statBars.clear();
        pros.clear();
        cons.clear();
        neutral.clear();

        if (iGun == null || gunId == null) {
            return;
        }
        CommonGunIndex gunIndex = TimelessAPI.getCommonGunIndex(gunId).orElse(null);
        GunData gunData = gunIndex == null ? null : gunIndex.getGunData();
        if (gunData == null || cachedGunBaseCache == null) {
            return;
        }

        ItemStack withCandidate = null;
        AttachmentCacheProperty modifiedCache = null;
        if (validPreview) {
            try {
                withCandidate = gun.copy();
                iGun.installAttachment(withCandidate, preview.stack());
                modifiedCache = baseCache(withCandidate, gunData);
            } catch (RuntimeException ignored) {
                withCandidate = null;
                modifiedCache = null;
            }
        }

        // 用 TACZ 原生 DiagramsData 构建完整条形属性行（概览态与悬停对比态共用同一数据源）
        List<StatBarRow> changedRows = new ArrayList<>();
        List<StatBarRow> unchangedRows = new ArrayList<>();
        boolean compareMode = validPreview && withCandidate != null && modifiedCache != null;
        final ItemStack afterGun = withCandidate;
        final AttachmentCacheProperty afterCache = modifiedCache;

        AttachmentPropertyManager.getModifiers().forEach((id, modifier) -> {
            try {
                List<IAttachmentModifier.DiagramsData> beforeList =
                        modifier.getPropertyDiagramsData(gun, gunData, cachedGunBaseCache);
                List<IAttachmentModifier.DiagramsData> afterList = compareMode
                        ? modifier.getPropertyDiagramsData(afterGun, gunData, afterCache)
                        : beforeList;
                for (int i = 0; i < beforeList.size(); i++) {
                    IAttachmentModifier.DiagramsData old = beforeList.get(i);
                    IAttachmentModifier.DiagramsData now = i < afterList.size() ? afterList.get(i) : old;
                    String title = I18n.get(old.titleKey());
                    double basePct = Mth.clamp(old.defaultPercent(), 0.0, 1.0);
                    double currPct = Mth.clamp(old.defaultPercent() + old.modifierPercent(), 0.0, 1.0);
                    double nextPct = Mth.clamp(now.defaultPercent() + now.modifierPercent(), 0.0, 1.0);
                    double oldMod = old.modifier().doubleValue();
                    double newMod = now.modifier().doubleValue();
                    double delta = newMod - oldMod;
                    boolean changed = compareMode && Math.abs(delta) > 1.0E-6;
                    boolean better = (delta > 0) == old.positivelyBetter();

                    // 提取干净数值与增量文本
                    String currText = stripSectionCodes(selectDiagramString(old, oldMod));
                    String nextBaseVal = primaryValueOf(selectDiagramString(now, newMod));
                    String deltaStr = "";
                    if (changed) {
                        deltaStr = formatDiffToken(old, now, delta);
                        if (ZtConfig.PROS_CONS_MODE.get() != ZtConfig.ProsConsMode.TACZ_TEXT) {
                            (better ? pros : cons).add(title + " " + deltaStr);
                        }
                    }

                    StatBarRow row = new StatBarRow(
                            title, basePct, currPct, nextPct,
                            oldMod, delta, old.positivelyBetter(),
                            currText, nextBaseVal, deltaStr, changed, better);
                    if (changed) {
                        changedRows.add(row);
                    } else {
                        unchangedRows.add(row);
                    }
                }
            } catch (RuntimeException ignored) {
                // 第三方枪包/附属自定义 modifier 异常时跳过该项，保证界面稳定
            }
        });

        // 悬停候选配件时把「发生改动的属性条」直接置顶，一眼看清改动！
        statBars.addAll(changedRows);
        statBars.addAll(unchangedRows);

        if (validPreview && ZtConfig.PROS_CONS_MODE.get() == ZtConfig.ProsConsMode.TACZ_TEXT) {
            computeProsConsTaczText(preview);
        }
    }

    private static String selectDiagramString(IAttachmentModifier.DiagramsData d, double modVal) {
        if (modVal > 1.0E-6) {
            return d.positivelyString() != null ? d.positivelyString() : d.defaultString();
        }
        if (modVal < -1.0E-6) {
            return d.negativeString() != null ? d.negativeString() : d.defaultString();
        }
        return d.defaultString() != null ? d.defaultString() : "";
    }

    private static final Pattern DELTA_TOKEN = Pattern.compile("\\(([+-]?[\\d.]+)([^)]*)\\)");

    private static String stripSectionCodes(@Nullable String s) {
        return s == null ? "" : s.replaceAll("§.", "").trim();
    }

    /** 提取 TACZ 成品串里的主数值（括号之前的部分，如 {@code "0.28s (-0.05s)"} → {@code "0.28s"}）。 */
    private static String primaryValueOf(@Nullable String raw) {
        String clean = stripSectionCodes(raw);
        int paren = clean.indexOf('(');
        return paren > 0 ? clean.substring(0, paren).trim() : clean;
    }

    /** 计算候选件相对当前枪的增量文字（含单位与正负号）。 */
    private static String formatDiffToken(IAttachmentModifier.DiagramsData old,
                                          IAttachmentModifier.DiagramsData now, double delta) {
        // 如果当前枪该项原本无加成（old.modifier == 0），TACZ 自己算好的括号增量最准确（含百分比×100）
        if (Math.abs(old.modifier().doubleValue()) < 1.0E-6) {
            String raw = delta > 0 ? now.positivelyString() : now.negativeString();
            String token = deltaTextOf(raw);
            if (token != null) {
                return token;
            }
        }
        // 若已有配件加成，尝试从前后主数值直接相减，保留原单位与量纲（如 % / s / rpm / m/s）
        String unit = unitOf(now.positivelyString() != null ? now.positivelyString() : now.defaultString());
        Double oldNum = parseLeadingNumber(primaryValueOf(selectDiagramString(old, old.modifier().doubleValue())));
        Double newNum = parseLeadingNumber(primaryValueOf(selectDiagramString(now, now.modifier().doubleValue())));
        double shownDelta = (oldNum != null && newNum != null) ? (newNum - oldNum) : delta;
        String sign = shownDelta > 0 ? "+" : "";
        if (Math.abs(shownDelta - Math.rint(shownDelta)) < 0.005) {
            return sign + Math.round(shownDelta) + unit;
        }
        return sign + String.format(Locale.ROOT, "%.2f", shownDelta) + unit;
    }

    @Nullable
    private static Double parseLeadingNumber(String text) {
        if (text.isEmpty()) {
            return null;
        }
        int end = 0;
        while (end < text.length()) {
            char c = text.charAt(end);
            if ((c >= '0' && c <= '9') || c == '.' || (end == 0 && (c == '-' || c == '+'))) {
                end++;
            } else {
                break;
            }
        }
        if (end == 0) {
            return null;
        }
        try {
            return Double.parseDouble(text.substring(0, end));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @Nullable
    private static String deltaTextOf(@Nullable String taczString) {
        if (taczString == null) {
            return null;
        }
        Matcher matcher = DELTA_TOKEN.matcher(taczString.replaceAll("§.", ""));
        if (!matcher.find()) {
            return null;
        }
        String token = matcher.group(1) + matcher.group(2);
        return token.isBlank() ? null : token;
    }

    private static String unitOf(@Nullable String sample) {
        if (sample == null) {
            return "";
        }
        String stripped = sample.replaceAll("§.", "").replaceAll("[0-9.+\\-()\\s]", "");
        if (stripped.isEmpty() || stripped.length() > 4) {
            return "";
        }
        return stripped.chars().allMatch(c -> c == '%') ? "%" : stripped;
    }

    private void computeProsConsTaczText(Candidate preview) {
        ItemStack candidate = preview.stack();
        IAttachment iAttachment = IAttachment.getIAttachmentOrNull(candidate);
        if (iAttachment == null) {
            return;
        }
        ResourceLocation id = iAttachment.getAttachmentId(candidate);
        TimelessAPI.getClientAttachmentIndex(id).ifPresent(index -> {
            AttachmentData data = index.getData();
            data.getModifier().forEach((modifierId, property) -> {
                for (Component component : property.getComponents()) {
                    String text = component.getString();
                    TextColor color = component.getStyle().getColor();
                    if (color != null && color.getValue() == 0x55FF55) {
                        pros.add(text);
                    } else if (color != null && color.getValue() == 0xFF5555) {
                        cons.add(text);
                    } else {
                        neutral.add(text);
                    }
                }
            });
        });
    }

    private void computeSamples() {
        samples.clear();
        samplesDirty = false;
        LocalPlayer player = getMinecraft().player;
        if (player == null) {
            return;
        }
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            return;
        }
        AttachmentCacheProperty cache = IGunOperator.fromLivingEntity(player).getCacheProperty();
        if (cache == null) {
            samples.add(I18n.get("gui.z_tweaks.refit.cache_null"));
            return;
        }
        TimelessAPI.getCommonGunIndex(iGun.getGunId(gun)).ifPresent(gunIndex -> {
            GunData gunData = gunIndex.getGunData();
            AttachmentPropertyManager.getModifiers().forEach((key, modifier) ->
                    modifier.getPropertyDiagramsData(gun, gunData, cache).forEach(d -> {
                        if (samples.size() < 3) {
                            samples.add(key + ": +'" + d.positivelyString() + "' -'" + d.negativeString() + "'");
                        }
                    }));
        });
        if (samples.isEmpty()) {
            samples.add(I18n.get("gui.z_tweaks.refit.no_diagrams"));
        }
    }

    // ---------------------------------------------------------------- 主渲染流程

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        updateThemeTransition();
        updatePanelAnimations();
        super.render(graphics, mouseX, mouseY, partialTick);
        trackMotionBudget();
        updateScreenBlur();
        rebuildCandidates();
        refreshPreview();
        if (!liberateWarned && LiberateBridge.addonPresent() && !LiberateBridge.ready()) {
            liberateWarned = true;
            notify(I18n.get("gui.z_tweaks.refit.msg.liberate_unbridged"));
        }
        if (samplesDirty && ZtConfig.DEBUG_SAMPLES.get()) {
            computeSamples();
        }
        pendingTooltip = null;

        // 1. 上下柔和暗角，衬托 3D 枪械轮廓与顶部居中标题
        drawVignette(graphics);

        // 2. 氛围粒子背景层
        ambientEffects.update(activeEffect(), this.width, this.height, effectForegroundArea());
        ambientEffects.renderBackground(graphics);

        // 3. 顶部居中塔科夫「武器改装」标题 + 枪名/口径副标题
        drawModdingTitle(graphics);

        // 4. 环绕 3D 枪身的塔科夫浮动挂点方格 + 实时引导线 + 锚点圆点（图三核心视觉）
        rebuildCalloutNodes();
        drawTarkovCalloutSlots(graphics, mouseX, mouseY);

        // 5. 右侧配件抽屉（带 190ms 平滑滑入/滑出动画）
        hoveredAdapter = null;
        hoveredVariant = null;
        if (drawerAnimValue > 0.01f) {
            drawCandidateDrawer(graphics, mouseX, mouseY, partialTick);
        } else {
            hoveredRow = -1;
        }

        // 6. 左下紧凑塔科夫条形属性面板（带 190ms 平滑横向收起/展开动画，收起后上下高度不变）
        drawStatPanel(graphics, mouseX, mouseY);

        // 7. 右下角塔科夫操作指引 / 复位视角快捷条（抽屉收起时展示）
        drawBottomControlsBar(graphics, mouseX, mouseY);

        // 8. 氛围粒子前景层（裁在 3D 预览区）
        ambientEffects.renderForeground(graphics);

        if (showNativeBars && ZtConfig.DEBUG_NATIVE_BARS.get()) {
            GunPropertyDiagrams.draw(graphics, this.font, 11, 40);
        }

        // 9. 顶层控制按钮与浮层（调试 HUD / 弹条 / 预设管理器 / 设置入口 / 确认框）
        drawOverlay(graphics);
        drawPresetButton(graphics, mouseX, mouseY);
        drawSettingsButton(graphics, mouseX, mouseY);
        hoveredPresetIndex = -1;
        if (presetMenuOpen) {
            drawPresetManager(graphics, mouseX, mouseY, partialTick);
        } else if (pendingPlan != null || pendingImport != null) {
            drawPresetConfirm(graphics, mouseX, mouseY);
        }
        syncPreview();
        drawTransitionDim(graphics);
        flushTooltip(graphics);
    }

    /** 推进左下属性面板与右侧抽屉的 190ms cubic ease-out 滑入/滑出动画，并联动 3D 枪械轻微左移避让。 */
    private void updatePanelAnimations() {
        long now = System.nanoTime();
        boolean instant = ZtConfig.MOTION.get() == ZtConfig.Motion.OFF;
        if (Math.abs(statAnimValue - statAnimTarget) > 0.001f) {
            if (instant) {
                statAnimValue = statAnimTarget;
            } else {
                float t = Math.min(1f, (now - statAnimStartNs) / (float) PANEL_ANIM_NS);
                float eased = 1f - (1f - t) * (1f - t) * (1f - t);
                statAnimValue = Mth.lerp(eased, statAnimFrom, statAnimTarget);
                if (t >= 1f) {
                    statAnimValue = statAnimTarget;
                }
            }
        }
        if (Math.abs(drawerAnimValue - drawerAnimTarget) > 0.001f) {
            if (instant) {
                drawerAnimValue = drawerAnimTarget;
            } else {
                float t = Math.min(1f, (now - drawerAnimStartNs) / (float) PANEL_ANIM_NS);
                float eased = 1f - (1f - t) * (1f - t) * (1f - t);
                drawerAnimValue = Mth.lerp(eased, drawerAnimFrom, drawerAnimTarget);
                if (t >= 1f) {
                    drawerAnimValue = drawerAnimTarget;
                }
            }
        }
        // 同步 TACZ 原生特写视角：若切槽时恰好处于开屏 250ms 或上一次切镜过渡中被 RefitTransform 拒绝，
        // 这里每帧自动补发，确保特写视角 100% 精准切到位、绝不卡在概览态！
        if (RefitTransform.getCurrentTransformType() != activeSlot) {
            RefitTransform.changeRefitScreenView(activeSlot);
        }
        // 特写模式下完全交由 TACZ 原生特写取景定位，不再额外横向偏移破坏枪包作者调好的特写构图
        OrbitCamera.setDrawerShiftX(0f);
        // 搜索框跟随右侧抽屉同步滑动（为左侧 5×5 放大镜图标留位）
        if (this.searchBox != null) {
            Rect sr = animatedSearchRect();
            this.searchBox.setX(sr.x() + 12);
            this.searchBox.setY(sr.y() + 2);
            this.searchBox.visible = drawerAnimValue > 0.25f && activeSlot != AttachmentType.NONE;
        }
        if (this.presetNameBox != null) {
            Rect nr = presetManagerInputRect();
            this.presetNameBox.setX(nr.x() + 4);
            this.presetNameBox.setY(nr.y() + 2);
            this.presetNameBox.setWidth(Math.max(8, nr.w() - 8));
            this.presetNameBox.visible = presetMenuOpen && pendingPlan == null && pendingImport == null;
        }
    }

    private void startStatAnim(boolean collapse) {
        statsCollapsed = collapse;
        statAnimFrom = statAnimValue;
        statAnimTarget = collapse ? 0f : 1f;
        statAnimStartNs = System.nanoTime();
    }

    private void startDrawerAnim(boolean open) {
        drawerAnimFrom = drawerAnimValue;
        drawerAnimTarget = open ? 1f : 0f;
        drawerAnimStartNs = System.nanoTime();
    }

    /** 右下角塔科夫操作提示 + 拖拽视角后出现的「复位视角」按钮（克制极简）。 */
    private void drawBottomControlsBar(GuiGraphics graphics, int mouseX, int mouseY) {
        resetViewButtonRect = new Rect(0, 0, 0, 0);
        if (drawerAnimValue > 0.25f) {
            return;
        }
        int pad = layout().pad();
        int right = this.width - pad;
        int y = this.height - 12 - pad;
        if (OrbitCamera.isDisplaced()) {
            String label = I18n.get("gui.z_tweaks.refit.reset_view") + " (R)";
            float sc = 0.76f;
            int w = Math.round(this.font.width(label) * sc) + 12;
            resetViewButtonRect = new Rect(right - w, y, w, 12);
            boolean hover = !dragging && resetViewButtonRect.contains(mouseX, mouseY);
            if (blurActive()) {
                blurBackdrop(graphics, resetViewButtonRect.x(), resetViewButtonRect.y(), w, 12);
            }
            roundedFill(graphics, resetViewButtonRect.x(), resetViewButtonRect.y(), w, 12,
                    hover ? ZtTheme.withAlpha(ACCENT, 0x36) : ZtTheme.withAlpha(PANEL_BOTTOM, blurActive() ? 0xA4 : 0xD8));
            roundedBorder(graphics, resetViewButtonRect.x(), resetViewButtonRect.y(), w, 12,
                    hover ? ACCENT : ZtTheme.withAlpha(ACCENT, 0x7A));
            PoseStack pose = graphics.pose();
            pose.pushPose();
            pose.translate(resetViewButtonRect.x() + 6f, resetViewButtonRect.y() + 3f, 0);
            pose.scale(sc, sc, 1f);
            graphics.drawString(this.font, label, 0, 0, hover ? TEXT : ACCENT_LIGHT, false);
            pose.popPose();
            return;
        }
        if (!layout().compact()) {
            String hint = I18n.get("gui.z_tweaks.refit.hint.controls");
            float sc = 0.66f;
            int sw = Math.round(this.font.width(hint) * sc);
            int bx = right - sw - 8;
            roundedFill(graphics, bx, y + 1, sw + 8, 10, ZtTheme.withAlpha(PANEL_BOTTOM, 0x86));
            graphics.fill(bx, y + 1, bx + 1, y + 11, ZtTheme.withAlpha(ACCENT, 0x70));
            PoseStack pose = graphics.pose();
            pose.pushPose();
            pose.translate(bx + 4f, y + 3f, 0);
            pose.scale(sc, sc, 1f);
            graphics.drawString(this.font, hint, 0, 0, TEXT_MUTED, false);
            pose.popPose();
        }
    }

    private void drawVignette(GuiGraphics graphics) {
        graphics.fillGradient(0, 0, this.width, 40, ZtTheme.withAlpha(VIGNETTE, 0x82), 0x00000000);
        graphics.fillGradient(0, this.height - 44, this.width, this.height, 0x00000000,
                ZtTheme.withAlpha(VIGNETTE, 0x7A));
    }

    /** 顶部居中塔科夫式标题：9×9 齿轮准星徽记 + 精炼主标 + 武器名/弹头口径/槽位点阵副标。 */
    private void drawModdingTitle(GuiGraphics graphics) {
        String title = I18n.get("gui.z_tweaks.refit.modding_title");
        Rect leftBtn = settingsRect();
        int leftBound = leftBtn.x() + leftBtn.w() + 10;
        int rightBound = this.width - layout().pad() - 4;
        if (!popup.isEmpty() && popupUntil > System.currentTimeMillis()) {
            rightBound = Math.min(rightBound, this.width - (this.font.width(popup) + 22));
        }
        float titleScale = 0.88f;
        int scaledTitleW = Math.round(this.font.width(title) * titleScale);
        int emblemGap = 12;
        int blockW = emblemGap + scaledTitleW;
        int cx = this.width / 2;
        if (cx - blockW / 2 < leftBound) {
            cx = leftBound + blockW / 2 + 4;
        }
        if (cx + blockW / 2 > rightBound) {
            return;
        }
        int startX = cx - blockW / 2;
        drawIconModdingEmblem(graphics, startX, 3, ACCENT);
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(startX + emblemGap, 4.2f, 0);
        pose.scale(titleScale, titleScale, 1f);
        graphics.drawString(this.font, title, 0, 0, TEXT, false);
        pose.popPose();

        // 两侧纤细水平战术翼线
        int wingL = startX - 18;
        int wingR = startX + blockW + 6;
        int wingCol = ZtTheme.withAlpha(ACCENT, 0x6E);
        if (wingL > leftBound) {
            graphics.fill(wingL, 7, startX - 5, 8, wingCol);
        }
        if (wingR + 12 < rightBound) {
            graphics.fill(wingR, 7, wingR + 13, 8, wingCol);
        }

        if (!headerGunName.isEmpty()) {
            float subScale = 0.68f;
            String gunPart = headerGunName;
            String calPart = headerCaliber;
            int pipBlockW = headerAllowedCount > 0 ? headerAllowedCount * 5 + 4 : 0;
            int bulletBlockW = calPart.isEmpty() ? 0 : 10;
            int maxTextW = Math.max(40, (int) ((rightBound - leftBound - pipBlockW - bulletBlockW - 12) / subScale));
            String fullSub = calPart.isEmpty() ? gunPart : gunPart + "  ·  " + calPart;
            String drawnSub = truncate(fullSub, maxTextW);
            int subTextPx = Math.round(this.font.width(drawnSub) * subScale);
            int totalSubW = subTextPx + (calPart.isEmpty() ? 0 : 7) + pipBlockW;
            int sx = cx - totalSubW / 2;
            int sy = 14;

            if (!calPart.isEmpty()) {
                drawIconBullet(graphics, sx, sy, ZtTheme.withAlpha(ACCENT, 0xCC));
                sx += 7;
            }
            pose.pushPose();
            pose.translate(sx, sy + 0.5f, 0);
            pose.scale(subScale, subScale, 1f);
            graphics.drawString(this.font, drawnSub, 0, 0, ACCENT_LIGHT, false);
            pose.popPose();
            sx += subTextPx + 5;

            // 精致 3×3 槽位装配点阵（亮沙金=已装，暗框=空槽）
            if (headerAllowedCount > 0 && sx + pipBlockW < rightBound) {
                for (int p = 0; p < headerAllowedCount; p++) {
                    int px = sx + p * 5;
                    boolean filled = p < headerInstalledCount;
                    graphics.fill(px, sy + 1, px + 3, sy + 4,
                            filled ? OWNED_HIGHLIGHT : ZtTheme.withAlpha(TEXT_MUTED, 0x77));
                }
            }
        }
    }

    // ---------------------------------------------------------------- 塔科夫图三浮动挂点槽位 + 实时跟随引导线

    private void rebuildCalloutNodes() {
        calloutNodes.clear();
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            return;
        }
        RefitLayout snap = layout();
        int boxSize = snap.slotSize();
        int rightArea = Math.round(Mth.lerp(drawerAnimValue,
                this.width - snap.pad() - 8, snap.list().x() - 10));
        int leftArea = snap.pad() + STAT_HANDLE_W + 8;

        long now = System.nanoTime();
        float dt = lastCalloutFrameNs == 0L ? 0.016f
                : Mth.clamp((now - lastCalloutFrameNs) / 1_000_000_000f, 0.001f, 0.06f);
        lastCalloutFrameNs = now;
        float smooth = ZtConfig.MOTION.get() == ZtConfig.Motion.OFF
                ? 1f
                : (1f - (float) Math.exp(-dt / 0.042f));

        // 1. 收集支持的所有槽位与实时 3D 投影锚点
        List<AttachmentType> topTypes = new ArrayList<>();
        List<AttachmentType> bottomTypes = new ArrayList<>();
        EnumMap<AttachmentType, AttachmentAnchors.ScreenPoint> anchors = new EnumMap<>(AttachmentType.class);

        float gunMinY = this.height * 0.44f;
        float gunMaxY = this.height * 0.56f;
        boolean hasProjected = false;

        for (AttachmentType t : TOP_CALLOUT_ORDER) {
            if (iGun.allowAttachmentType(gun, t)) {
                topTypes.add(t);
                AttachmentAnchors.ScreenPoint pt = AttachmentAnchors.get(t, this.width, this.height);
                anchors.put(t, pt);
                if (pt.projected()) {
                    gunMinY = hasProjected ? Math.min(gunMinY, pt.y()) : pt.y();
                    gunMaxY = hasProjected ? Math.max(gunMaxY, pt.y()) : pt.y();
                    hasProjected = true;
                }
            }
        }
        for (AttachmentType t : BOTTOM_CALLOUT_ORDER) {
            if (iGun.allowAttachmentType(gun, t)) {
                bottomTypes.add(t);
                AttachmentAnchors.ScreenPoint pt = AttachmentAnchors.get(t, this.width, this.height);
                anchors.put(t, pt);
                if (pt.projected()) {
                    gunMinY = hasProjected ? Math.min(gunMinY, pt.y()) : pt.y();
                    gunMaxY = hasProjected ? Math.max(gunMaxY, pt.y()) : pt.y();
                    hasProjected = true;
                }
            }
        }
        for (AttachmentType t : SLOT_TYPES) {
            if (!anchors.containsKey(t) && iGun.allowAttachmentType(gun, t)) {
                bottomTypes.add(t);
                AttachmentAnchors.ScreenPoint pt = AttachmentAnchors.get(t, this.width, this.height);
                anchors.put(t, pt);
                if (pt.projected()) {
                    gunMinY = hasProjected ? Math.min(gunMinY, pt.y()) : pt.y();
                    gunMaxY = hasProjected ? Math.max(gunMaxY, pt.y()) : pt.y();
                    hasProjected = true;
                }
            }
        }

        // 2. 转动视角与特写切镜时按真实 3D 投影 X 动态排序（防止引导线交叉打结），再做 1D 排斥解算保证方格不重叠！
        boolean closeup = activeSlot != AttachmentType.NONE;
        float viewLeft = 6f;
        float viewRight = rightArea + 8f;
        float viewTop = 22f;
        float viewBottom = this.height - 10f;

        topTypes.sort(Comparator.comparingDouble(t -> anchors.get(t).rawX()));
        int minTopY = snap.compact() ? 30 : 36;
        int maxTopY = Math.max(minTopY, Math.round(this.height * (closeup ? 0.44f : 0.38f)) - boxSize);
        int baseTopY = Mth.clamp(Math.round(gunMinY) - boxSize - (closeup ? 22 : 26), minTopY, maxTopY);
        int[] topWidths = calloutBoxWidths(topTypes, boxSize);
        float[] topX = solveCalloutRowX(topTypes, topWidths, anchors, leftArea, rightArea);
        for (int i = 0; i < topTypes.size(); i++) {
            AttachmentType t = topTypes.get(i);
            AttachmentAnchors.ScreenPoint pt = anchors.get(t);
            boolean visible = pt.inside(viewLeft, viewTop, viewRight, viewBottom);
            int archOffset = (!closeup && topTypes.size() >= 3 && (i == 0 || i == topTypes.size() - 1)) ? 7 : 0;
            int followY = visible ? Math.round((pt.y() - gunMinY) * (t == activeSlot ? 0.35f : 0.16f)) : 0;
            int safeAbove = visible ? Math.max(minTopY, Math.round(pt.y()) - boxSize - 16) : minTopY;
            float targetY = visible
                    ? Mth.clamp(baseTopY + followY + archOffset, minTopY, Math.min(maxTopY, safeAbove))
                    : minTopY;
            float[] pos = smoothCalloutPos(t, topX[i], targetY, smooth);
            calloutNodes.add(new CalloutNode(t, SLOT_TYPES.indexOf(t) + 1,
                    new Rect(Math.round(pos[0]), Math.round(pos[1]), topWidths[i], boxSize),
                    pt.x(), pt.y(), pt.rawX(), pt.rawY(), true, visible || t == activeSlot, pt.projected()));
        }

        // 3. 底部槽位：同样跟随 3D 骨骼与特写镜头平滑调整，并自动避让左下属性面板和右侧抽屉
        bottomTypes.sort(Comparator.comparingDouble(t -> anchors.get(t).rawX()));
        int[] botWidths = calloutBoxWidths(bottomTypes, boxSize);
        int totalBotW = 0;
        for (int w : botWidths) {
            totalBotW += w;
        }
        int statRight = Math.round(Mth.lerp(statAnimValue,
                STAT_HANDLE_W + 10, snap.statPanel().x() + snap.statPanel().w() + STAT_HANDLE_W + 14));
        int bottomLeft = Math.max(snap.pad() + STAT_HANDLE_W + 8,
                Math.min(rightArea - totalBotW - 10, statRight));
        int maxBotY = this.height - boxSize - (snap.compact() ? 10 : 15);
        int minBotY = Math.min(maxBotY, Math.max(Math.round(this.height * (closeup ? 0.56f : 0.62f)), Math.round(gunMaxY) + 20));
        float[] botX = solveCalloutRowX(bottomTypes, botWidths, anchors, bottomLeft, rightArea);
        for (int i = 0; i < bottomTypes.size(); i++) {
            AttachmentType t = bottomTypes.get(i);
            AttachmentAnchors.ScreenPoint pt = anchors.get(t);
            boolean visible = pt.inside(viewLeft, viewTop, viewRight, viewBottom);
            int followY = visible ? Math.round((pt.y() - gunMaxY) * (t == activeSlot ? 0.30f : 0.14f)) : 0;
            int safeBelow = visible ? Math.min(maxBotY, Math.max(minBotY, Math.round(pt.y()) + 18)) : maxBotY;
            float targetY = visible
                    ? Mth.clamp(minBotY + followY, safeBelow, maxBotY)
                    : maxBotY;
            float[] pos = smoothCalloutPos(t, botX[i], targetY, smooth);
            calloutNodes.add(new CalloutNode(t, SLOT_TYPES.indexOf(t) + 1,
                    new Rect(Math.round(pos[0]), Math.round(pos[1]), botWidths[i], boxSize),
                    pt.x(), pt.y(), pt.rawX(), pt.rawY(), false, visible || t == activeSlot, pt.projected()));
        }
    }

    /** 统一浮卡宽度（顶标与下方装备格严格等宽对齐，引导线精确落在卡片中心）。 */
    private int[] calloutBoxWidths(List<AttachmentType> types, int minBoxSize) {
        int[] widths = new int[types.size()];
        float labelScale = 0.60f;
        for (int i = 0; i < types.size(); i++) {
            AttachmentType t = types.get(i);
            int hotkey = SLOT_TYPES.indexOf(t) + 1;
            int numW = Math.round(this.font.width(String.valueOf(hotkey)) * labelScale);
            int nameW = Math.round(this.font.width(" " + slotName(t)) * labelScale);
            widths[i] = Math.max(minBoxSize, 8 + numW + nameW + 5);
        }
        return widths;
    }

    /**
     * 1D 弹簧排斥排版：让每个浮框尽量贴近其 3D 骨骼投影 X，同时通过多轮成对分离保证互不重叠、不越界。
     */
    private float[] solveCalloutRowX(List<AttachmentType> types, int[] widths,
                                     EnumMap<AttachmentType, AttachmentAnchors.ScreenPoint> anchors,
                                     int left, int right) {
        int n = types.size();
        float[] xs = new float[n];
        if (n == 0) {
            return xs;
        }
        float totalW = 0f;
        for (int w : widths) {
            totalW += w;
        }
        float avail = Math.max(0f, (right - left) - totalW);
        float gapMin = n <= 1 ? 0f : Math.min(14f, Math.max(4f, avail / (n - 1)));
        if (n > 1 && gapMin * (n - 1) > avail) {
            gapMin = avail / (n - 1);
        }
        for (int i = 0; i < n; i++) {
            AttachmentAnchors.ScreenPoint pt = anchors.get(types.get(i));
            float maxX = Math.max(left, right - widths[i]);
            xs[i] = Mth.clamp(pt.x() - widths[i] * 0.5f, left, maxX);
        }
        for (int iter = 0; iter < 8; iter++) {
            for (int i = 0; i < n - 1; i++) {
                float minNext = xs[i] + widths[i] + gapMin;
                if (xs[i + 1] < minNext) {
                    float push = (minNext - xs[i + 1]) * 0.5f;
                    xs[i] -= push;
                    xs[i + 1] += push;
                }
            }
            for (int i = 0; i < n; i++) {
                float maxX = Math.max(left, right - widths[i]);
                xs[i] = Mth.clamp(xs[i], left, maxX);
            }
        }
        // 前后扫一遍确保靠边时绝对不重叠
        for (int i = 1; i < n; i++) {
            float minNext = xs[i - 1] + widths[i - 1] + gapMin;
            if (xs[i] < minNext) {
                xs[i] = Math.min(Math.max(left, right - widths[i]), minNext);
            }
        }
        for (int i = n - 2; i >= 0; i--) {
            float maxPrev = xs[i + 1] - widths[i] - gapMin;
            if (xs[i] > maxPrev) {
                xs[i] = Math.max(left, maxPrev);
            }
        }
        return xs;
    }

    private float[] smoothCalloutPos(AttachmentType type, float targetX, float targetY, float alpha) {
        float[] cur = smoothedBoxPos.get(type);
        if (cur == null || alpha >= 0.99f) {
            float[] fresh = new float[]{targetX, targetY};
            smoothedBoxPos.put(type, fresh);
            return fresh;
        }
        cur[0] = Mth.lerp(alpha, cur[0], targetX);
        cur[1] = Mth.lerp(alpha, cur[1], targetY);
        return cur;
    }

    /** 浮动槽位完整点击与悬停热区（包含主方格与上方 8px 等宽标题条）。 */
    private Rect calloutHitRect(CalloutNode node) {
        Rect box = node.box();
        return new Rect(box.x(), box.y() - 8, box.w(), box.h() + 8);
    }

    private void drawTarkovCalloutSlots(GuiGraphics graphics, int mouseX, int mouseY) {
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            return;
        }
        AttachmentType current = activeSlot;
        RefitLayout snap = layout();
        int scissorRight = drawerAnimValue > 0.01f
                ? Math.max(0, Math.round(Mth.lerp(drawerAnimValue, this.width, snap.list().x())))
                : this.width;

        // 第一遍：绘制所有挂点的无缝折线引导线与目标锚点；
        // 用右侧抽屉左边界裁剪，特写镜下即使某非激活槽位落到抽屉后方也能自然延展并隐入抽屉，不会断线悬空或穿屏
        graphics.enableScissor(0, 0, scissorRight, this.height);
        for (CalloutNode node : calloutNodes) {
            if (!node.anchorVisible() && !node.anchorProjected()) {
                continue;
            }
            AttachmentType type = node.type();
            Rect box = node.box();
            boolean isCurrent = type == current;
            boolean hovered = !dragging && !presetMenuOpen && calloutHitRect(node).contains(mouseX, mouseY);
            float ax = node.anchorVisible() ? node.anchorX() : node.rawAnchorX();
            float ay = node.anchorVisible() ? node.anchorY() : node.rawAnchorY();

            int baseAlpha = node.anchorVisible() ? (isCurrent ? 0xF2 : (hovered ? 0xDC : 0xB4)) : 0x58;
            int lineRgb = isCurrent ? ACCENT : (hovered ? TEXT : 0xE2E6E0);
            int lineColor = ZtTheme.withAlpha(lineRgb, baseAlpha);
            float thickness = isCurrent ? 1.55f : (hovered ? 1.4f : 1.25f);

            float cardLeft = box.x();
            float cardRight = box.x() + box.w();
            float cardTop = box.y() - 8f;
            float cardBot = box.y() + box.h();
            float cardCx = cardLeft + box.w() * 0.5f;
            float cardCy = (cardTop + cardBot) * 0.5f;

            if (ay >= cardBot + 2f) {
                if (Math.abs(ax - cardCx) < 1.5f) {
                    drawLine(graphics, cardCx, cardBot, ax, ay, thickness, lineColor);
                } else {
                    float stem = Math.min(6f, (ay - cardBot) * 0.45f);
                    drawLeaderPolyline(graphics, cardCx, cardBot, cardCx, cardBot + stem, ax, ay, thickness, lineColor);
                }
            } else if (ay <= cardTop - 2f) {
                if (Math.abs(ax - cardCx) < 1.5f) {
                    drawLine(graphics, cardCx, cardTop, ax, ay, thickness, lineColor);
                } else {
                    float stem = Math.min(6f, (cardTop - ay) * 0.45f);
                    drawLeaderPolyline(graphics, cardCx, cardTop, cardCx, cardTop - stem, ax, ay, thickness, lineColor);
                }
            } else if (ax < cardLeft) {
                float stem = Math.min(6f, (cardLeft - ax) * 0.45f);
                drawLeaderPolyline(graphics, cardLeft, cardCy, cardLeft - stem, cardCy, ax, ay, thickness, lineColor);
            } else if (ax > cardRight) {
                float stem = Math.min(6f, (ax - cardRight) * 0.45f);
                drawLeaderPolyline(graphics, cardRight, cardCy, cardRight + stem, cardCy, ax, ay, thickness, lineColor);
            }

            if (node.anchorVisible()) {
                int dotColor = isCurrent ? ACCENT : (hovered ? TEXT : 0xF0EFECE4);
                drawAnchorDot(graphics, Math.round(ax), Math.round(ay), dotColor, isCurrent || hovered);
            }
        }
        graphics.disableScissor();

        // 第二遍：极简高定塔科夫浮动槽位卡（等宽顶标 + 5×5 槽位剪影微标 + 内凹玻璃方格）
        for (CalloutNode node : calloutNodes) {
            AttachmentType type = node.type();
            Rect box = node.box();
            boolean isCurrent = type == current;
            boolean hovered = !dragging && !presetMenuOpen && calloutHitRect(node).contains(mouseX, mouseY);
            ItemStack installed = iGun.getAttachment(gun, type);
            boolean hasMod = !installed.isEmpty();

            String numTag = String.valueOf(node.hotkey());
            String nameTag = slotName(type);
            String adapterName = activeAdapterNames.get(type);
            float labelScale = 0.60f;
            int headerW = box.w();
            int tagX = box.x();
            int tagY = box.y() - 8;

            // 克制投影 + 磨砂高斯毛玻璃底，确保在亮天/草地与枪身上仍具备高级层深
            graphics.fill(box.x() + 1, tagY + 1, box.x() + headerW + 1, box.y() + box.h() + 1, 0x3C000000);
            boolean frosted = blurActive();
            if (frosted) {
                blurBackdrop(graphics, box.x(), tagY, headerW, box.h() + 8);
            }

            // 8px 纤薄等宽顶标：5×5 槽位微图标 + 沙金热键 + 精炼槽位名
            int headerTop = isCurrent ? ZtTheme.withAlpha(ACCENT, 0x48)
                    : (hovered ? (frosted ? 0xB8222622 : 0xE2222622) : (frosted ? 0xA8131613 : 0xD8131613));
            int headerBot = isCurrent ? ZtTheme.withAlpha(ACCENT, 0x22)
                    : (hovered ? (frosted ? 0xB8141714 : 0xE2141714) : (frosted ? 0xA80B0D0B : 0xD80B0D0B));
            graphics.fillGradient(tagX, tagY, tagX + headerW, tagY + 8, headerTop, headerBot);
            int frameColor = isCurrent ? ACCENT : (hovered ? 0xCCFFFFFF : 0x90646962);
            graphics.fill(tagX, tagY, tagX + headerW, tagY + 1, frameColor);
            graphics.fill(tagX, tagY, tagX + 1, tagY + 8, frameColor);
            graphics.fill(tagX + headerW - 1, tagY, tagX + headerW, tagY + 8, frameColor);

            drawIconSlot(graphics, tagX + 2, tagY + 2, type,
                    isCurrent ? TEXT : (hovered ? ACCENT_LIGHT : ZtTheme.withAlpha(ACCENT, 0xC8)));

            PoseStack pose = graphics.pose();
            pose.pushPose();
            pose.translate(tagX + 9f, tagY + 2f, 0);
            pose.scale(labelScale, labelScale, 1f);
            graphics.drawString(this.font, numTag, 0, 0, isCurrent ? TEXT : ACCENT, false);
            graphics.drawString(this.font, " " + nameTag, this.font.width(numTag), 0,
                    isCurrent ? TEXT : (hovered ? TEXT : TEXT_DIM), false);
            pose.popPose();

            // 主方格：深曜石雾面毛玻璃 + 1px 内凹暗槽 + 发丝外框
            int bodyTop = isCurrent ? ZtTheme.withAlpha(ACCENT, 0x2C)
                    : (hovered ? (frosted ? 0xA6191D19 : 0xD4191D19) : (frosted ? 0x940B0D0B : 0xC60B0D0B));
            int bodyBot = isCurrent ? ZtTheme.withAlpha(ACCENT, 0x16)
                    : (hovered ? (frosted ? 0xAC0F120F : 0xD40F120F) : (frosted ? 0x9E070907 : 0xC6070907));
            graphics.fillGradient(box.x(), box.y(), box.x() + box.w(), box.y() + box.h(), bodyTop, bodyBot);
            graphics.fill(box.x() + 1, box.y() + 1, box.x() + box.w() - 1, box.y() + 2, 0x4C000000);
            graphics.fill(box.x() + 1, box.y() + 1, box.x() + 2, box.y() + box.h() - 1, 0x3C000000);
            roundedBorder(graphics, box.x(), box.y(), box.w(), box.h(), frameColor);

            // 选中或悬停点亮 3px 精密短角标
            if (isCurrent || hovered) {
                int tick = isCurrent ? ACCENT : WHITE_OVERLAY;
                int x0 = box.x(), y0 = box.y(), x1 = box.x() + box.w(), y1 = box.y() + box.h();
                graphics.fill(x0, y0, x0 + 3, y0 + 1, tick);
                graphics.fill(x0, y0, x0 + 1, y0 + 3, tick);
                graphics.fill(x1 - 3, y0, x1, y0 + 1, tick);
                graphics.fill(x1 - 1, y0, x1, y0 + 3, tick);
                graphics.fill(x0, y1 - 1, x0 + 3, y1, tick);
                graphics.fill(x0, y1 - 3, x0 + 1, y1, tick);
                graphics.fill(x1 - 3, y1 - 1, x1, y1, tick);
                graphics.fill(x1 - 1, y1 - 3, x1, y1, tick);
            }

            if (hasMod) {
                int iconSize = box.h() - 6;
                float itemScale = iconSize / 16f;
                pose.pushPose();
                pose.translate(box.x() + (box.w() - iconSize) * 0.5f, box.y() + 3f, 0);
                pose.scale(itemScale, itemScale, 1f);
                graphics.renderItem(installed, 0, 0);
                pose.popPose();
            } else {
                int mx = box.x() + box.w() / 2;
                int my = box.y() + box.h() / 2;
                graphics.fill(mx - 3, my, mx + 4, my + 1, 0x16FFFFFF);
                graphics.fill(mx, my - 3, mx + 1, my + 4, 0x16FFFFFF);
                String emptyText = I18n.get("gui.z_tweaks.refit.slot.empty");
                float emptyScale = 0.54f;
                int ew = Math.round(this.font.width(emptyText) * emptyScale);
                pose.pushPose();
                pose.translate(box.x() + (box.w() - ew) * 0.5f, box.y() + (box.h() - 4.5f) * 0.5f, 0);
                pose.scale(emptyScale, emptyScale, 1f);
                graphics.drawString(this.font, emptyText, 0, 0, TEXT_MUTED, false);
                pose.popPose();
            }

            // 左下角 2×2 状态微灯（绿=已装，沙金=选中，灰=空）；右下角 2×2 钢蓝灯（1.2.0 增高架）
            int cornerColor = isCurrent ? ACCENT : (hasMod ? OWNED_HIGHLIGHT : 0x775C625C);
            graphics.fill(box.x() + 2, box.y() + box.h() - 4, box.x() + 4, box.y() + box.h() - 2, cornerColor);
            if (adapterName != null) {
                graphics.fill(box.x() + box.w() - 4, box.y() + box.h() - 4,
                        box.x() + box.w() - 2, box.y() + box.h() - 2, EXTERNAL_COLOR);
            }

            if (hovered) {
                StringBuilder tip = new StringBuilder(slotName(type));
                if (hasMod) {
                    tip.append(" · ").append(nameOf(installed));
                    tip.append("\n").append(I18n.get("gui.z_tweaks.refit.tip.right_click_unload"));
                }
                if (adapterName != null) {
                    tip.append("\n").append(I18n.get("gui.z_tweaks.refit.adapter.title"))
                            .append(": ").append(adapterName);
                }
                tooltip(Component.literal(tip.toString()), mouseX, mouseY);
            }
        }
    }

    // ---------------------------------------------------------------- 左下塔科夫条形属性面板（平滑横向收起，高度恒定）

    private void drawStatPanel(GuiGraphics graphics, int mouseX, int mouseY) {
        Rect actual = activeStatPanelRect();
        int panelX = actual.x();
        int panelY = actual.y();
        int panelW = actual.w();
        int actualH = actual.h();

        // 1. 面板主体（平滑向左缩进屏幕左缘，收起过程自动裁剪于屏幕边界内）
        if (statAnimValue > 0.01f) {
            int clipRight = Math.max(0, panelX + panelW);
            if (clipRight > 0) {
                graphics.enableScissor(0, Math.max(0, panelY - 2), clipRight, Math.min(this.height, panelY + actualH + 2));
                panel(graphics, panelX, panelY, panelW, actualH);
                graphics.fill(panelX + 1, panelY + 1, panelX + 2, panelY + STAT_HEADER_H - 1, ACCENT);

                // 15px 精简顶栏：开火模式微胶囊 + 子弹微标弹容 + 右对齐模式名
                int hx = panelX + 5;
                int hy = panelY + 2;
                float hdrScale = 0.70f;
                PoseStack pose = graphics.pose();
                if (!headerFireMode.isEmpty()) {
                    int fmW = Math.min(44, Math.round(this.font.width(headerFireMode) * hdrScale) + 8);
                    fireModeButtonRect = new Rect(hx, hy, fmW, 10);
                    boolean fmHover = !dragging && statAnimValue > 0.8f && fireModeButtonRect.contains(mouseX, mouseY);
                    roundedFill(graphics, hx, hy, fmW, 10, fmHover ? BADGE_BG_ACTIVE : BADGE_BG);
                    roundedBorder(graphics, hx, hy, fmW, 10, fmHover ? ACCENT : HAIRLINE);
                    String fmText = truncate(headerFireMode, (int) ((fmW - 4) / hdrScale));
                    int fmTw = Math.round(this.font.width(fmText) * hdrScale);
                    pose.pushPose();
                    pose.translate(hx + (fmW - fmTw) * 0.5f, hy + 2.4f, 0);
                    pose.scale(hdrScale, hdrScale, 1f);
                    graphics.drawString(this.font, fmText, 0, 0, fmHover ? ACCENT : TEXT, false);
                    pose.popPose();
                    if (fmHover) {
                        tooltip(Component.literal(I18n.get("gui.z_tweaks.refit.fire_mode.tip")), mouseX, mouseY);
                    }
                    hx += fmW + 5;
                } else {
                    fireModeButtonRect = new Rect(0, 0, 0, 0);
                }
                if (headerAmmoCapacity > 0) {
                    drawIconBullet(graphics, hx, hy + 2, ZtTheme.withAlpha(ACCENT, 0xCC));
                    pose.pushPose();
                    pose.translate(hx + 7f, hy + 2.4f, 0);
                    pose.scale(hdrScale, hdrScale, 1f);
                    graphics.drawString(this.font, String.valueOf(headerAmmoCapacity), 0, 0, TEXT_DIM, false);
                    pose.popPose();
                }
                String modeTag = I18n.get(previewingCandidate
                        ? "gui.z_tweaks.refit.stats.compare"
                        : "gui.z_tweaks.refit.stats.title");
                int modeW = Math.round(this.font.width(modeTag) * hdrScale);
                pose.pushPose();
                pose.translate(panelX + panelW - modeW - 5, hy + 2.4f, 0);
                pose.scale(hdrScale, hdrScale, 1f);
                graphics.drawString(this.font, modeTag, 0, 0,
                        previewingCandidate ? ACCENT : TEXT_MUTED, false);
                pose.popPose();
                graphics.fill(panelX + 3, panelY + STAT_HEADER_H - 1,
                        panelX + panelW - 3, panelY + STAT_HEADER_H, HAIRLINE);

                // 条形属性规格表（每行含 5×5 塔科夫语义微图标 + 0.66x 精致排版 + 3px 高光凹槽进度条）
                int bodyTop = panelY + STAT_HEADER_H + 1;
                int bodyH = actualH - STAT_HEADER_H - 4;
                int visible = Math.max(1, bodyH / STAT_ROW_H);
                int maxScroll = Math.max(0, statBars.size() - visible);
                statScroll = Mth.clamp(statScroll, 0, maxScroll);

                int innerW = panelW - 10;
                int iconSlotW = 8;
                int labelW = Math.round((innerW - iconSlotW) * 0.30f);
                int valueW = Math.round((innerW - iconSlotW) * 0.34f);
                int barW = Math.max(22, innerW - iconSlotW - labelW - valueW - 6);
                int barX = panelX + 5 + iconSlotW + labelW + 3;
                int valueRight = panelX + panelW - 5;

                graphics.disableScissor();
                graphics.enableScissor(Math.max(0, panelX + 2), bodyTop,
                        Math.max(0, panelX + panelW - 2), bodyTop + visible * STAT_ROW_H);
                float textScale = 0.66f;
                for (int i = 0; i < visible && statScroll + i < statBars.size(); i++) {
                    StatBarRow row = statBars.get(statScroll + i);
                    int ry = bodyTop + i * STAT_ROW_H;

                    int stripe = (i % 2 == 0) ? 0x10FFFFFF : 0x05FFFFFF;
                    graphics.fill(panelX + 3, ry, panelX + panelW - 4, ry + STAT_ROW_H - 1, stripe);
                    graphics.fill(panelX + 3, ry + STAT_ROW_H - 1, panelX + panelW - 4, ry + STAT_ROW_H, 0x14FFFFFF);

                    if (previewingCandidate && row.changed()) {
                        int tint = row.better() ? 0x203AD65A : 0x20E04B46;
                        graphics.fill(panelX + 3, ry, panelX + panelW - 4, ry + STAT_ROW_H - 1, tint);
                        graphics.fill(panelX + 3, ry + 1, panelX + 4, ry + STAT_ROW_H - 2,
                                row.better() ? STAT_BAR_GOOD : STAT_BAR_BAD);
                    }

                    // 0) 5×5 塔科夫属性微图标
                    int iconColor = (previewingCandidate && row.changed())
                            ? (row.better() ? GOOD : BAD)
                            : ((previewingCandidate && !row.changed()) ? TEXT_MUTED : ZtTheme.withAlpha(ACCENT, 0xB0));
                    drawIconStat(graphics, panelX + 5, ry + 2, row.title(), iconColor);

                    // 1) 属性名
                    int labelColor = (previewingCandidate && !row.changed()) ? TEXT_MUTED : TEXT_DIM;
                    pose.pushPose();
                    pose.translate(panelX + 5 + iconSlotW, ry + 2.2f, 0);
                    pose.scale(textScale, textScale, 1f);
                    graphics.drawString(this.font, truncate(row.title(), (int) (labelW / textScale)),
                            0, 0, labelColor, false);
                    pose.popPose();

                    // 2) 3px 精炼塔科夫进度条（暗凹槽 + 钢蓝填充 + 顶部 1px 微高光 + 红绿增量 + 三分微刻度）
                    int barY = ry + 3;
                    int barH = 3;
                    graphics.fill(barX, barY, barX + barW, barY + barH, TRACK_BG);
                    if (!previewingCandidate) {
                        int basePx = (int) Math.round(row.basePct() * barW);
                        int currPx = (int) Math.round(row.currentPct() * barW);
                        int solidEnd = Math.min(basePx, currPx);
                        if (solidEnd > 0) {
                            graphics.fill(barX, barY, barX + solidEnd, barY + barH, STAT_BAR_BASE);
                            graphics.fill(barX, barY, barX + solidEnd, barY + 1, 0x24FFFFFF);
                        }
                        if (Math.abs(row.currentMod()) > 1.0E-6) {
                            boolean currGood = (row.currentMod() > 0) == row.positivelyBetter();
                            int segColor = currGood ? STAT_BAR_GOOD : STAT_BAR_BAD;
                            int segStart = Math.min(basePx, currPx);
                            int segEnd = Math.max(basePx, currPx);
                            if (segEnd - segStart < 2) {
                                segEnd = Math.min(barW, segStart + 2);
                            }
                            graphics.fill(barX + segStart, barY, barX + segEnd, barY + barH, segColor);
                        }
                    } else {
                        int currPx = (int) Math.round(row.currentPct() * barW);
                        int nextPx = (int) Math.round(row.previewPct() * barW);
                        int solidEnd = Math.min(currPx, nextPx);
                        int baseColor = row.changed() ? STAT_BAR_BASE : ZtTheme.withAlpha(STAT_BAR_BASE, 0x80);
                        if (solidEnd > 0) {
                            graphics.fill(barX, barY, barX + solidEnd, barY + barH, baseColor);
                        }
                        if (row.changed()) {
                            int segColor = row.better() ? STAT_BAR_GOOD : STAT_BAR_BAD;
                            int segStart = Math.min(currPx, nextPx);
                            int segEnd = Math.max(currPx, nextPx);
                            if (segEnd - segStart < 2) {
                                if (nextPx >= currPx) {
                                    segEnd = Math.min(barW, segStart + 2);
                                } else {
                                    segStart = Math.max(0, segEnd - 2);
                                }
                            }
                            graphics.fill(barX + segStart, barY, barX + segEnd, barY + barH, segColor);
                        }
                    }
                    for (int q = 1; q <= 3; q++) {
                        int qx = barX + (barW * q) / 4;
                        graphics.fill(qx, barY, qx + 1, barY + barH, 0x26000000);
                    }

                    // 3) 右侧精密数值
                    String valStr;
                    int valColor;
                    if (previewingCandidate && row.changed()) {
                        valStr = row.previewValue() + " (" + row.deltaText() + ")";
                        valColor = row.better() ? GOOD : BAD;
                    } else if (!previewingCandidate && Math.abs(row.currentMod()) > 1.0E-6) {
                        valStr = row.currentDisplay();
                        valColor = ((row.currentMod() > 0) == row.positivelyBetter()) ? GOOD : BAD;
                    } else {
                        valStr = row.currentDisplay();
                        valColor = previewingCandidate ? TEXT_MUTED : TEXT;
                    }
                    String fitVal = truncate(valStr, (int) (valueW / textScale));
                    int drawnValW = Math.round(this.font.width(fitVal) * textScale);
                    pose.pushPose();
                    pose.translate(valueRight - drawnValW, ry + 2.2f, 0);
                    pose.scale(textScale, textScale, 1f);
                    graphics.drawString(this.font, fitVal, 0, 0, valColor, false);
                    pose.popPose();
                }
                graphics.disableScissor();

                if (maxScroll > 0 && panelX + panelW - 3 >= 0) {
                    int trackX = panelX + panelW - 2;
                    int trackH = visible * STAT_ROW_H - 2;
                    graphics.fill(trackX, bodyTop, trackX + 1, bodyTop + trackH, TRACK_BG);
                    int thumbH = Math.max(8, trackH * visible / statBars.size());
                    int thumbY = bodyTop + Math.round((trackH - thumbH) * (statScroll / (float) maxScroll));
                    graphics.fill(trackX, thumbY, trackX + 1, thumbY + thumbH, ACCENT_MARK);
                }
            }
        } else {
            fireModeButtonRect = new Rect(0, 0, 0, 0);
        }

        // 2. 与属性面板完全等高的 9px 精工金属拉手（像素级锐利三角箭头 + 微防滑刻纹）
        Rect handle = statCollapseButtonRect();
        boolean toggleHover = !dragging && handle.contains(mouseX, mouseY);
        int hTop = toggleHover ? ZtTheme.withAlpha(ACCENT, 0x3C) : 0xE2161916;
        int hBot = toggleHover ? ZtTheme.withAlpha(ACCENT, 0x1A) : 0xE20A0C0A;
        graphics.fillGradient(handle.x(), handle.y(), handle.x() + handle.w(), handle.y() + handle.h(), hTop, hBot);
        int hBorder = toggleHover ? ACCENT : HAIRLINE;
        graphics.fill(handle.x(), handle.y(), handle.x() + handle.w(), handle.y() + 1, hBorder);
        graphics.fill(handle.x(), handle.y() + handle.h() - 1, handle.x() + handle.w(), handle.y() + handle.h(), hBorder);
        graphics.fill(handle.x() + handle.w() - 1, handle.y(), handle.x() + handle.w(), handle.y() + handle.h(), hBorder);
        graphics.fill(handle.x(), handle.y() + 1, handle.x() + 1, handle.y() + handle.h() - 1,
                statsCollapsed ? ZtTheme.withAlpha(ACCENT, toggleHover ? 0xEE : 0x88) : HAIRLINE);

        int midY = handle.y() + handle.h() / 2;
        drawIconArrow(graphics, handle.x() + 2, midY - 3, statsCollapsed,
                toggleHover ? ACCENT : TEXT_DIM);
        int gripColor = toggleHover ? ZtTheme.withAlpha(ACCENT, 0x99) : 0x48889088;
        for (int g = 0; g < 3; g++) {
            int gyUp = midY - 10 - g * 3;
            int gyDn = midY + 9 + g * 3;
            if (gyUp > handle.y() + 4) {
                graphics.fill(handle.x() + 2, gyUp, handle.x() + handle.w() - 2, gyUp + 1, gripColor);
            }
            if (gyDn < handle.y() + handle.h() - 4) {
                graphics.fill(handle.x() + 2, gyDn, handle.x() + handle.w() - 2, gyDn + 1, gripColor);
            }
        }
        if (toggleHover) {
            tooltip(Component.literal(I18n.get(statsCollapsed
                    ? "gui.z_tweaks.refit.stats.expand"
                    : "gui.z_tweaks.refit.stats.collapse")), mouseX, mouseY);
        }
    }

    /** 当前动画帧的属性面板外框（收起/展开过程中上下高度与 Y 坐标恒定，仅 X 平滑滑动）。 */
    private Rect activeStatPanelRect() {
        RefitLayout snap = layout();
        Rect box = snap.statPanel();
        int contentRows = Math.max(1, statBars.size());
        int idealH = STAT_HEADER_H + contentRows * STAT_ROW_H + 8;
        int actualH = Math.min(box.h(), Math.max(54, idealH));
        int panelY = box.y() + box.h() - actualH;
        int panelX = Math.round(Mth.lerp(statAnimValue, -box.w(), box.x()));
        return new Rect(panelX, panelY, box.w(), actualH);
    }

    /** 与属性面板完全等高的收起/展开拉手，收起后紧贴左屏幕边缘（x = 0）。 */
    private Rect statCollapseButtonRect() {
        Rect actual = activeStatPanelRect();
        return new Rect(actual.x() + actual.w(), actual.y(), STAT_HANDLE_W, actual.h());
    }

    // ---------------------------------------------------------------- 右侧塔科夫配件抽屉（增高架 + 变体 + 候选 + 动作）

    private boolean candidateListVisible() {
        return activeSlot != AttachmentType.NONE;
    }

    /** 右侧抽屉在滑入/滑出动画中的水平位移（0 = 完全展开，>0 = 向右侧屏幕外滑出）。 */
    private int drawerOffsetX() {
        RefitLayout snap = layout();
        return Math.round((1f - drawerAnimValue) * (snap.list().w() + snap.pad() + 8));
    }

    private Rect listRect() {
        return layout().list();
    }

    private Rect searchRect() {
        return layout().search();
    }

    private Rect sortRect() {
        return layout().sortButton();
    }

    private Rect installRect() {
        return layout().install();
    }

    private Rect unloadRect() {
        return layout().unload();
    }

    private Rect animatedListRect() {
        Rect r = listRect();
        return new Rect(r.x() + drawerOffsetX(), r.y(), r.w(), r.h());
    }

    private Rect animatedSearchRect() {
        Rect r = searchRect();
        return new Rect(r.x() + drawerOffsetX(), r.y(), r.w(), r.h());
    }

    private Rect animatedSortRect() {
        Rect r = sortRect();
        return new Rect(r.x() + drawerOffsetX(), r.y(), r.w(), r.h());
    }

    private Rect animatedInstallRect() {
        Rect r = installRect();
        return new Rect(r.x() + drawerOffsetX(), r.y(), r.w(), r.h());
    }

    private Rect animatedUnloadRect() {
        Rect r = unloadRect();
        return new Rect(r.x() + drawerOffsetX(), r.y(), r.w(), r.h());
    }

    private Rect drawerCloseRect() {
        Rect list = animatedListRect();
        return new Rect(list.x() + list.w() - 15, list.y() + 3, 11, 10);
    }

    private int candidateRowsTop() {
        return listRect().y() + layout().listHeader() + subPanelHeight;
    }

    private int candidateRowsBottom() {
        return searchRect().y() - MINI_CARD_H - 4;
    }

    private int visibleRows() {
        return Math.max(1, (candidateRowsBottom() - candidateRowsTop()) / layout().rowH());
    }

    private Rect rowRect(Rect list, int i) {
        return new Rect(list.x() + 3, candidateRowsTop() + i * layout().rowH(),
                list.w() - 6, layout().rowH() - 2);
    }

    private void drawCandidateDrawer(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        Rect list = animatedListRect();
        int x = list.x();
        int y = list.y();
        int right = x + list.w();
        LocalPlayer player = getMinecraft().player;
        boolean creative = player != null && player.isCreative();
        boolean liberate = liberateActive();

        panel(graphics, x, y, list.w(), list.h());

        // 1. 抽屉标题栏（含数量徽标与关闭按钮 ×）
        ThemeChrome.TitleBar titleBar = chrome().titleBar();
        boolean texturedTitle = titleBar.slice() != null;
        int titleColor = ACCENT;
        if (texturedTitle) {
            ThemeChrome.NineSlice slice = titleBar.slice();
            graphics.blitNineSliced(slice.texture(), x + 1, y + 1, list.w() - 2,
                    layout().listHeader() - 1, slice.left(), slice.top(), slice.right(), slice.bottom(),
                    slice.width(), slice.height(), slice.u(), slice.v());
            titleColor = ZtUi.theme().onLightPanel() ? TEXT : ACCENT_LIGHT;
        } else if (titleBar.style() == ThemeChrome.TitleStyle.BANNER) {
            graphics.fillGradient(x + 1, y + 1, right - 1, y + layout().listHeader() - 1,
                    ZtTheme.withAlpha(ACCENT, 0x38), ZtTheme.withAlpha(ACCENT, 0x10));
            titleColor = ZtUi.theme().onLightPanel() ? TEXT : ACCENT_LIGHT;
        }
        AttachmentType shownSlot = drawerRenderSlot != AttachmentType.NONE ? drawerRenderSlot : activeSlot;
        Rect closeBtn = drawerCloseRect();
        boolean closeHover = !dragging && drawerAnimValue > 0.7f && closeBtn.contains(mouseX, mouseY);
        roundedFill(graphics, closeBtn.x(), closeBtn.y(), closeBtn.w(), closeBtn.h(),
                closeHover ? ZtTheme.withAlpha(BAD, 0x4A) : BADGE_BG);
        roundedBorder(graphics, closeBtn.x(), closeBtn.y(), closeBtn.w(), closeBtn.h(),
                closeHover ? BAD : HAIRLINE);
        drawIconClose(graphics, closeBtn.x() + 3, closeBtn.y() + 2, closeHover ? TEXT : TEXT_DIM);

        String count = String.valueOf(candidates.size());
        float badgeScale = 0.74f;
        int badgeW = Math.round(this.font.width(count) * badgeScale) + 7;
        int badgeX = closeBtn.x() - 3 - badgeW;
        drawIconSlot(graphics, x + 5, y + 5, shownSlot, ACCENT);
        String title = slotName(shownSlot) + " · " + I18n.get("gui.z_tweaks.refit.candidates.title");
        float titleScale = 0.80f;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(x + 13f, y + 4.2f, 0);
        pose.scale(titleScale, titleScale, 1f);
        graphics.drawString(this.font, truncate(title, Math.max(20, (int) ((badgeX - (x + 13) - 4) / titleScale))),
                0, 0, titleColor, false);
        pose.popPose();

        roundedFill(graphics, badgeX, y + 3, badgeW, 9, BADGE_BG);
        roundedBorder(graphics, badgeX, y + 3, badgeW, 9, HAIRLINE);
        pose.pushPose();
        pose.translate(badgeX + (badgeW - this.font.width(count) * badgeScale) * 0.5f, y + 4.5f, 0);
        pose.scale(badgeScale, badgeScale, 1f);
        graphics.drawString(this.font, count, 0, 0, TEXT_DIM, false);
        pose.popPose();
        if (!texturedTitle) {
            int ruleY = y + layout().listHeader() - 1;
            graphics.fill(x + 4, ruleY, right - 4, ruleY + 1, HAIRLINE);
            graphics.fill(x + 4, ruleY, Math.min(x + 24, right - 4), ruleY + 1, ZtTheme.withAlpha(ACCENT, 0xBB));
        }

        // 2. TACZ 1.2.0 瞄准镜增高架（Slot Adapters）& 变体（Variants）子栏
        drawSlotSubOptions(graphics, mouseX, mouseY);

        // 3. 候选配件列表（精致 17px 行高 + 0.78x 纤细字体 + 12px 居中微缩图标格）
        int rowsTop = candidateRowsTop();
        int rows = visibleRows();
        int maxScroll = Math.max(0, candidates.size() - rows);
        scroll = Mth.clamp(scroll, 0, maxScroll);
        hoveredRow = -1;

        if (candidates.isEmpty()) {
            String key = !searchQuery.isBlank()
                    ? "gui.z_tweaks.refit.candidates.no_match"
                    : (whitelistEmpty(heldGunId())
                    ? "gui.z_tweaks.refit.blocked.slot"
                    : "gui.z_tweaks.refit.candidates.empty");
            pose.pushPose();
            pose.translate(x + 6f, rowsTop + 5f, 0);
            pose.scale(0.76f, 0.76f, 1f);
            graphics.drawString(this.font, I18n.get(key), 0, 0, TEXT_MUTED, false);
            pose.popPose();
        }

        int clipL = Math.min(this.width, Math.max(0, x + 1));
        int clipR = Math.min(this.width, Math.max(clipL, right - 1));
        graphics.enableScissor(clipL, rowsTop, clipR, rowsTop + rows * layout().rowH());
        float nameScale = 0.78f;
        float pillScale = 0.66f;
        for (int i = 0; i < rows && scroll + i < candidates.size(); i++) {
            int index = scroll + i;
            Rect row = rowRect(list, i);
            boolean isSelected = index == selected;
            boolean hovered = !dragging && drawerAnimValue > 0.6f && row.contains(mouseX, mouseY);
            if (hovered) {
                hoveredRow = index;
            }
            Candidate entry = candidates.get(index);
            boolean owned = entry.invSlot() >= 0;
            boolean fromExternal = !owned && entry.external() != null;
            boolean canInstall = canInstallCandidate(entry, creative, liberate);

            if (index == cachedFirstCreative || index == cachedFirstBlocked) {
                graphics.fill(row.x() + 2, row.y() - 2, row.x() + row.w() - 2, row.y() - 1,
                        index == cachedFirstBlocked ? DIVIDER : DIVIDER_SOFT);
            }

            if (isSelected) {
                switch (chrome().selection().style()) {
                    case FILL -> roundedFill(graphics, row.x(), row.y(), row.w(), row.h(),
                            ZtTheme.withAlpha(ACCENT, 0x48));
                    case GLOW -> {
                        roundedFill(graphics, row.x(), row.y(), row.w(), row.h(),
                                ZtTheme.withAlpha(ACCENT, 0x26));
                        roundedBorder(graphics, row.x(), row.y(), row.w(), row.h(), ACCENT);
                    }
                    default -> roundedFillGradient(graphics, row.x(), row.y(), row.w(), row.h(),
                            ACCENT_SOFT, ZtTheme.withAlpha(ACCENT, 0x12));
                }
            } else if (hovered) {
                roundedFill(graphics, row.x(), row.y(), row.w(), row.h(), HOVER_OVERLAY);
            } else if (owned && entry.allow() == AllowState.OK) {
                roundedFill(graphics, row.x(), row.y(), row.w(), row.h(), OWNED_ROW_TINT);
            }

            if (isSelected) {
                graphics.fill(row.x(), row.y() + 1, row.x() + 2, row.y() + row.h() - 1, ACCENT);
            } else if (owned && entry.allow() == AllowState.OK) {
                graphics.fill(row.x(), row.y() + 1, row.x() + 2, row.y() + row.h() - 1, OWNED_HIGHLIGHT);
            } else if (fromExternal && entry.allow() == AllowState.OK) {
                graphics.fill(row.x(), row.y() + 1, row.x() + 2, row.y() + row.h() - 1, EXTERNAL_COLOR);
            } else if (hovered) {
                graphics.fill(row.x(), row.y() + 1, row.x() + 2, row.y() + row.h() - 1, WHITE_OVERLAY);
            }

            // 14×14 精工内凹图标格（内置 12×12 居中物品）
            int cellSize = Math.min(14, row.h());
            int cellX = row.x() + 4;
            int cellY = row.y() + Math.max(0, (row.h() - cellSize) / 2);
            int iconBorder = entry.equipped() ? ACCENT
                    : (owned && entry.allow() == AllowState.OK ? OWNED_HIGHLIGHT
                    : (fromExternal ? EXTERNAL_COLOR
                    : (isSelected ? ZtTheme.withAlpha(ACCENT, 0x99) : ZtTheme.withAlpha(HAIRLINE, 0x70))));
            roundedFill(graphics, cellX, cellY, cellSize, cellSize, SLOT_BG);
            roundedBorder(graphics, cellX, cellY, cellSize, cellSize, iconBorder);
            pose.pushPose();
            pose.translate(cellX + 1f, cellY + 1f, 0);
            float iScale = (cellSize - 2) / 16f;
            pose.scale(iScale, iScale, 1f);
            graphics.renderItem(entry.stack(), 0, 0);
            pose.popPose();
            if (!canInstall) {
                graphics.fill(cellX + 1, cellY + 1, cellX + cellSize - 1, cellY + cellSize - 1, ICON_DIM);
            }

            String badgeText = null;
            int badgeColor = TEXT_MUTED;
            boolean pill = true;
            String blockedKey = blockedKey(entry.allow());
            if (blockedKey != null) {
                badgeText = I18n.get(blockedKey);
                badgeColor = BLOCKED;
                pill = false;
            } else if (entry.locked()) {
                badgeText = I18n.get("gui.z_tweaks.refit.badge.locked");
                badgeColor = BLOCKED;
            } else if (entry.equipped()) {
                badgeText = I18n.get("gui.z_tweaks.refit.badge.equipped");
                badgeColor = ACCENT;
            } else if (owned) {
                badgeText = I18n.get("gui.z_tweaks.refit.badge.owned");
                badgeColor = OWNED_HIGHLIGHT;
            } else if (fromExternal) {
                badgeText = I18n.get("gui.z_tweaks.refit.badge.external");
                badgeColor = EXTERNAL_COLOR;
            } else if (entry.virtualOem()) {
                badgeText = I18n.get("gui.z_tweaks.refit.badge.oem");
                badgeColor = OEM_COLOR;
            } else if (creative && !liberate) {
                badgeText = I18n.get("gui.z_tweaks.refit.badge.creative");
                badgeColor = TEXT_DIM;
            }

            int badgeWidth = badgeText == null ? 0 : Math.round(this.font.width(badgeText) * pillScale) + (pill ? 8 : 4);
            int nameColor = !canInstall ? TEXT_MUTED
                    : (entry.equipped() ? ACCENT_LIGHT : (owned || isSelected ? TEXT : TEXT_DIM));
            int nameMaxW = Math.max(12, (int) ((row.w() - 24 - badgeWidth) / nameScale));
            pose.pushPose();
            pose.translate(row.x() + 21f, row.y() + Math.max(1.5f, (row.h() - 7f) * 0.5f), 0);
            pose.scale(nameScale, nameScale, 1f);
            graphics.drawString(this.font, truncate(entry.name(), nameMaxW), 0, 0, nameColor, false);
            pose.popPose();

            if (badgeText != null) {
                int bw = Math.round(this.font.width(badgeText) * pillScale) + (pill ? 6 : 2);
                int bx = row.x() + row.w() - 3 - bw;
                int by = row.y() + Math.max(1, (row.h() - 8) / 2);
                if (pill) {
                    roundedFill(graphics, bx, by, bw, 8, BADGE_BG);
                    roundedBorder(graphics, bx, by, bw, 8, ZtTheme.withAlpha(badgeColor, 0x80));
                }
                pose.pushPose();
                pose.translate(bx + (pill ? 3f : 1f), by + 1.8f, 0);
                pose.scale(pillScale, pillScale, 1f);
                graphics.drawString(this.font, badgeText, 0, 0, badgeColor, false);
                pose.popPose();
            }
            if (hovered) {
                tooltip(Component.literal(entry.name()), mouseX, mouseY);
            }
        }
        graphics.disableScissor();

        if (maxScroll > 0) {
            int trackX = right - 2;
            int trackH = rows * layout().rowH() - 2;
            graphics.fill(trackX, rowsTop + 1, trackX + 1, rowsTop + 1 + trackH, TRACK_BG);
            int thumbH = Math.max(8, trackH * rows / candidates.size());
            int thumbY = rowsTop + 1 + Math.round((trackH - thumbH) * (scroll / (float) maxScroll));
            graphics.fill(trackX, thumbY, trackX + 1, thumbY + thumbH, ACCENT_MARK);
        }

        // 4. 紧凑悬停配件信息卡
        drawMiniAttachmentCard(graphics);

        // 5. 主题化搜索框（带 5×5 放大镜微标）+ 排序按钮
        if (searchBox != null && searchBox.visible) {
            Rect sr = animatedSearchRect();
            inputBoxFrame(graphics, sr, searchBox.isFocused());
            drawIconSearch(graphics, sr.x() + 4, sr.y() + 3, searchBox.isFocused() ? ACCENT : TEXT_MUTED);
            searchBox.render(graphics, mouseX, mouseY, partialTick);
        }
        drawSortButton(graphics, mouseX, mouseY);

        // 6. 底部安装 / 卸下按钮（精致扁平塔科夫风 + 5×5 对勾 / 弹出微标）
        Candidate sel = selectedCandidate();
        boolean installEnabled = sel != null && sel.allow() == AllowState.OK
                && canInstallCandidate(sel, creative, liberate);
        boolean unloadEnabled = canUnload();
        Rect instR = animatedInstallRect();
        Rect unldR = animatedUnloadRect();
        boolean instHover = !dragging && drawerAnimValue > 0.7f && instR.contains(mouseX, mouseY);
        boolean unldHover = !dragging && drawerAnimValue > 0.7f && unldR.contains(mouseX, mouseY);
        drawActionButton(graphics, instR, I18n.get("gui.z_tweaks.refit.install"), true, instHover, installEnabled);
        drawActionButton(graphics, unldR, I18n.get("gui.z_tweaks.refit.unload"), false, unldHover, unloadEnabled);
        if (instHover && !installEnabled) {
            String blocked = sel == null ? null : blockedKey(sel.allow());
            String reason = blocked != null ? blocked
                    : (sel != null && sel.locked() ? "gui.z_tweaks.refit.msg.locked"
                    : "gui.z_tweaks.refit.msg.not_owned");
            tooltip(Component.literal(I18n.get(reason)), mouseX, mouseY);
        }
        if (unldHover && !unloadEnabled) {
            tooltip(Component.literal(I18n.get("gui.z_tweaks.refit.msg.nothing_to_unload")), mouseX, mouseY);
        }

        if (sortMenuOpen && drawerAnimValue > 0.7f) {
            drawSortMenu(graphics, mouseX, mouseY);
        }
    }

    /** 精致扁平塔科夫动作按钮（带 5×5 对勾或弹出图标 + 顶部 1px 语义微光）。 */
    private void drawActionButton(GuiGraphics graphics, Rect rect, String label,
                                  boolean install, boolean hovered, boolean enabled) {
        int semantic = install ? OWNED_HIGHLIGHT : BAD;
        int bg = !enabled ? ZtTheme.withAlpha(PANEL_BOTTOM, 0x99)
                : (hovered ? ZtTheme.withAlpha(semantic, 0x36) : ZtTheme.withAlpha(semantic, 0x1A));
        int border = !enabled ? ZtTheme.withAlpha(HAIRLINE, 0x55)
                : (hovered ? semantic : ZtTheme.withAlpha(semantic, 0x88));
        int fg = !enabled ? TEXT_MUTED : (hovered ? TEXT : (install ? OWNED_HIGHLIGHT : BAD));
        roundedFill(graphics, rect.x(), rect.y(), rect.w(), rect.h(), bg);
        roundedBorder(graphics, rect.x(), rect.y(), rect.w(), rect.h(), border);
        float sc = 0.78f;
        int textW = Math.round(this.font.width(label) * sc);
        int contentW = 8 + textW;
        int sx = rect.x() + (rect.w() - contentW) / 2;
        if (install) {
            drawIconCheck(graphics, sx, rect.y() + 4, fg);
        } else {
            drawIconEject(graphics, sx, rect.y() + 4, fg);
        }
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(sx + 8f, rect.y() + 3.4f, 0);
        pose.scale(sc, sc, 1f);
        graphics.drawString(this.font, label, 0, 0, fg, false);
        pose.popPose();
    }

    /** 绘制 TACZ 1.2.0 增高架（Slot Adapters）与配件变体（Variants）胶囊条。 */
    private void drawSlotSubOptions(GuiGraphics graphics, int mouseX, int mouseY) {
        if (subPanelHeight <= 0) {
            return;
        }
        int dx = drawerOffsetX();
        Rect list = animatedListRect();
        int top = list.y() + layout().listHeader();
        int bottom = top + subPanelHeight;
        graphics.fill(list.x() + 2, top, list.x() + list.w() - 2, bottom - 1,
                ZtTheme.withAlpha(PANEL_BOTTOM, 0x99));
        graphics.fill(list.x() + 4, bottom - 1, list.x() + list.w() - 4, bottom, HAIRLINE);

        if (!adapterOptions.isEmpty() && !adapterHits.isEmpty()) {
            String label = I18n.get("gui.z_tweaks.refit.adapter.title");
            graphics.drawString(this.font, label, list.x() + 5, adapterHits.get(0).rect().y() + 1,
                    ACCENT_LIGHT, false);
            for (PillHit hit : adapterHits) {
                Tacz120Compat.AdapterOption opt = adapterOptions.get(hit.index());
                Rect baseR = hit.rect();
                Rect r = new Rect(baseR.x() + dx, baseR.y(), baseR.w(), baseR.h());
                boolean hover = !dragging && drawerAnimValue > 0.7f && r.contains(mouseX, mouseY);
                if (hover && opt.enabled()) {
                    hoveredAdapter = opt;
                }
                int bg = !opt.enabled() ? ZtTheme.withAlpha(PANEL_BOTTOM, 0x70)
                        : (opt.selected() ? ZtTheme.withAlpha(ACCENT, 0x42)
                        : (hover ? HOVER_OVERLAY : BADGE_BG));
                int border = !opt.enabled() ? ZtTheme.withAlpha(HAIRLINE, 0x44)
                        : (opt.selected() ? ACCENT : (hover ? WHITE_OVERLAY : HAIRLINE));
                int fg = !opt.enabled() ? TEXT_MUTED : (opt.selected() ? TEXT : (hover ? TEXT : TEXT_DIM));
                roundedFill(graphics, r.x(), r.y(), r.w(), r.h(), bg);
                roundedBorder(graphics, r.x(), r.y(), r.w(), r.h(), border);
                graphics.drawCenteredString(this.font, hit.label(), r.x() + r.w() / 2, r.y() + 1, fg);
                if (hover && !opt.enabled() && opt.disabledReason() != null) {
                    tooltip(Component.literal(opt.disabledReason()), mouseX, mouseY);
                }
            }
        }

        if (!variantOptions.isEmpty() && !variantHits.isEmpty()) {
            String label = I18n.get("gui.z_tweaks.refit.variant.title");
            graphics.drawString(this.font, label, list.x() + 5, variantHits.get(0).rect().y() + 1,
                    ACCENT_LIGHT, false);
            for (PillHit hit : variantHits) {
                Tacz120Compat.VariantOption opt = variantOptions.get(hit.index());
                Rect baseR = hit.rect();
                Rect r = new Rect(baseR.x() + dx, baseR.y(), baseR.w(), baseR.h());
                boolean hover = !dragging && drawerAnimValue > 0.7f && r.contains(mouseX, mouseY);
                if (hover) {
                    hoveredVariant = opt;
                }
                int bg = opt.selected() ? ZtTheme.withAlpha(ACCENT, 0x42)
                        : (hover ? HOVER_OVERLAY : BADGE_BG);
                int border = opt.selected() ? ACCENT : (hover ? WHITE_OVERLAY : HAIRLINE);
                int fg = opt.selected() ? TEXT : (hover ? TEXT : TEXT_DIM);
                roundedFill(graphics, r.x(), r.y(), r.w(), r.h(), bg);
                roundedBorder(graphics, r.x(), r.y(), r.w(), r.h(), border);
                graphics.drawCenteredString(this.font, hit.label(), r.x() + r.w() / 2, r.y() + 1, fg);
            }
        }
    }

    /** 抽屉底部精致悬停配件信息卡：18×18 图标格 + 0.76x 名称 + 0.66x 精简 Pros/Cons。 */
    private void drawMiniAttachmentCard(GuiGraphics graphics) {
        Rect list = animatedListRect();
        int cardY = searchRect().y() - MINI_CARD_H - 2;
        int cardX = list.x() + 4;
        int cardW = list.w() - 8;
        roundedFill(graphics, cardX, cardY, cardW, MINI_CARD_H, ZtTheme.withAlpha(PANEL_BOTTOM, 0xB8));
        roundedBorder(graphics, cardX, cardY, cardW, MINI_CARD_H, HAIRLINE);

        Candidate entry = previewCandidate();
        if (entry == null) {
            return;
        }
        itemCell(graphics, cardX + 3, cardY + 5, 18, entry.allow() == AllowState.OK && !entry.locked(),
                false, entry.allow() != AllowState.OK || entry.locked());
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cardX + 4f, cardY + 6f, 0);
        pose.scale(0.95f, 0.95f, 1f);
        graphics.renderItem(entry.stack(), 0, 0);
        pose.popPose();

        int textX = cardX + 25;
        int textW = cardW - 29;
        float titleSc = 0.76f;
        float sc = 0.66f;
        String key = entry.name() + "|" + entry.allow() + "|" + entry.locked()
                + "|" + pros.size() + "|" + cons.size();
        if (!key.equals(miniCardKey) || textW != cachedMiniWidth) {
            miniCardKey = key;
            cachedMiniWidth = textW;
            cachedMiniDesc.clear();
            List<String> desc = describe(entry.stack());
            if (!desc.isEmpty()) {
                cachedMiniDesc.addAll(this.font.split(Component.literal(desc.get(0)),
                        Math.max(24, (int) (textW / sc))));
            }
        }

        pose.pushPose();
        pose.translate(textX, cardY + 3f, 0);
        pose.scale(titleSc, titleSc, 1f);
        graphics.drawString(this.font, truncate(entry.name(), (int) (textW / titleSc)), 0, 0,
                entry.allow() == AllowState.OK ? ACCENT_LIGHT : BLOCKED, false);
        pose.popPose();

        int scaledMaxW = Math.max(24, (int) (textW / sc));
        String blocked = blockedKey(entry.allow());
        if (blocked != null) {
            pose.pushPose();
            pose.translate(textX, cardY + 12.5f, 0);
            pose.scale(sc, sc, 1f);
            graphics.drawString(this.font, truncate(I18n.get(blocked), scaledMaxW), 0, 0, BLOCKED, false);
            pose.popPose();
        } else if (!pros.isEmpty() || !cons.isEmpty()) {
            int ly = cardY + 12;
            if (!pros.isEmpty()) {
                String line = "+ " + String.join("  + ", pros.subList(0, Math.min(2, pros.size())));
                pose.pushPose();
                pose.translate(textX, ly, 0);
                pose.scale(sc, sc, 1f);
                graphics.drawString(this.font, truncate(line, scaledMaxW), 0, 0, GOOD, false);
                pose.popPose();
                ly += 8;
            }
            if (!cons.isEmpty() && ly < cardY + MINI_CARD_H - 5) {
                String line = "- " + String.join("  - ", cons.subList(0, Math.min(2, cons.size())));
                pose.pushPose();
                pose.translate(textX, ly, 0);
                pose.scale(sc, sc, 1f);
                graphics.drawString(this.font, truncate(line, scaledMaxW), 0, 0, BAD, false);
                pose.popPose();
            }
        } else if (!cachedMiniDesc.isEmpty()) {
            pose.pushPose();
            pose.translate(textX, cardY + 12.5f, 0);
            pose.scale(sc, sc, 1f);
            for (int i = 0; i < Math.min(2, cachedMiniDesc.size()); i++) {
                graphics.drawString(this.font, cachedMiniDesc.get(i), 0, i * 9, TEXT_DIM, false);
            }
            pose.popPose();
        }
    }

    /** 同步 3D 虚拟装配预览：优先预设管理器悬停整套预览，其次增高架 / 变体，最后候选配件。 */
    private void syncPreview() {
        if (presetMenuOpen && hoveredPresetIndex >= 0 && hoveredPresetIndex < presetViews.size()) {
            PresetStore.Preset hovered = presetViews.get(hoveredPresetIndex).preset();
            VirtualAssembly.setPresetPreview(hovered.name, hovered.attachments);
            return;
        }
        if (pendingImport != null) {
            VirtualAssembly.setPresetPreview(pendingImport.name, pendingImport.attachments);
            return;
        }
        AttachmentType type = activeSlot;
        if (type == AttachmentType.NONE) {
            VirtualAssembly.clear();
            return;
        }
        if (hoveredAdapter != null && hoveredAdapter.enabled()) {
            VirtualAssembly.setAdapterPreview(type, hoveredAdapter.id());
            return;
        }
        if (hoveredVariant != null) {
            VirtualAssembly.setVariantPreview(type, hoveredVariant.id());
            return;
        }
        if (hoveredRow >= 0 && hoveredRow < candidates.size()
                && candidates.get(hoveredRow).allow() == AllowState.OK) {
            VirtualAssembly.setPreview(type, candidates.get(hoveredRow).stack());
            return;
        }
        VirtualAssembly.clear();
    }

    // ---------------------------------------------------------------- 排序 / 预设 / 主题按钮与弹层

    private void drawSortButton(GuiGraphics graphics, int mouseX, int mouseY) {
        Rect rect = animatedSortRect();
        boolean hovered = !dragging && drawerAnimValue > 0.7f && rect.contains(mouseX, mouseY);
        boolean active = hovered || sortMenuOpen;
        roundedFill(graphics, rect.x(), rect.y(), rect.w(), rect.h(), active ? BADGE_BG_ACTIVE : BADGE_BG);
        roundedBorder(graphics, rect.x(), rect.y(), rect.w(), rect.h(), active ? ACCENT : HAIRLINE);
        drawIconSort(graphics, rect.x() + 3, rect.y() + 3, active ? ACCENT : TEXT_MUTED);
        float sc = 0.72f;
        String text = truncate(sortLabel(), Math.max(12, (int) ((rect.w() - 12) / sc)));
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(rect.x() + 10f, rect.y() + 3.2f, 0);
        pose.scale(sc, sc, 1f);
        graphics.drawString(this.font, text, 0, 0, active ? TEXT : TEXT_DIM, false);
        pose.popPose();
        if (hovered) {
            tooltip(Component.literal(I18n.get("gui.z_tweaks.refit.sort.tooltip")), mouseX, mouseY);
        }
    }

    private String sortLabel() {
        if (sortKey.isName() || sortKey.isMod()) {
            String field = sortKey.isName() ? "name" : "mod";
            return I18n.get("gui.z_tweaks.refit.sort." + field + (sortBestFirst ? ".asc" : ".desc"));
        }
        StatCatalog.StatDef stat = sortKey.stat();
        String name = stat == null ? "" : I18n.get(stat.langKey());
        return I18n.get("gui.z_tweaks.refit.sort.stat", name,
                I18n.get("gui.z_tweaks.refit.sort." + (sortBestFirst ? "best" : "worst")));
    }

    private String sortMenuLabel(SortKey key) {
        if (key.isName()) {
            return I18n.get("gui.z_tweaks.refit.sort.key.name");
        }
        if (key.isMod()) {
            return I18n.get("gui.z_tweaks.refit.sort.key.mod");
        }
        if (key.code() == MENU_DIR) {
            return I18n.get("gui.z_tweaks.refit.sort.dir",
                    I18n.get("gui.z_tweaks.refit.sort." + (sortBestFirst ? "best" : "worst")));
        }
        if (key.code() == MENU_FILTER) {
            return I18n.get("gui.z_tweaks.refit.sort.filter",
                    I18n.get("gui.z_tweaks.refit.sort.filter." + (onlyImproving ? "on" : "off")));
        }
        StatCatalog.StatDef stat = key.stat();
        return stat == null ? "" : I18n.get(stat.langKey());
    }

    private boolean isSortKeyActive(SortKey key) {
        return key.isOption() && key.equals(sortKey);
    }

    private boolean filterAvailable() {
        return sortKey.stat() != null;
    }

    private int sortMenuContentHeight() {
        RefitLayout snapshot = layout();
        int height = MENU_PAD * 2;
        for (SortKey key : SORT_MENU_ROWS) {
            height += key.code() == MENU_SEP ? snapshot.menuSepH() : snapshot.menuRowH();
        }
        return height;
    }

    private Rect sortMenuRect() {
        Rect list = animatedListRect();
        RefitLayout snapshot = layout();
        int top = Math.max(4, list.y() + snapshot.listHeader());
        int bottom = animatedSearchRect().y() - 2;
        int height = Math.max(snapshot.menuRowH() * 2 + MENU_PAD * 2,
                Math.min(sortMenuContentHeight(), bottom - top));
        Rect sort = animatedSortRect();
        int x = Math.min(sort.x() + sort.w() - MENU_W, this.width - MENU_W - 2);
        return new Rect(Math.max(2, x), Math.max(2, bottom - height), MENU_W, height);
    }

    private int sortMenuMaxScroll() {
        return Math.max(0, sortMenuContentHeight() - sortMenuRect().h());
    }

    private SortKey sortMenuKeyAt(double mouseX, double mouseY) {
        Rect menu = sortMenuRect();
        if (!menu.contains(mouseX, mouseY)) {
            return SortKey.of(MENU_NONE);
        }
        int contentY = (int) (mouseY - menu.y()) + sortMenuScroll;
        int y = MENU_PAD;
        for (SortKey key : SORT_MENU_ROWS) {
            int height = key.code() == MENU_SEP ? layout().menuSepH() : layout().menuRowH();
            if (contentY >= y && contentY < y + height) {
                return key.code() == MENU_SEP ? SortKey.of(MENU_NONE) : key;
            }
            y += height;
        }
        return SortKey.of(MENU_NONE);
    }

    private void clickSortMenu(SortKey key) {
        if (key.code() == MENU_DIR) {
            sortBestFirst = !sortBestFirst;
            invalidateCandidates();
        } else if (key.code() == MENU_FILTER) {
            if (filterAvailable()) {
                onlyImproving = !onlyImproving;
                invalidateCandidates();
            }
        } else {
            sortKey = key;
            invalidateCandidates();
        }
    }

    private void drawSortMenu(GuiGraphics graphics, int mouseX, int mouseY) {
        Rect menu = sortMenuRect();
        sortMenuScroll = Mth.clamp(sortMenuScroll, 0, sortMenuMaxScroll());
        popup(graphics, menu.x(), menu.y(), menu.w(), menu.h());
        graphics.enableScissor(menu.x() + 1, menu.y() + 1, menu.x() + menu.w() - 1, menu.y() + menu.h() - 1);
        boolean inside = menu.contains(mouseX, mouseY);
        int y = menu.y() + MENU_PAD - sortMenuScroll;
        for (SortKey key : SORT_MENU_ROWS) {
            int height = key.code() == MENU_SEP ? layout().menuSepH() : layout().menuRowH();
            if (key.code() == MENU_SEP) {
                graphics.fill(menu.x() + 4, y + 1, menu.x() + menu.w() - 4, y + 2, HAIRLINE);
            } else {
                boolean hovered = inside && mouseY >= y && mouseY < y + height;
                boolean usable = key.code() != MENU_FILTER || filterAvailable();
                boolean active = isSortKeyActive(key);
                int color = active ? ACCENT : (hovered ? TEXT : TEXT_DIM);
                if (hovered && usable) {
                    roundedFill(graphics, menu.x() + 2, y, menu.w() - 4, height, MENU_HOVER);
                }
                graphics.drawString(this.font, truncate(sortMenuLabel(key), menu.w() - 22),
                        menu.x() + 8, y + 2, usable ? color : TEXT_MUTED, false);
                if (active) {
                    graphics.drawString(this.font, "•", menu.x() + menu.w() - 10, y + 2, ACCENT, false);
                }
            }
            y += height;
        }
        graphics.disableScissor();
        if (sortMenuScroll > 0) {
            graphics.fill(menu.x() + 1, menu.y() + 1, menu.x() + menu.w() - 1, menu.y() + 3, MENU_SCROLL_HINT);
        }
        if (sortMenuScroll < sortMenuMaxScroll()) {
            graphics.fill(menu.x() + 1, menu.y() + menu.h() - 3,
                    menu.x() + menu.w() - 1, menu.y() + menu.h() - 1, MENU_SCROLL_HINT);
        }
    }

    // ---- 预设与主题菜单

    private static final int PM_SAVE = -1;
    private static final int PM_IMPORT = -2;
    private static final int PM_EXPORT = -3;
    private static final int PM_SEP = -4;
    private static final int PM_NONE = -5;
    private static final int PRESET_MENU_W = 154;
    private static final int PC_OK = 0;
    private static final int PC_CANCEL = 1;

    private Rect presetRect() {
        return layout().presetButton();
    }

    /** 左上角极简齿轮设置入口（主题、强调色、生存配件筛选等全部收进设置屏，保持改装界面干净整洁）。 */
    private Rect settingsRect() {
        return layout().themeButton();
    }

    private Rect themeRect() {
        return settingsRect();
    }

    private void drawPresetButton(GuiGraphics graphics, int mouseX, int mouseY) {
        Rect rect = presetRect();
        boolean hovered = !dragging && rect.contains(mouseX, mouseY);
        boolean active = hovered || presetMenuOpen;
        if (blurActive()) {
            blurBackdrop(graphics, rect.x(), rect.y(), rect.w(), rect.h());
        }
        roundedFill(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                active ? ZtTheme.withAlpha(ACCENT, 0x2E) : ZtTheme.withAlpha(PANEL_BOTTOM, blurActive() ? 0x9C : 0xCC));
        roundedBorder(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                active ? ACCENT : HAIRLINE);
        drawIconPresets(graphics, rect.x() + 4, rect.y() + 3, active ? ACCENT : TEXT_DIM);
        String label = I18n.get("gui.z_tweaks.refit.preset.button");
        float sc = 0.76f;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(rect.x() + 14f, rect.y() + 3f, 0);
        pose.scale(sc, sc, 1f);
        graphics.drawString(this.font, label, 0, 0, active ? TEXT : TEXT_DIM, false);
        pose.popPose();
        if (hovered) {
            tooltip(Component.literal(I18n.get("gui.z_tweaks.refit.preset.tooltip")), mouseX, mouseY);
        }
    }

    private void drawSettingsButton(GuiGraphics graphics, int mouseX, int mouseY) {
        Rect rect = settingsRect();
        boolean hovered = !dragging && rect.contains(mouseX, mouseY);
        if (blurActive()) {
            blurBackdrop(graphics, rect.x(), rect.y(), rect.w(), rect.h());
        }
        roundedFill(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                hovered ? ZtTheme.withAlpha(ACCENT, 0x2E) : ZtTheme.withAlpha(PANEL_BOTTOM, blurActive() ? 0x9C : 0xCC));
        roundedBorder(graphics, rect.x(), rect.y(), rect.w(), rect.h(),
                hovered ? ACCENT : HAIRLINE);
        drawIconGear(graphics, rect.x() + 3, rect.y() + 2, hovered ? ACCENT : TEXT_DIM);
        if (hovered) {
            tooltip(Component.literal(I18n.get("gui.z_tweaks.refit.settings.tooltip")), mouseX, mouseY);
        }
    }

    // ---------------------------------------------------------------- 塔科夫可视化预设管理器

    private static final int PRESET_ROW_H = 28;
    private static final int PRESET_HEADER_H = 15;
    private static final int PRESET_SAVEBAR_H = 18;
    private static final int PRESET_DETAIL_H = 24;
    private static final int PRESET_FOOTER_H = 17;

    private Rect presetManagerRect() {
        int pad = layout().pad();
        int top = presetRect().y() + presetRect().h() + 3;
        int w = Math.min(268, Math.max(216, this.width - pad * 2));
        int h = Math.min(220, Math.max(144, this.height - top - pad - 4));
        return new Rect(pad, top, w, h);
    }

    private Rect presetManagerCloseRect() {
        Rect panel = presetManagerRect();
        return new Rect(panel.x() + panel.w() - 14, panel.y() + 2, 11, 10);
    }

    private Rect presetManagerImportRect() {
        Rect panel = presetManagerRect();
        int y = panel.y() + PRESET_HEADER_H + 3;
        int w = 38;
        return new Rect(panel.x() + panel.w() - 5 - w, y, w, 13);
    }

    private Rect presetManagerSaveRect() {
        Rect imp = presetManagerImportRect();
        int w = 38;
        return new Rect(imp.x() - 3 - w, imp.y(), w, 13);
    }

    private Rect presetManagerInputRect() {
        Rect panel = presetManagerRect();
        Rect save = presetManagerSaveRect();
        return new Rect(panel.x() + 5, save.y(), Math.max(40, save.x() - (panel.x() + 5) - 3), 13);
    }

    private Rect presetListAreaRect() {
        Rect panel = presetManagerRect();
        int top = panel.y() + PRESET_HEADER_H + PRESET_SAVEBAR_H + 3;
        int bottom = panel.y() + panel.h() - PRESET_DETAIL_H - PRESET_FOOTER_H - 3;
        return new Rect(panel.x() + 4, top, panel.w() - 8, Math.max(30, bottom - top));
    }

    private Rect presetStripAllRect() {
        Rect panel = presetManagerRect();
        int y = panel.y() + panel.h() - PRESET_FOOTER_H + 2;
        String label = I18n.get("gui.z_tweaks.refit.preset.strip_all");
        int w = Math.min(92, this.font.width(label) + 10);
        return new Rect(panel.x() + 5, y, w, 13);
    }

    private int presetListMaxScroll() {
        int contentH = presetViews.size() * PRESET_ROW_H;
        return Math.max(0, contentH - presetListAreaRect().h());
    }

    private Rect presetRowApplyRect(Rect row) {
        return new Rect(row.x() + row.w() - 86, row.y() + 3, 28, 11);
    }

    private Rect presetRowCopyRect(Rect row) {
        return new Rect(row.x() + row.w() - 56, row.y() + 3, 26, 11);
    }

    private Rect presetRowDeleteRect(Rect row) {
        return new Rect(row.x() + row.w() - 28, row.y() + 3, 25, 11);
    }

    private void drawPresetManager(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        Rect panel = presetManagerRect();
        popup(graphics, panel.x(), panel.y(), panel.w(), panel.h());
        // 顶部 2px 沙金战术色标
        graphics.fill(panel.x() + 1, panel.y() + 1, panel.x() + 3, panel.y() + PRESET_HEADER_H - 1, ACCENT);

        // 1. 标题栏：蓝图微标 + 配装预设 · 武器名 + 数量徽标 + 像素锐利 ×
        Rect closeBtn = presetManagerCloseRect();
        boolean closeHover = !dragging && closeBtn.contains(mouseX, mouseY);
        roundedFill(graphics, closeBtn.x(), closeBtn.y(), closeBtn.w(), closeBtn.h(),
                closeHover ? ZtTheme.withAlpha(BAD, 0x4A) : BADGE_BG);
        roundedBorder(graphics, closeBtn.x(), closeBtn.y(), closeBtn.w(), closeBtn.h(),
                closeHover ? BAD : HAIRLINE);
        drawIconClose(graphics, closeBtn.x() + 3, closeBtn.y() + 2, closeHover ? TEXT : TEXT_DIM);

        String countText = String.valueOf(presetViews.size());
        float csc = 0.72f;
        int countW = Math.round(this.font.width(countText) * csc) + 7;
        int countX = closeBtn.x() - 3 - countW;
        roundedFill(graphics, countX, panel.y() + 3, countW, 9, BADGE_BG);
        roundedBorder(graphics, countX, panel.y() + 3, countW, 9, HAIRLINE);
        PoseStack pmPose = graphics.pose();
        pmPose.pushPose();
        pmPose.translate(countX + (countW - this.font.width(countText) * csc) * 0.5f, panel.y() + 4.4f, 0);
        pmPose.scale(csc, csc, 1f);
        graphics.drawString(this.font, countText, 0, 0, TEXT_DIM, false);
        pmPose.popPose();

        drawIconPresets(graphics, panel.x() + 6, panel.y() + 4, ACCENT);
        String title = I18n.get("gui.z_tweaks.refit.preset.manager_title")
                + (headerGunName.isEmpty() ? "" : " · " + headerGunName);
        float tsc = 0.78f;
        pmPose.pushPose();
        pmPose.translate(panel.x() + 16f, panel.y() + 4.2f, 0);
        pmPose.scale(tsc, tsc, 1f);
        graphics.drawString(this.font, truncate(title, Math.max(30, (int) ((countX - (panel.x() + 16) - 4) / tsc))),
                0, 0, ACCENT_LIGHT, false);
        pmPose.popPose();
        graphics.fill(panel.x() + 4, panel.y() + PRESET_HEADER_H - 1,
                panel.x() + panel.w() - 4, panel.y() + PRESET_HEADER_H, HAIRLINE);

        // 若有待确认的应用（缺件/背包满）或剪贴板导入，直接在面板内展示可视化确认页
        if (pendingPlan != null || pendingImport != null) {
            drawInlinePresetConfirm(graphics, panel, mouseX, mouseY);
            return;
        }

        // 2. 顶部快捷保存栏（输入框 + 保存/覆盖按钮 + 导入码按钮，无需二级菜单）
        Rect inputR = presetManagerInputRect();
        Rect saveR = presetManagerSaveRect();
        Rect impR = presetManagerImportRect();
        if (presetNameBox != null) {
            inputBoxFrame(graphics, inputR, presetNameBox.isFocused());
            presetNameBox.render(graphics, mouseX, mouseY, partialTick);
        }
        ResourceLocation gunId = heldGunId();
        boolean exists = gunId != null && !presetName.isBlank() && PresetStore.exists(gunId, presetName.trim());
        String saveLabel = I18n.get(exists
                ? "gui.z_tweaks.refit.preset.overwrite_button"
                : "gui.z_tweaks.refit.preset.save_button");
        button(graphics, this.font, saveR, saveLabel, !dragging && saveR.contains(mouseX, mouseY), true, true);
        neutralButtonFace(graphics, impR, !dragging && impR.contains(mouseX, mouseY), true);
        graphics.drawCenteredString(this.font, I18n.get("gui.z_tweaks.refit.preset.import_short"),
                impR.x() + impR.w() / 2, impR.y() + 2,
                !dragging && impR.contains(mouseX, mouseY) ? TEXT : TEXT_DIM);

        int saveBarBottom = panel.y() + PRESET_HEADER_H + PRESET_SAVEBAR_H + 1;
        graphics.fill(panel.x() + 4, saveBarBottom, panel.x() + panel.w() - 4, saveBarBottom + 1, HAIRLINE);

        // 3. 预设卡片列表（名称 + 就绪状态 + 迷你配件图标条 + 应用 / 复制 / 删除 明确按钮）
        Rect listArea = presetListAreaRect();
        presetMenuScroll = Mth.clamp(presetMenuScroll, 0, presetListMaxScroll());
        LocalPlayer player = getMinecraft().player;
        boolean creative = player != null && player.isCreative();
        boolean liberate = liberateActive();

        graphics.enableScissor(listArea.x(), listArea.y(), listArea.x() + listArea.w(), listArea.y() + listArea.h());
        if (presetViews.isEmpty()) {
            List<FormattedCharSequence> emptyLines = this.font.split(
                    Component.translatable("gui.z_tweaks.refit.preset.empty_list"), listArea.w() - 16);
            int ey = listArea.y() + Math.max(10, (listArea.h() - emptyLines.size() * 10) / 2);
            for (int i = 0; i < emptyLines.size(); i++) {
                graphics.drawCenteredString(this.font, emptyLines.get(i),
                        listArea.x() + listArea.w() / 2, ey + i * 10, TEXT_MUTED);
            }
        } else {
            boolean insideList = listArea.contains(mouseX, mouseY);
            long nowMs = Util.getMillis();
            if (deleteArmedPreset != null && nowMs > deleteArmedUntil) {
                deleteArmedPreset = null;
            }
            for (int i = 0; i < presetViews.size(); i++) {
                PresetView pv = presetViews.get(i);
                int ry = listArea.y() + i * PRESET_ROW_H - presetMenuScroll;
                if (ry + PRESET_ROW_H < listArea.y() || ry > listArea.y() + listArea.h()) {
                    continue;
                }
                Rect row = new Rect(listArea.x() + 1, ry + 1, listArea.w() - 5, PRESET_ROW_H - 2);
                boolean rowHover = !dragging && insideList && row.contains(mouseX, mouseY);
                if (rowHover) {
                    hoveredPresetIndex = i;
                }
                boolean isLast = pv.preset().name.equals(lastPresetName);

                // 卡片底色与左竖条
                int bg = rowHover ? ZtTheme.withAlpha(ACCENT, 0x24)
                        : (i % 2 == 0 ? 0x16FFFFFF : 0x0AFFFFFF);
                roundedFill(graphics, row.x(), row.y(), row.w(), row.h(), bg);
                roundedBorder(graphics, row.x(), row.y(), row.w(), row.h(),
                        rowHover ? ZtTheme.withAlpha(ACCENT, 0xCC) : ZtTheme.withAlpha(HAIRLINE, 0x88));
                if (isLast || rowHover) {
                    graphics.fill(row.x(), row.y() + 1, row.x() + 2, row.y() + row.h() - 1, ACCENT);
                }

                // 顶行：预设名 + 就绪胶囊
                String statusText;
                int statusColor;
                if (!pv.plan().enoughSpace()) {
                    statusText = I18n.get("gui.z_tweaks.refit.preset.status.no_space");
                    statusColor = BAD;
                } else if (!pv.plan().missing().isEmpty()) {
                    statusText = I18n.get("gui.z_tweaks.refit.preset.status.missing",
                            String.valueOf(pv.plan().missing().size()));
                    statusColor = ACCENT;
                } else if (creative && !liberate) {
                    statusText = I18n.get("gui.z_tweaks.refit.preset.status.creative");
                    statusColor = EXTERNAL_COLOR;
                } else {
                    statusText = I18n.get("gui.z_tweaks.refit.preset.status.ready");
                    statusColor = OWNED_HIGHLIGHT;
                }
                Rect applyR = presetRowApplyRect(row);
                Rect copyR = presetRowCopyRect(row);
                Rect delR = presetRowDeleteRect(row);
                int pillW = this.font.width(statusText) + 6;
                int nameMaxW = Math.max(24, applyR.x() - (row.x() + 5) - pillW - 6);
                String drawnName = truncate(pv.preset().name, nameMaxW);
                graphics.drawString(this.font, drawnName, row.x() + 5, row.y() + 4,
                        rowHover ? TEXT : (isLast ? ACCENT_LIGHT : TEXT_DIM), false);
                tacticalPill(graphics, this.font, row.x() + 5 + this.font.width(drawnName) + 4,
                        row.y() + 3, statusText, statusColor, ZtTheme.withAlpha(statusColor, 0x88));

                // 明确单行操作按钮：[应用] [复制] [删/确认?]
                boolean applyHover = rowHover && applyR.contains(mouseX, mouseY);
                boolean copyHover = rowHover && copyR.contains(mouseX, mouseY);
                boolean delHover = rowHover && delR.contains(mouseX, mouseY);
                boolean delArmed = pv.preset().name.equals(deleteArmedPreset);

                roundedFill(graphics, applyR.x(), applyR.y(), applyR.w(), applyR.h(),
                        applyHover ? ZtTheme.withAlpha(OWNED_HIGHLIGHT, 0x55) : ZtTheme.withAlpha(ACCENT, 0x26));
                roundedBorder(graphics, applyR.x(), applyR.y(), applyR.w(), applyR.h(),
                        applyHover ? OWNED_HIGHLIGHT : ZtTheme.withAlpha(ACCENT, 0xAA));
                graphics.drawCenteredString(this.font, I18n.get("gui.z_tweaks.refit.preset.apply_short"),
                        applyR.x() + applyR.w() / 2, applyR.y() + 2, applyHover ? TEXT : ACCENT_LIGHT);

                roundedFill(graphics, copyR.x(), copyR.y(), copyR.w(), copyR.h(),
                        copyHover ? HOVER_OVERLAY : BADGE_BG);
                roundedBorder(graphics, copyR.x(), copyR.y(), copyR.w(), copyR.h(),
                        copyHover ? WHITE_OVERLAY : HAIRLINE);
                graphics.drawCenteredString(this.font, I18n.get("gui.z_tweaks.refit.preset.copy_short"),
                        copyR.x() + copyR.w() / 2, copyR.y() + 2, copyHover ? TEXT : TEXT_DIM);

                roundedFill(graphics, delR.x(), delR.y(), delR.w(), delR.h(),
                        delArmed ? ZtTheme.withAlpha(BAD, 0x66) : (delHover ? ZtTheme.withAlpha(BAD, 0x35) : BADGE_BG));
                roundedBorder(graphics, delR.x(), delR.y(), delR.w(), delR.h(),
                        delArmed || delHover ? BAD : HAIRLINE);
                String delLabel = I18n.get(delArmed
                        ? "gui.z_tweaks.refit.preset.delete_confirm"
                        : "gui.z_tweaks.refit.preset.delete_short");
                graphics.drawCenteredString(this.font, delLabel,
                        delR.x() + delR.w() / 2, delR.y() + 2, delArmed || delHover ? TEXT : TEXT_MUTED);

                // 底行：迷你 12×12 配件图标预览条 + 每个配件的拥有/缺件微色条
                int ix = row.x() + 5;
                int iy = row.y() + 14;
                PoseStack pose = graphics.pose();
                for (int k = 0; k < pv.icons().size() && ix + 13 < row.x() + row.w() - 4; k++) {
                    ItemStack iconStack = pv.icons().get(k);
                    boolean ok = pv.ownedFlags().get(k);
                    pose.pushPose();
                    pose.translate(ix, iy, 0);
                    pose.scale(0.75f, 0.75f, 1f);
                    graphics.renderItem(iconStack, 0, 0);
                    pose.popPose();
                    graphics.fill(ix, iy + 11, ix + 11, iy + 12, ok ? OWNED_HIGHLIGHT : BAD);
                    ix += 14;
                }
            }
        }
        graphics.disableScissor();

        // 列表滚动条
        int maxScroll = presetListMaxScroll();
        if (maxScroll > 0) {
            int trackX = listArea.x() + listArea.w() - 2;
            int trackH = listArea.h() - 2;
            graphics.fill(trackX, listArea.y() + 1, trackX + 2, listArea.y() + 1 + trackH, TRACK_BG);
            int totalH = Math.max(1, presetViews.size() * PRESET_ROW_H);
            int thumbH = Math.max(10, trackH * listArea.h() / totalH);
            int thumbY = listArea.y() + 1 + Math.round((trackH - thumbH) * (presetMenuScroll / (float) maxScroll));
            graphics.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, ACCENT_MARK);
        }

        // 4. 悬停预设明细条（展示该预设每个槽位的具体配件名称与状态）
        int detailTop = listArea.y() + listArea.h() + 2;
        graphics.fill(panel.x() + 4, detailTop, panel.x() + panel.w() - 4, detailTop + 1, HAIRLINE);
        graphics.fill(panel.x() + 4, detailTop + 1, panel.x() + panel.w() - 4, detailTop + PRESET_DETAIL_H,
                ZtTheme.withAlpha(PANEL_BOTTOM, 0xA8));
        PresetView focus = hoveredPresetIndex >= 0 && hoveredPresetIndex < presetViews.size()
                ? presetViews.get(hoveredPresetIndex)
                : (presetViews.isEmpty() ? null : presetViews.get(0));
        if (focus != null) {
            StringBuilder summary = new StringBuilder();
            for (AttachmentType st : SLOT_TYPES) {
                String attId = focus.preset().attachments.get(st.name());
                if (attId != null) {
                    if (!summary.isEmpty()) {
                        summary.append("  ·  ");
                    }
                    summary.append(slotName(st)).append(": ").append(nameOfId(attId));
                }
            }
            float sc = 0.72f;
            List<FormattedCharSequence> lines = this.font.split(
                    Component.literal(summary.toString()), Math.max(40, (int) ((panel.w() - 16) / sc)));
            PoseStack pose = graphics.pose();
            pose.pushPose();
            pose.translate(panel.x() + 7, detailTop + 3.5f, 0);
            pose.scale(sc, sc, 1f);
            for (int i = 0; i < Math.min(2, lines.size()); i++) {
                graphics.drawString(this.font, lines.get(i), 0, i * 11,
                        hoveredPresetIndex >= 0 ? TEXT : TEXT_DIM, false);
            }
            pose.popPose();
        }

        // 5. 底部工具条：一键卸全装 + 3D 悬停预览提示
        int footTop = panel.y() + panel.h() - PRESET_FOOTER_H;
        graphics.fill(panel.x() + 4, footTop, panel.x() + panel.w() - 4, footTop + 1, HAIRLINE);
        Rect stripR = presetStripAllRect();
        boolean stripHover = !dragging && stripR.contains(mouseX, mouseY);
        button(graphics, this.font, stripR, I18n.get("gui.z_tweaks.refit.preset.strip_all"),
                stripHover, false, headerInstalledCount > 0);
        String hint = I18n.get("gui.z_tweaks.refit.preset.hint_preview");
        float hsc = 0.72f;
        int hw = Math.round(this.font.width(hint) * hsc);
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(panel.x() + panel.w() - 6 - hw, footTop + 5.5f, 0);
        pose.scale(hsc, hsc, 1f);
        graphics.drawString(this.font, hint, 0, 0, TEXT_MUTED, false);
        pose.popPose();
    }

    /** 预设管理器内嵌确认卡片（导入预览或生存缺件确认，带配件图标）。 */
    private void drawInlinePresetConfirm(GuiGraphics graphics, Rect panel, int mouseX, int mouseY) {
        List<String> lines = presetConfirmLines();
        int y = panel.y() + PRESET_HEADER_H + 8;
        for (int i = 0; i < lines.size(); i++) {
            graphics.drawString(this.font, truncate(lines.get(i), panel.w() - 16),
                    panel.x() + 8, y + i * 12, i == 0 ? ACCENT_LIGHT : TEXT_DIM, false);
        }
        PresetStore.Preset target = pendingPlan != null ? pendingPlan.preset() : pendingImport;
        if (target != null) {
            int ix = panel.x() + 8;
            int iy = y + lines.size() * 12 + 6;
            for (AttachmentType st : SLOT_TYPES) {
                String idStr = target.attachments.get(st.name());
                if (idStr != null && ix + 20 < panel.x() + panel.w() - 8) {
                    ResourceLocation id = ResourceLocation.tryParse(idStr);
                    if (id != null) {
                        ItemStack stack = AttachmentItemBuilder.create().setId(id).build();
                        itemCell(graphics, ix, iy, 18, false, false, false);
                        graphics.renderItem(stack, ix + 1, iy + 1);
                        ix += 21;
                    }
                }
            }
        }
        Rect ok = inlineConfirmOkRect(panel);
        Rect cancel = inlineConfirmCancelRect(panel);
        button(graphics, this.font, ok, I18n.get("gui.z_tweaks.refit.preset.confirm"),
                !dragging && ok.contains(mouseX, mouseY), true, true);
        button(graphics, this.font, cancel, I18n.get("gui.z_tweaks.refit.preset.cancel"),
                !dragging && cancel.contains(mouseX, mouseY), false, true);
    }

    private Rect inlineConfirmOkRect(Rect panel) {
        int h = 15;
        return new Rect(panel.x() + 8, panel.y() + panel.h() - h - 6, panel.w() / 2 - 11, h);
    }

    private Rect inlineConfirmCancelRect(Rect panel) {
        int h = 15;
        return new Rect(panel.x() + panel.w() / 2 + 3, panel.y() + panel.h() - h - 6, panel.w() / 2 - 11, h);
    }

    private Rect presetConfirmRect() {
        int width = 250;
        int height = MENU_PAD * 2 + presetConfirmLines().size() * 11 + layout().menuRowH() + 4;
        int top = presetRect().y() + presetRect().h() + 2;
        return new Rect(presetRect().x(), Math.min(top, Math.max(2, this.height - height - 4)), width, height);
    }

    private List<String> presetConfirmLines() {
        List<String> lines = new ArrayList<>();
        if (pendingPlan != null) {
            PresetPlan plan = pendingPlan;
            lines.add(I18n.get("gui.z_tweaks.refit.preset.apply_title", plan.preset().name));
            lines.add(I18n.get("gui.z_tweaks.refit.preset.apply_counts",
                    String.valueOf(plan.installs().size()),
                    String.valueOf(plan.unloads().size()),
                    String.valueOf(plan.missing().size())));
            for (int i = 0; i < Math.min(4, plan.missing().size()); i++) {
                lines.add("· " + plan.missing().get(i));
            }
            if (!plan.enoughSpace()) {
                lines.add(I18n.get("gui.z_tweaks.refit.preset.no_space"));
            }
        } else if (pendingImport != null) {
            lines.add(I18n.get("gui.z_tweaks.refit.preset.import_title", pendingImport.name));
            lines.add(I18n.get("gui.z_tweaks.refit.preset.import_counts",
                    String.valueOf(pendingImport.attachments.size()), pendingImport.gun));
        }
        return lines;
    }

    private int presetConfirmKeyAt(double mouseX, double mouseY) {
        Rect panel = presetConfirmRect();
        if (!panel.contains(mouseX, mouseY)) {
            return -1;
        }
        int rowTop = panel.y() + panel.h() - layout().menuRowH() - 3;
        if (mouseY < rowTop) {
            return -1;
        }
        return mouseX < panel.x() + panel.w() / 2 ? PC_OK : PC_CANCEL;
    }

    private void drawPresetConfirm(GuiGraphics graphics, int mouseX, int mouseY) {
        Rect panel = presetConfirmRect();
        popup(graphics, panel.x(), panel.y(), panel.w(), panel.h());
        List<String> lines = presetConfirmLines();
        for (int i = 0; i < lines.size(); i++) {
            graphics.drawString(this.font, truncate(lines.get(i), panel.w() - 14),
                    panel.x() + 7, panel.y() + MENU_PAD + i * 11, i == 0 ? TEXT : TEXT_DIM, false);
        }
        int rowH = Math.max(12, layout().menuRowH());
        Rect ok = new Rect(panel.x() + 4, panel.y() + panel.h() - rowH - 2, panel.w() / 2 - 6, rowH);
        Rect cancel = new Rect(panel.x() + panel.w() / 2 + 2, ok.y(), panel.w() / 2 - 6, rowH);
        button(graphics, this.font, ok, I18n.get("gui.z_tweaks.refit.preset.confirm"),
                !dragging && ok.contains(mouseX, mouseY), true, true);
        button(graphics, this.font, cancel, I18n.get("gui.z_tweaks.refit.preset.cancel"),
                !dragging && cancel.contains(mouseX, mouseY), false, true);
    }

    // ---------------------------------------------------------------- 动效 / 模糊 / 过渡 / HUD / Toast

    /** 在主手 3D 枪械渲染前为世界场景叠加柔和的塔科夫景深高斯虚化（受设置里的「毛玻璃模糊」开关控制）。 */
    public void applyWorldBackdropBlur() {
        ThemeBlur blur = ZtUi.blur();
        boolean enabled = blur.enabled()
                && ZtConfig.BLUR.get()
                && !motionDegraded
                && ZtUi.theme().surface() != ZtTheme.Surface.SOLID;
        if (!enabled) {
            return;
        }
        screenBlur.blurWorldInPlace(getMinecraft(), blur.strength());
    }

    private void updateScreenBlur() {
        ThemeBlur blur = ZtUi.blur();
        boolean enabled = blur.enabled()
                && ZtConfig.BLUR.get()
                && !motionDegraded
                && ZtUi.theme().surface() != ZtTheme.Surface.SOLID;
        screenBlur.update(getMinecraft(), this.width, this.height, blur.strength(), enabled);
    }

    private ThemeEffect activeEffect() {
        if (motionDegraded) {
            return ThemeEffect.NONE;
        }
        return ZtConfig.MOTION.get() == ZtConfig.Motion.FULL ? ZtUi.effect() : ThemeEffect.NONE;
    }

    private void trackMotionBudget() {
        long now = System.nanoTime();
        if (fpsWindowNanos == 0L) {
            fpsWindowNanos = now;
            return;
        }
        fpsFrames++;
        long elapsed = now - fpsWindowNanos;
        if (elapsed < 1_000_000_000L) {
            return;
        }
        int fps = Math.round(fpsFrames * 1_000_000_000f / elapsed);
        lowFpsSeconds = fps < 45 ? lowFpsSeconds + 1 : 0;
        if (lowFpsSeconds >= 3 && !motionDegraded) {
            motionDegraded = true;
            ambientEffects.update(ThemeEffect.NONE, this.width, this.height, new Rect(0, 0, 0, 0));
        }
        fpsWindowNanos = now;
        fpsFrames = 0;
    }

    private Rect effectForegroundArea() {
        int right = candidateListVisible() ? listRect().x() - 4 : this.width;
        return new Rect(0, 22, Math.max(0, right), Math.max(0, this.height - 26));
    }

    private void beginThemeTransition(ZtTheme from, ThemeSpec target) {
        ZtTheme to = target.theme();
        if (from.id().equals(to.id())) {
            return;
        }
        if (ZtConfig.MOTION.get() == ZtConfig.Motion.OFF) {
            ZtUi.refresh();
            rebuildLayout();
            relayoutWidgets();
            layoutSubOptions();
            return;
        }
        transitionFrom = from;
        transitionTo = to;
        transitionFromAccent = ZtUi.ACCENT;
        transitionToAccent = to.accentEditable() ? ZtConfig.THEME_ACCENT.get() : to.accent();
        transitionStartNanos = System.nanoTime();
        transitionChromeSwapped = false;
        ZtUi.setMetrics(target.metrics());
        rebuildLayout();
        relayoutWidgets();
        layoutSubOptions();
    }

    private void updateThemeTransition() {
        if (transitionFrom == null) {
            return;
        }
        long elapsed = System.nanoTime() - transitionStartNanos;
        float t = Math.min(1f, elapsed / (THEME_TRANSITION_MS * 1_000_000f));
        float eased = t * t * (3f - 2f * t);
        if (t >= 0.5f && !transitionChromeSwapped) {
            ThemeSpec target = ThemeRegistry.resolve(transitionTo.id());
            ZtUi.setChrome(target.chrome());
            ZtUi.setEffect(target.effect());
            ZtUi.setBlurSpec(target.blur());
            transitionChromeSwapped = true;
        }
        if (t >= 1f) {
            ZtUi.refresh();
            rebuildLayout();
            relayoutWidgets();
            layoutSubOptions();
            transitionFrom = null;
            transitionTo = null;
            return;
        }
        int accent = ZtTheme.lerpArgb(transitionFromAccent, transitionToAccent, eased);
        ZtUi.apply(ZtTheme.lerp(transitionFrom, transitionTo, eased), accent & 0xFFFFFF);
    }

    private void drawTransitionDim(GuiGraphics graphics) {
        if (transitionFrom == null) {
            return;
        }
        long elapsed = System.nanoTime() - transitionStartNanos;
        float t = Math.min(1f, elapsed / (THEME_TRANSITION_MS * 1_000_000f));
        float dim = (float) Math.sin(Math.PI * t) * 0.22f;
        if (dim <= 0f) {
            return;
        }
        graphics.fill(0, 0, this.width, this.height, Math.round(dim * 255f) << 24);
    }

    private void drawOverlay(GuiGraphics graphics) {
        if (ZtConfig.DEBUG_HUD.get()) {
            List<String> lines = debugLines();
            int widest = 0;
            for (String text : lines) {
                widest = Math.max(widest, this.font.width(text));
            }
            int x = layout().pad();
            int y0 = 24;
            roundedFill(graphics, x - 3, y0, widest + 8, lines.size() * 10 + 6, HUD_BG);
            roundedBorder(graphics, x - 3, y0, widest + 8, lines.size() * 10 + 6, HAIRLINE);
            int y = y0 + 4;
            for (String text : lines) {
                graphics.drawString(this.font, text, x, y, HUD_TEXT, true);
                y += 10;
            }
        }
        drawToast(graphics);
    }

    private void drawToast(GuiGraphics graphics) {
        long remaining = popupUntil - System.currentTimeMillis();
        if (popup.isEmpty() || remaining <= 0) {
            return;
        }
        int alpha = (int) (Math.min(1.0f, remaining / 600.0f) * 255.0f);
        if (alpha <= 4) {
            return;
        }
        int w = this.font.width(popup) + 18;
        int h = 14;
        int x = this.width - w - 6;
        int y = 4;
        roundedFill(graphics, x + 2, y + 3, w, h, (alpha * 0x30 / 255) << 24);
        roundedFill(graphics, x, y, w, h, ZtTheme.withAlpha(TOAST_BG, alpha));
        graphics.fill(x + 3, y + 1, x + w - 1, y + 2, ZtTheme.withAlpha(0xFFFFFF, alpha * 0x16 / 255));
        roundedBorder(graphics, x, y, w, h, ZtTheme.withAlpha(TOAST_EDGE, alpha));
        graphics.fill(x + 1, y + 1, x + 3, y + h - 1, ZtTheme.withAlpha(ACCENT, alpha));
        graphics.drawCenteredString(this.font, popup, x + w / 2 + 1, y + 3, ZtTheme.withAlpha(ACCENT_LIGHT, alpha));
    }

    private void tooltip(Component text, int x, int y) {
        pendingTooltip = text;
        tooltipX = x;
        tooltipY = y;
    }

    private void flushTooltip(GuiGraphics graphics) {
        if (pendingTooltip != null) {
            graphics.renderTooltip(this.font, pendingTooltip, tooltipX, tooltipY);
            pendingTooltip = null;
        }
    }

    private String liberateState() {
        if (!LiberateBridge.addonPresent()) {
            return I18n.get("gui.z_tweaks.refit.hud.liberate.off");
        }
        if (!LiberateBridge.ready()) {
            return I18n.get("gui.z_tweaks.refit.hud.liberate.unbridged");
        }
        if (LiberateBridge.isActive(getMinecraft().player)) {
            return I18n.get(LiberateBridge.isUnlockMode()
                    ? "gui.z_tweaks.refit.hud.liberate.unlock"
                    : "gui.z_tweaks.refit.hud.liberate.on");
        }
        if (LiberateBridge.externalReady()) {
            return I18n.get("gui.z_tweaks.refit.hud.liberate.external");
        }
        return I18n.get("gui.z_tweaks.refit.hud.liberate.off");
    }

    private List<String> debugLines() {
        int hits = OrbitCamera.applyCount();
        List<String> lines = new ArrayList<>();
        lines.add(I18n.get("gui.z_tweaks.refit.title"));
        lines.add(I18n.get("gui.z_tweaks.refit.hud.slot",
                slotName(activeSlot), candidates.size(), selected)
                + "  gui=" + this.width + "x" + this.height);
        lines.add(I18n.get("gui.z_tweaks.refit.hud.camera",
                I18n.get(OrbitCamera.enabled()
                        ? "gui.z_tweaks.refit.hud.camera.on"
                        : "gui.z_tweaks.refit.hud.camera.off"),
                fmt(OrbitCamera.yaw()), fmt(OrbitCamera.roll()), fmt(OrbitCamera.zoom()),
                fmt(OrbitCamera.offsetX()), fmt(OrbitCamera.offsetY())));
        lines.add(I18n.get("gui.z_tweaks.refit.hud.pivot", ZtConfig.PIVOT_SOURCE.get(),
                fmt(OrbitCamera.lastPivotX()), fmt(OrbitCamera.lastPivotY())));
        lines.add(I18n.get(hits > 0
                ? "gui.z_tweaks.refit.hud.mixin.hit"
                : "gui.z_tweaks.refit.hud.mixin.miss", hits));
        lines.add(I18n.get("gui.z_tweaks.refit.hud.virtual",
                VirtualAssembly.hits(), VirtualAssembly.builds(), VirtualAssembly.previewName()));
        lines.add(I18n.get("gui.z_tweaks.refit.hud.liberate", liberateState()));
        lines.add("TACZ 1.2.0 compat: " + (Tacz120Compat.isAvailable() ? "OK" : "1.1.x"));
        return lines;
    }

    // ---------------------------------------------------------------- 输入交互

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // 点击输入框之外区域时自动释放焦点，避免搜索框或预设名输入框长期抢占 1-6 / R / U 快捷键
        if (searchBox != null && searchBox.isFocused()
                && (!candidateListVisible() || !animatedSearchRect().contains(mouseX, mouseY))) {
            searchBox.setFocused(false);
        }
        if (presetNameBox != null && presetNameBox.isFocused()
                && (!presetMenuOpen || !presetManagerInputRect().contains(mouseX, mouseY))) {
            presetNameBox.setFocused(false);
        }
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (presetMenuOpen) {
            Rect panel = presetManagerRect();
            if (presetManagerCloseRect().contains(mouseX, mouseY)) {
                closePresetMenu();
                return true;
            }
            if (pendingPlan != null || pendingImport != null) {
                if (inlineConfirmOkRect(panel).contains(mouseX, mouseY)) {
                    clickPresetConfirm(PC_OK);
                    return true;
                }
                if (inlineConfirmCancelRect(panel).contains(mouseX, mouseY)) {
                    clickPresetConfirm(PC_CANCEL);
                    return true;
                }
                if (panel.contains(mouseX, mouseY)) {
                    return true;
                }
                pendingPlan = null;
                pendingImport = null;
                closePresetMenu();
                return true;
            }
            if (panel.contains(mouseX, mouseY)) {
                if (presetNameBox != null && presetManagerInputRect().contains(mouseX, mouseY)) {
                    this.setFocused(presetNameBox);
                    presetNameBox.setFocused(true);
                    return true;
                }
                if (presetManagerSaveRect().contains(mouseX, mouseY)) {
                    saveCurrentAsPreset();
                    return true;
                }
                if (presetManagerImportRect().contains(mouseX, mouseY)) {
                    importFromClipboard();
                    return true;
                }
                if (presetStripAllRect().contains(mouseX, mouseY)) {
                    stripAllAttachments();
                    return true;
                }
                Rect listArea = presetListAreaRect();
                if (listArea.contains(mouseX, mouseY)) {
                    for (int i = 0; i < presetViews.size(); i++) {
                        int ry = listArea.y() + i * PRESET_ROW_H - presetMenuScroll;
                        Rect row = new Rect(listArea.x() + 1, ry + 1, listArea.w() - 5, PRESET_ROW_H - 2);
                        if (!row.contains(mouseX, mouseY)) {
                            continue;
                        }
                        PresetView pv = presetViews.get(i);
                        if (presetRowApplyRect(row).contains(mouseX, mouseY)) {
                            applyOrConfirmPreset(pv.preset());
                            return true;
                        }
                        if (presetRowCopyRect(row).contains(mouseX, mouseY)) {
                            exportPreset(pv.preset());
                            return true;
                        }
                        if (presetRowDeleteRect(row).contains(mouseX, mouseY)) {
                            handleDeletePresetClick(pv.preset());
                            return true;
                        }
                        // 点击卡片主体：一键填入名字便于快速覆盖；左键双击直接应用预设
                        long nowMs = Util.getMillis();
                        boolean dbl = button == 0 && i == lastPresetClickIndex
                                && (nowMs - lastPresetClickTime) < DOUBLE_CLICK_MS;
                        lastPresetClickTime = nowMs;
                        lastPresetClickIndex = i;
                        presetName = pv.preset().name;
                        if (presetNameBox != null) {
                            presetNameBox.setValue(presetName);
                        }
                        if (dbl) {
                            lastPresetClickIndex = -1;
                            applyOrConfirmPreset(pv.preset());
                        }
                        return true;
                    }
                }
                return true;
            }
            if (presetRect().contains(mouseX, mouseY)) {
                closePresetMenu();
                return true;
            }
            closePresetMenu();
            return true;
        }
        if (pendingPlan != null || pendingImport != null) {
            int row = presetConfirmKeyAt(mouseX, mouseY);
            if (row >= 0) {
                clickPresetConfirm(row);
            }
            return true;
        }
        if (presetRect().contains(mouseX, mouseY)) {
            openPresetMenu();
            return true;
        }
        if (settingsRect().contains(mouseX, mouseY)) {
            closePresetMenu();
            getMinecraft().setScreen(new ZtConfigScreen(this));
            return true;
        }
        // 中键平滑复位相机
        if (button == 2) {
            OrbitCamera.smoothReset();
            return true;
        }
        // 右下「复位视角」按钮
        if (OrbitCamera.isDisplaced() && resetViewButtonRect.contains(mouseX, mouseY)) {
            OrbitCamera.smoothReset();
            return true;
        }
        // 属性面板收起/展开拉手（190ms 平滑横向缩入左边缘，保持上下高度不变）
        if (statCollapseButtonRect().contains(mouseX, mouseY)) {
            startStatAnim(!statsCollapsed);
            return true;
        }
        if (!statsCollapsed && statAnimValue > 0.5f && fireModeButtonRect.contains(mouseX, mouseY)) {
            LocalPlayer player = getMinecraft().player;
            if (player != null && !player.isSpectator() && IGun.mainHandHoldGun(player)) {
                IClientPlayerGunOperator.fromLocalPlayer(player).fireSelect();
                this.gunInfoId = null;
                this.deltaGunId = null;
            }
            return true;
        }
        // 排序弹层（在右侧抽屉之上）
        if (sortMenuOpen) {
            if (candidateListVisible() && sortMenuRect().contains(mouseX, mouseY)) {
                SortKey key = sortMenuKeyAt(mouseX, mouseY);
                if (key.code() != MENU_NONE) {
                    clickSortMenu(key);
                }
                return true;
            }
            sortMenuOpen = false;
            return true;
        }
        // 右侧抽屉：关闭按钮 / 增高架 / 变体 / 候选行 / 搜索框 / 排序 / 安装 / 卸下
        if (candidateListVisible() && drawerAnimValue > 0.5f) {
            AttachmentType activeType = activeSlot;
            if (drawerCloseRect().contains(mouseX, mouseY)) {
                selectSlot(activeType);
                return true;
            }
            int dx = drawerOffsetX();
            LocalPlayer player = getMinecraft().player;
            if (player != null) {
                for (PillHit hit : adapterHits) {
                    Rect baseR = hit.rect();
                    Rect hitRect = new Rect(baseR.x() + dx, baseR.y(), baseR.w(), baseR.h());
                    if (hitRect.contains(mouseX, mouseY)) {
                        Tacz120Compat.AdapterOption opt = adapterOptions.get(hit.index());
                        if (opt.enabled()) {
                            Tacz120Compat.applySlotAdapter(player.getInventory().selected, activeType, opt.id());
                            notify(I18n.get("gui.z_tweaks.refit.msg.adapter_applied", opt.name()));
                        } else if (opt.disabledReason() != null) {
                            notify(opt.disabledReason());
                        }
                        return true;
                    }
                }
                for (PillHit hit : variantHits) {
                    Rect baseR = hit.rect();
                    Rect hitRect = new Rect(baseR.x() + dx, baseR.y(), baseR.w(), baseR.h());
                    if (hitRect.contains(mouseX, mouseY)) {
                        Tacz120Compat.VariantOption opt = variantOptions.get(hit.index());
                        Tacz120Compat.applyVariant(player.getInventory().selected, activeType, opt.id());
                        notify(I18n.get("gui.z_tweaks.refit.msg.variant_applied", opt.name()));
                        return true;
                    }
                }
            }
            Rect list = animatedListRect();
            int rows = visibleRows();
            for (int i = 0; i < rows && scroll + i < candidates.size(); i++) {
                if (rowRect(list, i).contains(mouseX, mouseY)) {
                    int index = scroll + i;
                    long now = Util.getMillis();
                    boolean doubleClick = index == lastRowClickIndex
                            && button == lastRowClickButton
                            && now - lastRowClickTime < DOUBLE_CLICK_MS;
                    lastRowClickTime = now;
                    lastRowClickIndex = index;
                    lastRowClickButton = button;
                    selected = index;
                    samplesDirty = true;
                    if (doubleClick) {
                        lastRowClickIndex = -1;
                        if (button == 0) {
                            installSelected();
                        } else if (button == 1) {
                            unloadSlot(activeType);
                        }
                    }
                    return true;
                }
            }
            if (searchBox != null && animatedSearchRect().contains(mouseX, mouseY)) {
                this.setFocused(searchBox);
                searchBox.setFocused(true);
                return true;
            }
            if (animatedSortRect().contains(mouseX, mouseY)) {
                sortMenuOpen = !sortMenuOpen;
                sortMenuScroll = 0;
                return true;
            }
            if (animatedInstallRect().contains(mouseX, mouseY)) {
                installSelected();
                return true;
            }
            if (animatedUnloadRect().contains(mouseX, mouseY)) {
                unloadCurrent();
                return true;
            }
            if (list.contains(mouseX, mouseY)) {
                return true;
            }
        }
        // 环绕 3D 枪身的塔科夫浮动挂点方格（与悬停共用完全一致的热区）
        for (CalloutNode node : calloutNodes) {
            if (calloutHitRect(node).contains(mouseX, mouseY)) {
                AttachmentType type = node.type();
                if (button == 1) {
                    long now = Util.getMillis();
                    boolean doubleClick = type == lastSlotClickType
                            && lastSlotClickButton == 1
                            && now - lastSlotClickTime < DOUBLE_CLICK_MS;
                    lastSlotClickTime = now;
                    lastSlotClickType = type;
                    lastSlotClickButton = 1;
                    if (doubleClick) {
                        lastSlotClickType = null;
                        unloadSlot(type);
                    } else {
                        selectSlot(type);
                    }
                } else {
                    selectSlot(type);
                }
                return true;
            }
        }
        // 属性面板区域吞掉点击（不误拖相机）
        if (!statsCollapsed && statAnimValue > 0.5f && activeStatPanelRect().contains(mouseX, mouseY)) {
            return true;
        }
        // 其余空白：仅在概览态拖拽 3D 轨道相机（选槽特写态锁定固定特写视角，不误拖跑偏）
        if (!OrbitCamera.isCloseupLocked()) {
            dragging = true;
            dragButton = button;
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (super.mouseDragged(mouseX, mouseY, button, dragX, dragY)) {
            return true;
        }
        if (dragging && !OrbitCamera.isCloseupLocked()) {
            double fx = dragX / (double) this.width;
            double fy = dragY / (double) this.height;
            if (dragButton == 1) {
                float pan = ZtConfig.PAN_SPEED.get().floatValue();
                OrbitCamera.pan((float) fx * pan, (float) -fy * pan);
            } else {
                OrbitCamera.rotateRoll((float) (fy * ZtConfig.ROLL_SPEED.get()));
                OrbitCamera.rotateY((float) (-fx * ZtConfig.YAW_SPEED.get()));
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        dragging = false;
        dragButton = -1;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (presetMenuOpen && presetManagerRect().contains(mouseX, mouseY)) {
            presetMenuScroll = Mth.clamp(presetMenuScroll - (int) Math.signum(delta) * 18,
                    0, presetListMaxScroll());
            return true;
        }
        if (sortMenuOpen && sortMenuRect().contains(mouseX, mouseY)) {
            sortMenuScroll = Mth.clamp(sortMenuScroll - (int) Math.signum(delta) * layout().menuRowH(),
                    0, sortMenuMaxScroll());
            return true;
        }
        if (!statsCollapsed && statAnimValue > 0.5f && activeStatPanelRect().contains(mouseX, mouseY)) {
            statScroll -= (int) Math.signum(delta);
            return true;
        }
        if (candidateListVisible() && drawerAnimValue > 0.5f && animatedListRect().contains(mouseX, mouseY)
                && !animatedSearchRect().contains(mouseX, mouseY) && !animatedSortRect().contains(mouseX, mouseY)) {
            scroll -= (int) Math.signum(delta);
            return true;
        }
        if (!OrbitCamera.isCloseupLocked()) {
            OrbitCamera.addZoom((float) -delta * ZtConfig.ZOOM_STEP.get().floatValue());
        }
        return true;
    }

    /**
     * 切换当前改装槽位：
     * <ul>
     *   <li>调用 TACZ 原生 {@link RefitTransform#changeRefitScreenView(AttachmentType)}，
     *       平滑固定地移动到该槽位专属的配件特写视角（再次点击同一槽位或点 × 回到全身概览）；</li>
     *   <li>进入特写态自动将轨道相机归位并锁定，避免残留拖拽偏转破坏特写构图；</li>
     *   <li>原地更新搜索框与镭射滑条，抽屉平滑滑入/滑出无闪烁。</li>
     * </ul>
     */
    private void selectSlot(AttachmentType type) {
        IGun iGun = IGun.getIGunOrNull(gunStack());
        if (iGun != null && !iGun.allowAttachmentType(gunStack(), type)) {
            notify(I18n.get("gui.z_tweaks.refit.msg.slot_not_allowed", slotName(type)));
            return;
        }
        AttachmentType next = (type == activeSlot) ? AttachmentType.NONE : type;
        if (!RefitTransform.changeRefitScreenView(next)) {
            // 若恰逢特写切镜动画中，先同步目标状态仍继续展开抽屉
            if (RefitTransform.getCurrentTransformType() != next) {
                RefitTransform.changeRefitScreenView(next);
            }
        }
        activeSlot = next;
        OrbitCamera.setCloseupLocked(next != AttachmentType.NONE);
        if (next != AttachmentType.NONE) {
            drawerRenderSlot = next;
            startDrawerAnim(true);
            closePresetMenu();
        } else {
            startDrawerAnim(false);
            VirtualAssembly.clear();
        }
        this.searchQuery = "";
        this.selected = 0;
        this.scroll = 0;
        this.hoveredRow = -1;
        this.hoveredAdapter = null;
        this.hoveredVariant = null;
        this.sortMenuOpen = false;
        this.deltaGunId = null;

        if (this.searchBox != null) {
            removeWidget(this.searchBox);
            this.searchBox = null;
        }
        if (this.laserSliders != null) {
            removeWidget(this.laserSliders.getHueSlider());
            removeWidget(this.laserSliders.getSaturationSlider());
            this.laserSliders = null;
        }
        refreshSlotSubOptions();
        addLaserSliders();
        addSearchBox();
        invalidateCandidates();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (searchBox != null && searchBox.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                if (!searchQuery.isEmpty()) {
                    searchBox.setValue("");
                } else {
                    searchBox.setFocused(false);
                    this.setFocused(null);
                }
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_DOWN || keyCode == GLFW.GLFW_KEY_UP) {
                if (!candidates.isEmpty()) {
                    int step = keyCode == GLFW.GLFW_KEY_DOWN ? 1 : -1;
                    selected = Math.floorMod(selected + step, candidates.size());
                    samplesDirty = true;
                    ensureSelectionVisible();
                }
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                installSelected();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (presetMenuOpen && presetNameBox != null && presetNameBox.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                saveCurrentAsPreset();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                closePresetMenu();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE
                && (presetMenuOpen || sortMenuOpen || pendingPlan != null || pendingImport != null)) {
            closePresetMenu();
            sortMenuOpen = false;
            pendingPlan = null;
            pendingImport = null;
            return true;
        }
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_6) {
            int index = keyCode - GLFW.GLFW_KEY_1;
            if (index < SLOT_TYPES.size()) {
                selectSlot(SLOT_TYPES.get(index));
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DOWN || keyCode == GLFW.GLFW_KEY_UP) {
            if (!candidates.isEmpty()) {
                int step = keyCode == GLFW.GLFW_KEY_DOWN ? 1 : -1;
                selected = Math.floorMod(selected + step, candidates.size());
                samplesDirty = true;
                ensureSelectionVisible();
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_R) {
            OrbitCamera.smoothReset();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            installSelected();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_U) {
            unloadCurrent();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_G && ZtConfig.DEBUG_NATIVE_BARS.get()) {
            showNativeBars = !showNativeBars;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_V && ZtConfig.DEBUG_CAMERA_HOTKEY.get()) {
            OrbitCamera.toggle();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // ---------------------------------------------------------------- 安装 / 卸下（完整支持创造直装 & 1.2.0 & Addon）

    private boolean canInstallCandidate(Candidate entry, boolean creative, boolean liberate) {
        if (entry.allow() != AllowState.OK || entry.locked()) {
            return false;
        }
        return entry.invSlot() >= 0 || entry.external() != null || entry.virtualOem()
                || liberate || creative;
    }

    private void installSelected() {
        LocalPlayer player = getMinecraft().player;
        if (player == null || candidates.isEmpty()) {
            notify(I18n.get("gui.z_tweaks.refit.msg.nothing"));
            return;
        }
        Candidate entry = candidates.get(Math.min(selected, candidates.size() - 1));
        String blocked = blockedKey(entry.allow());
        if (blocked != null) {
            notify(I18n.get(blocked));
            return;
        }
        if (entry.locked()) {
            notify(I18n.get("gui.z_tweaks.refit.msg.locked"));
            return;
        }
        ItemStack candidate = entry.stack();
        AttachmentType type = activeSlot;
        int hotbarSlot = player.getInventory().selected;

        // 1) TACZ Addon「随意配件 / 解锁制」通道
        if (LiberateBridge.isActive(player)) {
            ResourceLocation id = attachmentIdOf(candidate);
            if (id != null && LiberateBridge.canInstallLiberated(player, gunStack(), id)
                    && LiberateBridge.install(hotbarSlot, id)) {
                SoundPlayManager.playerRefitSound(candidate, player, SoundManager.INSTALL_SOUND);
                notify(I18n.get("gui.z_tweaks.refit.msg.installed", entry.name()));
            } else {
                notify(I18n.get("gui.z_tweaks.refit.msg.liberate_unbridged"));
            }
            return;
        }
        // 2) 背包实物：走 TACZ 原生改装包
        if (entry.invSlot() >= 0) {
            SoundPlayManager.playerRefitSound(candidate, player, SoundManager.INSTALL_SOUND);
            NetworkHandler.CHANNEL.sendToServer(new ClientMessageRefitGun(entry.invSlot(), hotbarSlot, type));
            notify(I18n.get("gui.z_tweaks.refit.msg.installed", entry.name()));
            return;
        }
        // 3) TACZ Addon 2.x 外部容器 / 精妙背包来源
        if (entry.external() != null) {
            if (LiberateBridge.installExternal(entry.external(), hotbarSlot)) {
                SoundPlayManager.playerRefitSound(candidate, player, SoundManager.INSTALL_SOUND);
                notify(I18n.get("gui.z_tweaks.refit.msg.installed", entry.name()));
            } else {
                notify(I18n.get("gui.z_tweaks.refit.msg.external_failed"));
            }
            return;
        }
        // 4) TACZ 1.2.0 原厂虚拟配件（生存模式下也可直接安装！）
        if (entry.virtualOem()) {
            ResourceLocation id = attachmentIdOf(candidate);
            if (id != null) {
                SoundPlayManager.playerRefitSound(candidate, player, SoundManager.INSTALL_SOUND);
                Tacz120Compat.installVirtualOem(hotbarSlot, type, id);
                notify(I18n.get("gui.z_tweaks.refit.msg.installed", entry.name()));
                return;
            }
        }
        // 5) 创造模式直接装配：通过 MC 原版创造栏同步包把改装后的枪写回服务端，实现创造模式 100% 任选！
        if (player.isCreative() && getMinecraft().gameMode != null) {
            ItemStack gunCopy = gunStack().copy();
            IGun iGun = IGun.getIGunOrNull(gunCopy);
            if (iGun != null && iGun.allowAttachment(gunCopy, candidate)) {
                ItemStack toInstall = candidate.copy();
                iGun.installAttachment(gunCopy, toInstall);
                syncCreativeGun(player, hotbarSlot, gunCopy);
                SoundPlayManager.playerRefitSound(toInstall, player, SoundManager.INSTALL_SOUND);
                notify(I18n.get("gui.z_tweaks.refit.msg.installed", entry.name()));
                return;
            }
        }
        notify(I18n.get("gui.z_tweaks.refit.msg.not_owned"));
    }

    /** 创造模式下将改好的枪械 ItemStack 同步至本地背包与服务端创造槽位。 */
    private void syncCreativeGun(LocalPlayer player, int hotbarSlot, ItemStack updatedGun) {
        player.getInventory().setItem(hotbarSlot, updatedGun);
        if (getMinecraft().gameMode != null) {
            getMinecraft().gameMode.handleCreativeModeItemAdd(
                    updatedGun, InventoryMenu.USE_ROW_SLOT_START + hotbarSlot);
        }
        AttachmentPropertyManager.postChangeEvent(player, updatedGun);
        VirtualAssembly.clear();
        this.gunInfoId = null;
        this.deltaGunId = null;
        this.invalidateCandidates();
        refreshSlotSubOptions();
    }

    private void unloadCurrent() {
        unloadSlot(activeSlot);
    }

    private void unloadSlot(AttachmentType type) {
        LocalPlayer player = getMinecraft().player;
        if (player == null) {
            return;
        }
        if (type == AttachmentType.NONE) {
            notify(I18n.get("gui.z_tweaks.refit.msg.overview"));
            return;
        }
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (iGun == null) {
            notify(I18n.get("gui.z_tweaks.refit.msg.overview"));
            return;
        }
        if (!iGun.allowAttachmentType(gun, type)) {
            notify(I18n.get("gui.z_tweaks.refit.msg.slot_not_allowed", slotName(type)));
            return;
        }
        ItemStack installed = iGun.getAttachment(gun, type);
        if (installed.isEmpty()) {
            notify(I18n.get("gui.z_tweaks.refit.msg.nothing_to_unload"));
            return;
        }
        boolean freeSpace = player.getInventory().getFreeSlot() != -1;
        // 创造模式背包已满时也支持直接卸下（同步到服务端创造槽）
        if (!LiberateBridge.isActive(player) && !freeSpace && !Tacz120Compat.isVirtualOemMarked(installed)) {
            if (player.isCreative() && getMinecraft().gameMode != null) {
                ItemStack gunCopy = gun.copy();
                iGun.unloadAttachment(gunCopy, type);
                syncCreativeGun(player, player.getInventory().selected, gunCopy);
                SoundPlayManager.playerRefitSound(installed, player, SoundManager.UNINSTALL_SOUND);
                notify(I18n.get("gui.z_tweaks.refit.msg.unloaded", slotName(type)));
                return;
            }
            notify(I18n.get("gui.tacz.gun_refit.unload.no_space"));
            return;
        }
        SoundPlayManager.playerRefitSound(installed, player, SoundManager.UNINSTALL_SOUND);
        NetworkHandler.CHANNEL.sendToServer(
                new ClientMessageUnloadAttachment(player.getInventory().selected, type));
        notify(I18n.get("gui.z_tweaks.refit.msg.unloaded", slotName(type)));
    }

    // ---------------------------------------------------------------- 预设系统（支持原生 / 创造 / Liberate / 外部容器）

    private record PlanEntry(AttachmentType type, int invSlot,
                             @Nullable ResourceLocation liberateId,
                             @Nullable LiberateBridge.ExternalCandidate external,
                             @Nullable ResourceLocation virtualOemId,
                             @Nullable ResourceLocation creativeId) {
    }

    private record PresetPlan(PresetStore.Preset preset, List<PlanEntry> installs,
                              List<AttachmentType> unloads, List<String> missing, boolean enoughSpace) {
    }

    private record PresetView(PresetStore.Preset preset, PresetPlan plan,
                              List<ItemStack> icons, List<Boolean> ownedFlags) {
    }

    private void openPresetMenu() {
        presetMenuOpen = true;
        presetMenuScroll = 0;
        deleteArmedPreset = null;
        pendingPlan = null;
        pendingImport = null;
        reloadPresets();
        String base = headerGunName.isEmpty() ? "" : headerGunName + " ";
        presetName = base + "#" + (presets.size() + 1);
        mountPresetNameBox();
    }

    private void closePresetMenu() {
        presetMenuOpen = false;
        hoveredPresetIndex = -1;
        deleteArmedPreset = null;
        pendingPlan = null;
        pendingImport = null;
        unmountPresetNameBox();
        VirtualAssembly.clear();
    }

    private void mountPresetNameBox() {
        unmountPresetNameBox();
        Rect rect = presetManagerInputRect();
        EditBox box = new EditBox(this.font, rect.x() + 4, rect.y() + 2,
                Math.max(8, rect.w() - 8), Math.max(8, rect.h() - 3),
                Component.translatable("gui.z_tweaks.refit.preset.name_hint"));
        box.setBordered(false);
        box.setTextColor(TEXT);
        box.setTextColorUneditable(TEXT_MUTED);
        box.setMaxLength(28);
        box.setValue(presetName);
        box.setResponder(value -> presetName = value);
        presetNameBox = box;
        addWidget(box);
    }

    private void unmountPresetNameBox() {
        if (presetNameBox != null) {
            removeWidget(presetNameBox);
            presetNameBox = null;
        }
    }

    private void reloadPresets() {
        presets.clear();
        presetViews.clear();
        ResourceLocation gunId = heldGunId();
        if (gunId != null) {
            presets.addAll(PresetStore.list(gunId));
        }
        for (PresetStore.Preset preset : presets) {
            PresetPlan plan = planOf(preset);
            Set<String> missingNames = new java.util.HashSet<>(plan.missing());
            List<ItemStack> icons = new ArrayList<>();
            List<Boolean> ownedFlags = new ArrayList<>();
            for (AttachmentType st : SLOT_TYPES) {
                String attIdStr = preset.attachments.get(st.name());
                if (attIdStr == null) {
                    continue;
                }
                ResourceLocation attId = ResourceLocation.tryParse(attIdStr);
                if (attId == null) {
                    continue;
                }
                icons.add(AttachmentItemBuilder.create().setId(attId).build());
                ownedFlags.add(!missingNames.contains(nameOfId(attIdStr)));
            }
            presetViews.add(new PresetView(preset, plan, icons, ownedFlags));
        }
    }

    private void applyOrConfirmPreset(PresetStore.Preset preset) {
        PresetPlan plan = planOf(preset);
        if (plan.missing().isEmpty() && plan.enoughSpace()) {
            applyPlan(plan);
            reloadPresets();
            return;
        }
        pendingPlan = plan;
    }

    private void handleDeletePresetClick(PresetStore.Preset preset) {
        long now = Util.getMillis();
        if (preset.name.equals(deleteArmedPreset) && now <= deleteArmedUntil) {
            ResourceLocation gunId = heldGunId();
            deleteArmedPreset = null;
            if (gunId != null && PresetStore.delete(gunId, preset.name)) {
                notify(I18n.get("gui.z_tweaks.refit.msg.preset_deleted", preset.name));
                reloadPresets();
            }
            return;
        }
        deleteArmedPreset = preset.name;
        deleteArmedUntil = now + 3000L;
    }

    private void stripAllAttachments() {
        LocalPlayer player = getMinecraft().player;
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (player == null || iGun == null) {
            return;
        }
        List<AttachmentType> installedSlots = new ArrayList<>();
        for (AttachmentType type : SLOT_TYPES) {
            if (iGun.allowAttachmentType(gun, type) && !iGun.getAttachment(gun, type).isEmpty()) {
                installedSlots.add(type);
            }
        }
        if (installedSlots.isEmpty()) {
            notify(I18n.get("gui.z_tweaks.refit.msg.strip_none"));
            return;
        }
        int hotbarSlot = player.getInventory().selected;
        if (player.isCreative() && getMinecraft().gameMode != null) {
            ItemStack gunCopy = gun.copy();
            IGun copyGun = IGun.getIGunOrNull(gunCopy);
            if (copyGun != null) {
                for (AttachmentType type : installedSlots) {
                    copyGun.unloadAttachment(gunCopy, type);
                }
                syncCreativeGun(player, hotbarSlot, gunCopy);
                notify(I18n.get("gui.z_tweaks.refit.msg.stripped_all", String.valueOf(installedSlots.size())));
                reloadPresets();
                return;
            }
        }
        if (!LiberateBridge.isActive(player)) {
            int needSpace = 0;
            for (AttachmentType type : installedSlots) {
                if (!Tacz120Compat.isVirtualOemMarked(iGun.getAttachment(gun, type))) {
                    needSpace++;
                }
            }
            int free = 0;
            Inventory inv = player.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                if (inv.getItem(i).isEmpty()) {
                    free++;
                }
            }
            if (free < needSpace) {
                notify(I18n.get("gui.z_tweaks.refit.preset.no_space"));
                return;
            }
        }
        for (AttachmentType type : installedSlots) {
            NetworkHandler.CHANNEL.sendToServer(new ClientMessageUnloadAttachment(hotbarSlot, type));
        }
        notify(I18n.get("gui.z_tweaks.refit.msg.stripped_all", String.valueOf(installedSlots.size())));
        reloadPresets();
    }

    private void clickPresetConfirm(int row) {
        if (row == PC_CANCEL) {
            pendingPlan = null;
            pendingImport = null;
            return;
        }
        if (pendingPlan != null) {
            applyPlan(pendingPlan);
            reloadPresets();
        } else if (pendingImport != null) {
            PresetStore.Preset preset = pendingImport;
            pendingImport = null;
            if (PresetStore.save(preset)) {
                lastPresetName = preset.name;
                notify(I18n.get("gui.z_tweaks.refit.msg.preset_imported", preset.name));
                reloadPresets();
            } else {
                notify(I18n.get("gui.z_tweaks.refit.msg.preset_write_failed"));
            }
        }
    }

    private PresetPlan planOf(PresetStore.Preset preset) {
        List<PlanEntry> installs = new ArrayList<>();
        List<AttachmentType> unloads = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        LocalPlayer player = getMinecraft().player;
        if (iGun == null || player == null) {
            return new PresetPlan(preset, installs, unloads, missing, true);
        }
        Inventory inventory = player.getInventory();
        boolean liberate = LiberateBridge.isActive(player);
        boolean creative = player.isCreative();
        Map<ResourceLocation, LiberateBridge.ExternalCandidate> externalById = new HashMap<>();
        if (!liberate && LiberateBridge.externalReady()) {
            for (LiberateBridge.ExternalCandidate ext : LiberateBridge.externalCandidates(this)) {
                externalById.putIfAbsent(ext.id(), ext);
            }
        }
        for (AttachmentType type : SLOT_TYPES) {
            String want = preset.attachments.get(type.name());
            if (!iGun.allowAttachmentType(gun, type)) {
                if (want != null) {
                    missing.add(nameOfId(want));
                }
                continue;
            }
            ItemStack installed = iGun.getAttachment(gun, type);
            String have = installed.isEmpty() ? null : String.valueOf(attachmentIdOf(installed));
            if (want == null) {
                if (have != null) {
                    unloads.add(type);
                }
                continue;
            }
            if (want.equals(have)) {
                continue;
            }
            ResourceLocation id = ResourceLocation.tryParse(want);
            if (id == null) {
                missing.add(nameOfId(want));
                continue;
            }
            ItemStack probe = AttachmentItemBuilder.create().setId(id).build();
            if (!iGun.allowAttachment(gun, probe)) {
                missing.add(nameOfId(want));
                continue;
            }
            if (liberate) {
                if (LiberateBridge.canInstallLiberated(player, gun, id)) {
                    installs.add(new PlanEntry(type, -1, id, null, null, null));
                } else {
                    missing.add(nameOfId(want));
                }
                continue;
            }
            int slot = findInventorySlot(inventory, id);
            if (slot >= 0) {
                installs.add(new PlanEntry(type, slot, null, null, null, null));
            } else {
                LiberateBridge.ExternalCandidate ext = externalById.get(id);
                if (ext != null && ext.type() == type) {
                    installs.add(new PlanEntry(type, -1, null, ext, null, null));
                } else if (Tacz120Compat.isVirtualOemAvailable(gun, iGun, type, id)) {
                    installs.add(new PlanEntry(type, -1, null, null, id, null));
                } else if (creative) {
                    installs.add(new PlanEntry(type, -1, null, null, null, id));
                } else {
                    missing.add(nameOfId(want));
                }
            }
        }
        if (liberate || creative) {
            return new PresetPlan(preset, installs, unloads, missing, true);
        }
        int needSpace = 0;
        for (AttachmentType type : unloads) {
            if (!Tacz120Compat.isVirtualOemMarked(iGun.getAttachment(gun, type))) {
                needSpace++;
            }
        }
        int free = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).isEmpty()) {
                free++;
            }
        }
        return new PresetPlan(preset, installs, unloads, missing, free >= needSpace);
    }

    private void applyPlan(PresetPlan plan) {
        LocalPlayer player = getMinecraft().player;
        if (player == null) {
            return;
        }
        int gunSlot = player.getInventory().selected;
        boolean hasCreativeSteps = plan.installs().stream().anyMatch(e -> e.creativeId() != null);
        if (hasCreativeSteps && player.isCreative()) {
            // 创造模式一站式在克隆栈上完成整套预设并同步到服务端，避免与原生包并发覆盖
            ItemStack gunCopy = gunStack().copy();
            IGun iGun = IGun.getIGunOrNull(gunCopy);
            if (iGun != null) {
                for (AttachmentType type : plan.unloads()) {
                    iGun.unloadAttachment(gunCopy, type);
                }
                for (PlanEntry entry : plan.installs()) {
                    ResourceLocation id = entry.creativeId() != null ? entry.creativeId()
                            : (entry.virtualOemId() != null ? entry.virtualOemId()
                            : (entry.liberateId() != null ? entry.liberateId()
                            : (entry.external() != null ? entry.external().id()
                            : attachmentIdOf(player.getInventory().getItem(entry.invSlot())))));
                    if (id != null) {
                        iGun.installAttachment(gunCopy, AttachmentItemBuilder.create().setId(id).build());
                    }
                }
                syncCreativeGun(player, gunSlot, gunCopy);
            }
        } else {
            for (AttachmentType type : plan.unloads()) {
                NetworkHandler.CHANNEL.sendToServer(new ClientMessageUnloadAttachment(gunSlot, type));
            }
            for (PlanEntry entry : plan.installs()) {
                if (entry.liberateId() != null) {
                    LiberateBridge.install(gunSlot, entry.liberateId());
                } else if (entry.external() != null) {
                    LiberateBridge.installExternal(entry.external(), gunSlot);
                } else if (entry.virtualOemId() != null) {
                    Tacz120Compat.installVirtualOem(gunSlot, entry.type(), entry.virtualOemId());
                } else if (entry.invSlot() >= 0) {
                    NetworkHandler.CHANNEL.sendToServer(
                            new ClientMessageRefitGun(entry.invSlot(), gunSlot, entry.type()));
                }
            }
        }
        lastPresetName = plan.preset().name;
        pendingPlan = null;
        notify(I18n.get("gui.z_tweaks.refit.msg.preset_applied",
                String.valueOf(plan.installs().size()), String.valueOf(plan.unloads().size())));
    }

    private void saveCurrentAsPreset() {
        ResourceLocation gunId = heldGunId();
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        if (gunId == null || iGun == null) {
            return;
        }
        String name = presetName.trim();
        if (name.isEmpty()) {
            notify(I18n.get("gui.z_tweaks.refit.msg.preset_no_name"));
            return;
        }
        PresetStore.Preset preset = new PresetStore.Preset();
        preset.gun = gunId.toString();
        preset.name = name;
        for (AttachmentType type : SLOT_TYPES) {
            ItemStack installed = iGun.getAttachment(gun, type);
            ResourceLocation id = installed.isEmpty() ? null : attachmentIdOf(installed);
            if (id != null) {
                preset.attachments.put(type.name(), id.toString());
            }
        }
        if (preset.attachments.isEmpty()) {
            notify(I18n.get("gui.z_tweaks.refit.msg.preset_empty"));
            return;
        }
        if (!PresetStore.save(preset)) {
            notify(I18n.get("gui.z_tweaks.refit.msg.preset_write_failed"));
            return;
        }
        lastPresetName = name;
        reloadPresets();
        String base = headerGunName.isEmpty() ? "" : headerGunName + " ";
        presetName = base + "#" + (presets.size() + 1);
        if (presetNameBox != null) {
            presetNameBox.setValue(presetName);
        }
        notify(I18n.get("gui.z_tweaks.refit.msg.preset_saved", name));
    }

    private void exportPreset(PresetStore.Preset target) {
        String code = PresetStore.encode(target);
        if (code == null) {
            notify(I18n.get("gui.z_tweaks.refit.msg.preset_write_failed"));
            return;
        }
        getMinecraft().keyboardHandler.setClipboard(code);
        notify(I18n.get("gui.z_tweaks.refit.msg.preset_copied", target.name));
    }

    private void importFromClipboard() {
        PresetStore.Preset preset;
        try {
            preset = PresetStore.decode(getMinecraft().keyboardHandler.getClipboard());
        } catch (IllegalArgumentException e) {
            notify(I18n.get("gui.z_tweaks.refit.msg.preset_bad_code"));
            return;
        }
        String held = String.valueOf(heldGunId());
        if (!preset.gun.equals(held)) {
            notify(I18n.get("gui.z_tweaks.refit.msg.preset_wrong_gun", preset.gun, held));
            return;
        }
        pendingImport = preset;
    }

    // ---------------------------------------------------------------- 数据结构与小工具

    private record Candidate(ItemStack stack, int invSlot, AllowState allow, String name, String modId,
                             double improvement, @Nullable LiberateBridge.ExternalCandidate external,
                             boolean virtualOem, boolean locked, boolean equipped) {
    }

    private record PillHit(int index, Rect rect, String label) {
    }

    private record CalloutNode(AttachmentType type, int hotkey, Rect box,
                               float anchorX, float anchorY, float rawAnchorX, float rawAnchorY,
                               boolean isTop, boolean anchorVisible, boolean anchorProjected) {
    }

    private record StatBarRow(String title, double basePct, double currentPct, double previewPct,
                              double currentMod, double previewDelta, boolean positivelyBetter,
                              String currentDisplay, String previewValue, String deltaText,
                              boolean changed, boolean better) {
    }

    private enum AllowState {
        OK,
        NOT_LISTED,
        NO_WHITELIST
    }

    @Nullable
    private Candidate selectedCandidate() {
        return candidates.isEmpty() ? null : candidates.get(Math.min(selected, candidates.size() - 1));
    }

    @Nullable
    private static String blockedKey(AllowState allow) {
        return switch (allow) {
            case OK -> null;
            case NOT_LISTED -> "gui.z_tweaks.refit.blocked.this";
            case NO_WHITELIST -> "gui.z_tweaks.refit.blocked.slot";
        };
    }

    private boolean liberateActive() {
        return LiberateBridge.isActive(getMinecraft().player);
    }

    private boolean canUnload() {
        AttachmentType type = activeSlot;
        if (type == AttachmentType.NONE) {
            return false;
        }
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        return iGun != null && !iGun.getAttachment(gun, type).isEmpty();
    }

    private void invalidateCandidates() {
        cachedType = null;
        samplesDirty = true;
    }

    private void ensureSelectionVisible() {
        int rows = visibleRows();
        if (selected < scroll) {
            scroll = selected;
        } else if (selected >= scroll + rows) {
            scroll = selected - rows + 1;
        }
    }

    @Nullable
    private ResourceLocation heldGunId() {
        ItemStack gun = gunStack();
        IGun iGun = IGun.getIGunOrNull(gun);
        return iGun == null ? null : iGun.getGunId(gun);
    }

    @Nullable
    private static ResourceLocation attachmentIdOf(ItemStack stack) {
        IAttachment attachment = IAttachment.getIAttachmentOrNull(stack);
        return attachment == null ? null : attachment.getAttachmentId(stack);
    }

    private static String nameOfId(String id) {
        return TimelessAPI.getClientAttachmentIndex(ResourceLocation.tryParse(id))
                .map(index -> Component.translatable(index.getName()).getString())
                .orElse(id);
    }

    private String nameOf(ItemStack stack) {
        IAttachment attachment = IAttachment.getIAttachmentOrNull(stack);
        if (attachment != null) {
            ResourceLocation id = attachment.getAttachmentId(stack);
            return TimelessAPI.getClientAttachmentIndex(id)
                    .map(index -> Component.translatable(index.getName()).getString())
                    .orElse(id.getPath());
        }
        return stack.getHoverName().getString();
    }

    private List<String> describe(ItemStack stack) {
        List<String> lines = new ArrayList<>();
        IAttachment attachment = IAttachment.getIAttachmentOrNull(stack);
        if (attachment == null) {
            return lines;
        }
        ResourceLocation id = attachment.getAttachmentId(stack);
        TimelessAPI.getClientAttachmentIndex(id).ifPresent(index -> {
            String key = index.getTooltipKey();
            if (key != null) {
                for (String part : I18n.get(key).split("\n")) {
                    if (!part.isBlank()) {
                        lines.add(part);
                    }
                }
            }
        });
        return lines;
    }

    private String truncate(String text, int width) {
        if (this.font.width(text) <= width) {
            return text;
        }
        return this.font.plainSubstrByWidth(text, Math.max(0, width - 6)) + "...";
    }

    private static String slotName(AttachmentType type) {
        String suffix = type.name().toLowerCase(Locale.ROOT);
        String own = "gui.z_tweaks.refit.slot." + suffix;
        if (I18n.exists(own)) {
            return I18n.get(own);
        }
        String tacz = "tooltip.tacz.attachment." + suffix;
        if (I18n.exists(tacz)) {
            return I18n.get(tacz);
        }
        return suffix;
    }

    private static String fmt(float value) {
        return String.format("%.2f", value);
    }

    private void notify(String message) {
        popup = message;
        popupUntil = System.currentTimeMillis() + 2600;
    }
}
