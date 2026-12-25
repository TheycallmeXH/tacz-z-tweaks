package com.ztweaks.client;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IAttachment;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.api.item.builder.AttachmentItemBuilder;
import com.tacz.guns.network.NetworkHandler;
import com.tacz.guns.network.message.ClientMessageInstallVirtualAttachment;
import com.tacz.guns.network.message.ClientMessageSetAttachmentVariant;
import com.tacz.guns.network.message.ClientMessageSetSlotAdapter;
import com.tacz.guns.resource.index.CommonAttachmentIndex;
import com.tacz.guns.resource.index.CommonAttachmentVariantIndex;
import com.tacz.guns.resource.index.CommonSlotAdapterIndex;
import com.tacz.guns.util.SlotAdapterHelper;
import com.tacz.guns.util.VariantHelper;
import com.tacz.guns.util.VirtualOemAttachment;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * TACZ 1.2.0 新增改装功能兼容层：
 * <ul>
 *   <li><b>槽位适配器 / 瞄准镜增高架（Slot Adapters）</b>：{@link SlotAdapterHelper} + {@link ClientMessageSetSlotAdapter}</li>
 *   <li><b>配件变体（Attachment Variants）</b>：{@link VariantHelper} + {@link ClientMessageSetAttachmentVariant}</li>
 *   <li><b>原厂虚拟配件（Virtual OEM Attachments）</b>：{@link VirtualOemAttachment} + {@link ClientMessageInstallVirtualAttachment}</li>
 * </ul>
 *
 * <p>集中收口在一个类里并用运行时类存在性兜底：在 TACZ 1.2.0+ 上完整启用，在 1.1.x 上自动静默跳过而不触发 {@link NoClassDefFoundError}。</p>
 */
public final class Tacz120Compat {

    private static final boolean AVAILABLE = detect();

    private Tacz120Compat() {
    }

    private static boolean detect() {
        try {
            Class.forName("com.tacz.guns.util.SlotAdapterHelper", false, Tacz120Compat.class.getClassLoader());
            Class.forName("com.tacz.guns.util.VariantHelper", false, Tacz120Compat.class.getClassLoader());
            Class.forName("com.tacz.guns.util.VirtualOemAttachment", false, Tacz120Compat.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /** 一个槽位适配器（增高架）选项；{@code id == null} 表示「无 / 直接安装」。 */
    public record AdapterOption(@Nullable ResourceLocation id, String name,
                                boolean selected, boolean enabled, @Nullable String disabledReason) {
    }

    /** 一个配件变体选项；{@code id == null} 表示「默认外观」。 */
    public record VariantOption(@Nullable ResourceLocation id, String name, boolean selected) {
    }

    // ------------------------------------------------------------------ 槽位适配器（瞄准镜增高架等）

    public static List<AdapterOption> listSlotAdapters(ItemStack gun, AttachmentType type) {
        if (!AVAILABLE || gun == null || gun.isEmpty() || type == null || type == AttachmentType.NONE) {
            return List.of();
        }
        try {
            IGun iGun = IGun.getIGunOrNull(gun);
            if (iGun == null) {
                return List.of();
            }
            List<Map.Entry<ResourceLocation, CommonSlotAdapterIndex>> raw =
                    SlotAdapterHelper.getAvailableSlotAdapters(gun, type);
            if (raw.isEmpty()) {
                return List.of();
            }
            ItemStack installed = iGun.getAttachment(gun, type);
            ResourceLocation installedId = null;
            if (!installed.isEmpty()) {
                IAttachment att = IAttachment.getIAttachmentOrNull(installed);
                if (att == null || att.getType(installed) != type) {
                    return List.of();
                }
                installedId = att.getAttachmentId(installed);
            }
            ResourceLocation current = SlotAdapterHelper.getSelectedAvailableSlotAdapter(gun, type);
            String reqUnload = I18n.get("gui.tacz.refit.adapter_requires_unload");

            List<AdapterOption> options = new ArrayList<>(raw.size() + 1);
            boolean directAllowed = installedId == null || SlotAdapterHelper.allowsDirectAttachment(gun, installedId);
            String noneName = I18n.exists("gui.tacz.refit.adapter_none")
                    ? I18n.get("gui.tacz.refit.adapter_none")
                    : I18n.get("gui.z_tweaks.refit.adapter.none");
            options.add(new AdapterOption(null, noneName, current == null, directAllowed,
                    directAllowed ? null : reqUnload));

            for (Map.Entry<ResourceLocation, CommonSlotAdapterIndex> entry : raw) {
                ResourceLocation id = entry.getKey();
                CommonSlotAdapterIndex index = entry.getValue();
                String nameKey = index.getPojo() != null ? index.getPojo().getName() : null;
                String display = (nameKey != null && I18n.exists(nameKey))
                        ? I18n.get(nameKey) : id.getPath();
                boolean allowed = installedId == null || index.allowsAttachment(installedId);
                options.add(new AdapterOption(id, display, id.equals(current), allowed,
                        allowed ? null : reqUnload));
            }
            return options;
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    @Nullable
    public static String activeAdapterShortName(ItemStack gun, AttachmentType type) {
        if (!AVAILABLE || gun == null || gun.isEmpty() || type == null || type == AttachmentType.NONE) {
            return null;
        }
        try {
            ResourceLocation current = SlotAdapterHelper.getSelectedAvailableSlotAdapter(gun, type);
            if (current == null) {
                return null;
            }
            for (Map.Entry<ResourceLocation, CommonSlotAdapterIndex> entry :
                    SlotAdapterHelper.getAvailableSlotAdapters(gun, type)) {
                if (current.equals(entry.getKey())) {
                    String nameKey = entry.getValue().getPojo() != null ? entry.getValue().getPojo().getName() : null;
                    return (nameKey != null && I18n.exists(nameKey)) ? I18n.get(nameKey) : current.getPath();
                }
            }
            return current.getPath();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void applySlotAdapter(int gunSlotIndex, AttachmentType type, @Nullable ResourceLocation adapterId) {
        if (!AVAILABLE || type == null || type == AttachmentType.NONE) {
            return;
        }
        try {
            NetworkHandler.CHANNEL.sendToServer(new ClientMessageSetSlotAdapter(gunSlotIndex, type, adapterId));
        } catch (Throwable ignored) {
        }
    }

    public static void applySlotAdapterToClone(ItemStack gunClone, AttachmentType type,
                                               @Nullable ResourceLocation adapterId) {
        if (!AVAILABLE || gunClone == null || gunClone.isEmpty() || type == null || type == AttachmentType.NONE) {
            return;
        }
        try {
            if (adapterId == null) {
                SlotAdapterHelper.removeSlotAdapter(gunClone, type);
            } else {
                SlotAdapterHelper.setSlotAdapter(gunClone, type, adapterId);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 配件变体

    public static List<VariantOption> listVariants(ItemStack installedAttachment) {
        if (!AVAILABLE || installedAttachment == null || installedAttachment.isEmpty()) {
            return List.of();
        }
        try {
            IAttachment att = IAttachment.getIAttachmentOrNull(installedAttachment);
            if (att == null) {
                return List.of();
            }
            ResourceLocation attId = att.getAttachmentId(installedAttachment);
            if (attId == null) {
                return List.of();
            }
            List<Map.Entry<ResourceLocation, CommonAttachmentVariantIndex>> matched =
                    TimelessAPI.getAllCommonAttachmentVariantIndex().stream()
                            .filter(e -> e.getValue() != null && e.getValue().appliesTo(attId))
                            .sorted(Comparator.comparingInt(e -> e.getValue().getSort()))
                            .toList();
            if (matched.isEmpty()) {
                return List.of();
            }
            ResourceLocation current = VariantHelper.getVariant(installedAttachment);
            List<VariantOption> options = new ArrayList<>(matched.size() + 1);
            String defName = I18n.exists("gui.tacz.refit.variant_default")
                    ? I18n.get("gui.tacz.refit.variant_default")
                    : I18n.get("gui.z_tweaks.refit.variant.default");
            options.add(new VariantOption(null, defName, current == null));
            for (Map.Entry<ResourceLocation, CommonAttachmentVariantIndex> entry : matched) {
                ResourceLocation id = entry.getKey();
                String nameKey = entry.getValue().getPojo() != null ? entry.getValue().getPojo().getName() : null;
                String display = (nameKey != null && I18n.exists(nameKey))
                        ? I18n.get(nameKey) : id.getPath();
                options.add(new VariantOption(id, display, id.equals(current)));
            }
            return options;
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    public static void applyVariant(int gunSlotIndex, AttachmentType type, @Nullable ResourceLocation variantId) {
        if (!AVAILABLE || type == null || type == AttachmentType.NONE) {
            return;
        }
        try {
            NetworkHandler.CHANNEL.sendToServer(new ClientMessageSetAttachmentVariant(gunSlotIndex, type, variantId));
        } catch (Throwable ignored) {
        }
    }

    public static void applyVariantToClone(ItemStack gunClone, IGun iGun, AttachmentType type,
                                           @Nullable ResourceLocation variantId) {
        if (!AVAILABLE || gunClone == null || gunClone.isEmpty() || type == null || type == AttachmentType.NONE) {
            return;
        }
        try {
            ItemStack installed = iGun.getAttachment(gunClone, type);
            if (installed.isEmpty()) {
                return;
            }
            ItemStack copy = installed.copy();
            if (variantId == null) {
                VariantHelper.removeVariant(copy);
            } else {
                VariantHelper.setVariant(copy, variantId);
            }
            iGun.installAttachment(gunClone, copy);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 原厂虚拟配件（Virtual OEM）

    /** 判断指定配件在当前枪械的该槽位上是否允许作为 TACZ 1.2.0 原厂虚拟配件直接安装。 */
    public static boolean isVirtualOemAvailable(ItemStack gun, IGun iGun, AttachmentType type,
                                                ResourceLocation attachmentId) {
        if (!AVAILABLE || gun == null || gun.isEmpty() || iGun == null || attachmentId == null) {
            return false;
        }
        try {
            ResourceLocation gunId = iGun.getGunId(gun);
            if (gunId == null) {
                return false;
            }
            return VirtualOemAttachment.isAllowedVirtualOem(gunId, attachmentId, type)
                    && VirtualOemAttachment.shouldShowIcon(gunId, attachmentId, type);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isVirtualOemMarked(ItemStack stack) {
        if (!AVAILABLE || stack == null || stack.isEmpty()) {
            return false;
        }
        try {
            return VirtualOemAttachment.isMarked(stack);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void installVirtualOem(int gunSlotIndex, AttachmentType type, ResourceLocation attachmentId) {
        if (!AVAILABLE || type == null || type == AttachmentType.NONE || attachmentId == null) {
            return;
        }
        try {
            NetworkHandler.CHANNEL.sendToServer(
                    new ClientMessageInstallVirtualAttachment(gunSlotIndex, type, attachmentId));
        } catch (Throwable ignored) {
        }
    }

    /** 列出未在背包中出现但可原厂虚拟安装的配件（供需要时查询）。 */
    public static List<ItemStack> listVirtualOem(ItemStack gun, IGun iGun, AttachmentType type,
                                                 Set<ResourceLocation> ownedIds) {
        if (!AVAILABLE || gun == null || gun.isEmpty() || iGun == null) {
            return List.of();
        }
        try {
            ResourceLocation gunId = iGun.getGunId(gun);
            if (gunId == null) {
                return List.of();
            }
            List<ItemStack> out = new ArrayList<>();
            for (Map.Entry<ResourceLocation, CommonAttachmentIndex> entry : TimelessAPI.getAllCommonAttachmentIndex()) {
                CommonAttachmentIndex idx = entry.getValue();
                if (idx == null || idx.getType() != type || ownedIds.contains(entry.getKey())) {
                    continue;
                }
                if (!VirtualOemAttachment.isAllowedVirtualOem(gunId, entry.getKey(), type)
                        || !VirtualOemAttachment.shouldShowIcon(gunId, entry.getKey(), type)) {
                    continue;
                }
                ItemStack stack = AttachmentItemBuilder.create().setId(entry.getKey()).build();
                if (iGun.allowAttachment(gun, stack)) {
                    VirtualOemAttachment.mark(stack);
                    out.add(stack);
                }
            }
            return out;
        } catch (Throwable ignored) {
            return List.of();
        }
    }
}
