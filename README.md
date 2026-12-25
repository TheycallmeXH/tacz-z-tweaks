# TACZ: Z-Tweaks（塔科夫风格改枪台魔改版）

> **来源与衍生声明（GPL-3.0 合规标注）**
>
> - **原项目仓库**：[MR1ZK/tacz-z-tweaks](https://github.com/MR1ZK/tacz-z-tweaks)（基于上游 `main` 分支 `0.4.2a` / commit `94ec5da` 修改）
> - **原作者**：[MR1ZK](https://github.com/MR1ZK) 及 Z-Tweaks 贡献者
> - **授权许可**：本项目沿用原仓库与 [TACZ](https://github.com/MCModderAnchor/TACZ) 本体一致的 **[GNU General Public License v3.0 (GPL-3.0)](./LICENSE)** 开源协议。依据 GPL-3.0 第 5 条要求，本仓库在保留完整上游提交历史与原始许可证的基础上，显式标明所有二次修改内容，并继续以 GPL-3.0 协议开源分发。

这是一个面向 Minecraft（Forge 1.20.1）的 [TACZ](https://github.com/MCModderAnchor/TACZ) 客户端附属模组：接管原版枪械改装界面，并在上游 [MR1ZK/tacz-z-tweaks](https://github.com/MR1ZK/tacz-z-tweaks) 的基础上，围绕《逃离塔科夫（Escape from Tarkov）》武器改装（Weapon Modding）视觉体验与 TACZ 1.2.0 新特性进行了深度重构与优化。

---

## 相比原仓库的主要改动（2026）

1. **《逃离塔科夫》武器改装界面重构（默认启用 `tarkov` 主题）**
   - **3D 骨骼实时追踪浮动挂点 + 无缝引导线**：新增 `AttachmentAnchors`，结合真实投影矩阵实时追踪枪械各配件骨骼，配以等宽浮卡、微图标、目标锚点与无缝折线引导线；并针对 `BedrockAnimatedModel.setFunctionalRenderer` 的幽灵占位节点做了 `realNode` 过滤与弹匣 3D 网格包围盒中心计算（兼容直弹匣、扩容弹匣与弹鼓）。
   - **概览 360° 旋转 + TACZ 原生特写镜头联动**：未选槽位时自由 360° 观察/平移/缩放；选中槽位后自动切换并锁定至 TACZ 原生预设配件特写镜头（`RefitTransform.changeRefitScreenView`），同时浮动槽位卡与引导线动态重排、防重叠、防穿屏。
   - **左下紧凑条形属性面板**：复刻塔科夫/原版条形属性对比，支持 190ms 缓动横向展开与收起到左侧边栏（保持上下高度不变），悬停配件时高亮增减变化，支持开火模式切换。
   - **右侧按需配件抽屉**：支持动画滑入/滑出、背包已有配件高亮置顶、创造模式任选直装，以及生存模式默认「仅显示已拥有配件」（可在设置内切换）。
   - **纯 GPU 多级金字塔高斯模糊**：支持 3D 枪械背后世界景深虚化（自动跳过 Oculus/Iris 光影 gbuffer 保安全）与所有半透明面板/浮卡/弹窗的 5 点梅花形高斯毛玻璃背景，彻底去除旧版 `glReadPixels` CPU 回读阻塞。

2. **TACZ 1.2.0 与 TACZ Addon 兼容性增强**
   - 新增 `Tacz120Compat`：适配 TACZ 1.2.0 瞄准镜增高架（Slot Adapters）、配件变体（Variants）与原厂虚拟配件（Virtual OEM），支持悬停实时 3D 预览与点击切换。
   - 完善 `LiberateBridge` 对 TACZ Addon 1.x / 2.x（随意配件、解锁模式、外部容器/背包配件来源）的反射桥接与实时库存/NBT 刷新。

3. **可视化预设管理器与简洁设置**
   - 重做预设管理器：支持悬停预设在 3D 武器上整套实时预览、配件微缩图标条、齐备度状态标识、内联保存/覆盖/导入/复制/二次确认删除，以及「一键卸全装」。
   - 主题选择（含全部主题与默认主题自定义 `#RRGGBB` 强调色）移入设置界面（左上角齿轮按钮），保持改装主界面干净整洁。

---

## 继承自上游的核心特性

- **转着看枪**：左键拖动绕着枪转，右键拖动平移，滚轮缩放，按 `R` 复位视角。
- **悬停 3D 虚拟装配**：鼠标划过候选配件、增高架、变体或整套预设时，3D 枪械立即预览装配效果，不改动实际物品。
- **搜索、筛选与智能排序**：支持名称、模组或各项武器属性排序，并可筛选仅看带来正向改善的配件。
- **纯客户端模组**：仅需安装在客户端，多人联机服务端无需安装。

---

## 安装与版本要求

1. 安装 **Minecraft 1.20.1** + **Forge 47.3.x / 47.4.x**。
2. 安装 **TACZ 1.1.4+**（当前基于 **TACZ 1.2.0-hotfix** 编译并实机测试）。
3. 将本模组构建的 jar 放入 `mods/` 文件夹，进游戏手持枪械按 **Z** 即可打开改装界面。

---

## 主流 TACZ 附属与渲染模组兼容性

本模组仅通过 **2 个可选 Mixin（`require = 0`）** 与 Forge `ScreenEvent.Opening` / `RenderHandEvent` 接入，`ZtRefitScreen` 继承自原版 `GunRefitScreen`，不修改 TACZ 服务端/客户端装卸发包协议，也不触碰枪械工作台（`GunSmithTableScreen`），因此对绝大多数 TACZ 附属模组天然友好。

### TACZ 附属模组

| 模组 | 状态 | 兼容性说明 |
| :--- | :---: | :--- |
| **TACZ 本体**（1.1.4+ / 1.2.0-hotfix） | ✅ 完整兼容 | 原生支持 1.2.0 瞄准镜增高架（Slot Adapters）、配件变体（Variants）、原厂虚拟配件（Virtual OEM）与原版镭射 HSV 调色滑条；1.1.x 下 1.2.0 专属层通过运行时类检测自动静默降级。 |
| **TACZ Addon**（`taczaddon` 1.x / 2.x） | ✅ 专项桥接 | 内置 `LiberateBridge` 软依赖反射桥：兼容 1.x/2.x「随意配件」、2.x「配件解锁制（`taczaddon:unlocked_attachments`）」及 2.x 外部容器/精妙背包改装来源快照；版本符号变更时自动退回原生路径。 |
| **TaCZ Tweaks**（`tacztweaks` 3.x） | ✅ 已实机验证 | 其改枪权限/缴械/冒险模式限制在按键与网络包层生效，与本模组完全协同；其 `dynamic_attachment_slots` 与本模组按枪械支持槽位动态排布的逻辑一致，无 Mixin 冲突。 |
| **GunsmithLib**（`gunsmithlib` 7.x） | ✅ 已实机验证 | 核查 `MixinGunItemRendererWrapper` 与 `MixinFirstPersonRenderEventHandler` 均与本模组注入点零重叠；扩展属性、Lua 脚本枪械与依赖 GunsmithLib 的枪包均正常改装与预览。 |
| **TaCZ Additions**（`taczadditions` 1.3.x） | ✅ 已实机验证 | 镭射开关、自由瞄准、可变倍率等功能与本模组无冲突，装卸配件沿用 TACZ 原生网络包。 |
| **LesRaisins Tactical**（`lrtactical`） | ✅ 已实机验证 | 仅作用于枪械工作台、战术近战与投掷物，不干涉改装界面。 |
| **TaCZ First to Third / TaCZ View / Shoulder Surfing** | ✅ 已实机验证 | 分别作用于第三人称渲染与视角插件，与本模组的模型级 `PoseStack` 轨道相机互不干扰。 |
| **TaCZ Blueprints / Slings / Labs / Presence / Gun Lights / Gunfire Overhaul / Immersive Ballistic / Pillagers Gun** | ✅ 已实机验证 | 作用于蓝图工作台、枪带、准星、光效、弹道与生物 AI，同屏实机测试零报错。 |
| **TaCZ: Fire Control Extension（火控扩展）** | ✅ 兼容 | 依托 GunsmithLib 与标准瞄具槽位协议，不改写 `GunRefitScreen` 界面。 |
| **其他直接重写 `GunRefitScreen` 或向 `GunRefitScreen#init` 硬插按钮的改枪 UI 模组** | ⚠️ 互斥/受限 | 由于本模组通过 `ScreenEvent.Opening` 接管并重写 `init()`，同类改枪 UI 接管模组会互斥，或往原生 `init()` 硬插的第三方按钮不会显示；可在设置或 `config/z_tweaks-client.toml` 中将 `refit.takeover = false` 临时切回原版改装界面。 |

### 渲染优化、光影与第三方枪包

- **Embeddium / Sodium Extras / Accelerated Rendering / ModernUI**：✅ 已实机验证兼容。所有引导线均通过 `PoseStack` + 原版 `GuiGraphics#fill` 绘制，免疫批处理与字体渲染冲突。
- **Oculus（Iris）光影**：✅ 兼容。`ScreenBlur` 在执行 3D 世界景深虚化前会自动检测当前绑定 FBO 是否为 `mainRenderTarget`——未开光影时同时启用「世界景深虚化 + 面板 5 点高斯毛玻璃」；开启光影包时自动跳过世界景深 pass 以保护光影 gbuffer，面板高斯毛玻璃仍正常工作（亦可在设置中一键关闭 `blur`）。
- **第三方自定义枪包**：✅ 广泛兼容。针对非标准骨骼模型内置了幽灵占位节点过滤（屏蔽 TACZ 为缺失骨骼自动生成的 `(0,0,0)` `FunctionalBedrockPart`）与弹匣 3D 网格包围盒中心计算（兼容直弹匣、扩容弹匣与弹鼓），极少数完全缺少定位骨骼的枪包会平滑回退到相对根骨骼布局。

---

## 自己构建

1. 将对应版本的 TACZ 本体 jar 放入 `libs/` 目录（文件名需与 `gradle.properties` 中的 `tacz_version` 一致）。
2. 执行构建命令：

```bash
./gradlew build      # 产物输出至 build/libs/
./gradlew runClient  # 启动开发测试客户端
```

---

## 版权与授权许可（License）

- **许可证**：[GNU General Public License v3.0 (GPL-3.0)](./LICENSE)
- **原仓库**：[https://github.com/MR1ZK/tacz-z-tweaks](https://github.com/MR1ZK/tacz-z-tweaks)（GPL-3.0）
- **上游依赖项目**：[https://github.com/MCModderAnchor/TACZ](https://github.com/MCModderAnchor/TACZ)（GPL-3.0）

本项目为 [MR1ZK/tacz-z-tweaks](https://github.com/MR1ZK/tacz-z-tweaks) 的开源衍生修改版本，完整保留原仓库的版权声明与 Git 提交历史，并继续遵循 **GPL-3.0** 协议发布，无任何担保。详见仓库根目录的 [LICENSE](./LICENSE) 文件。
