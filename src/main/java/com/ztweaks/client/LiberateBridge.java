package com.ztweaks.client;

import com.mojang.logging.LogUtils;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.client.gui.GunRefitScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 与 <b>TACZ Addon</b>（{@code taczaddon}）对接的软依赖桥（同时兼容 1.x 与 2.x 重构版）。
 *
 * <p>覆盖三条扩展路径（全部通过反射探测，任意一步版本不匹配时静默降级，不拖垮界面）：</p>
 * <ul>
 *   <li><b>随意配件（Liberate）</b>：兼容新版 2.x（{@code client.config.ClientSyncedConfig#liberateAttachment()}
 *       + {@code network.NetworkHandler.CHANNEL}）与旧版 1.x（{@code common.LiberateAttachment#isLiberated(Player)}
 *       + {@code init.NetworkHandler.CHANNEL}），安装走 {@code LiberateAttachmentInstallPacket}；</li>
 *   <li><b>配件解锁制（AttachmentUnlocks，2.x）</b>：探测 {@code ClientSyncedConfig.unlockAttachments}，
 *       读取枪械 NBT {@code taczaddon:unlocked_attachments}，只允许对已解锁配件走随意安装通道；</li>
 *   <li><b>外部容器 / 随身背包来源（External Refit Sources，2.x）</b>：读取混入到 {@link GunRefitScreen}
 *       的 {@code taczaddon$refitSourceState} 快照，展示来自精妙背包、附近箱子与存储网络的配件，
 *       并通过 {@code RefitExternalAttachmentInstallPacket} 提交安装。</li>
 * </ul>
 */
public final class LiberateBridge {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String ADDON_MOD_ID = "taczaddon";
    private static final String UNLOCKED_TAG_KEY = "taczaddon:unlocked_attachments";

    // ---- 2.x（MerrySnow404/TACZ-addon 新架构）
    private static final String V2_CONFIG_CLASS = "com.mafuyu404.taczaddon.client.config.ClientSyncedConfig";
    private static final String V2_NETWORK_CLASS = "com.mafuyu404.taczaddon.network.NetworkHandler";
    private static final String V2_EXTERNAL_PACKET_CLASS =
            "com.mafuyu404.taczaddon.network.RefitExternalAttachmentInstallPacket";
    private static final String V2_LOCATOR_CLASS = "com.mafuyu404.taczaddon.storage.api.RefitSourceLocator";
    private static final String V2_SOURCE_STATE_FIELD = "taczaddon$refitSourceState";

    // ---- 1.x（旧版包名）
    private static final String V1_LIBERATE_CLASS = "com.mafuyu404.taczaddon.common.LiberateAttachment";
    private static final String V1_NETWORK_CLASS = "com.mafuyu404.taczaddon.init.NetworkHandler";

    // ---- 两代共用的安装包名
    private static final String LIBERATE_PACKET_CLASS =
            "com.mafuyu404.taczaddon.network.LiberateAttachmentInstallPacket";

    /** 来自精妙背包 / 附近容器 / 存储网络的单个外部候选配件。 */
    public record ExternalCandidate(ResourceLocation id, AttachmentType type, Object locator,
                                    ItemStack displayStack, long snapshotRequestId) {
    }

    private static boolean probed = false;
    private static boolean ready = false;
    private static boolean modernV2 = false;
    private static boolean externalReady = false;

    // 随意配件通道
    @Nullable
    private static Method isLiberatedV2;
    @Nullable
    private static Method isLiberatedV1;
    @Nullable
    private static Field unlockAttachmentsField;
    @Nullable
    private static Constructor<?> liberatePacketCtor;
    @Nullable
    private static Method sendToServer;
    @Nullable
    private static Object channel;

    // 外部存储来源通道（2.x）
    @Nullable
    private static Field refitSourceStateField;
    @Nullable
    private static Method getExternalCandidatesMethod;
    @Nullable
    private static Method getLatestRequestIdMethod;
    @Nullable
    private static Method candidateIdMethod;
    @Nullable
    private static Method candidateTypeMethod;
    @Nullable
    private static Method candidateLocatorMethod;
    @Nullable
    private static Method candidateDisplayStackMethod;
    @Nullable
    private static Constructor<?> externalPacketCtor;

    private LiberateBridge() {
    }

    /** 进程内只探测一次：先试 2.x 符号，拿不到再回退 1.x；同时探测外部容器桥。 */
    private static void probe() {
        if (probed) {
            return;
        }
        probed = true;
        if (!ModList.get().isLoaded(ADDON_MOD_ID)) {
            return;
        }
        if (probeV2()) {
            ready = true;
            modernV2 = true;
            probeExternalSources();
            LOGGER.info("[ztweaks] TACZ Addon 2.x 兼容桥已就绪（随意配件=OK, 解锁检测={}, 外部容器={}）",
                    unlockAttachmentsField != null ? "OK" : "无",
                    externalReady ? "OK" : "无");
            return;
        }
        if (probeV1()) {
            ready = true;
            modernV2 = false;
            LOGGER.info("[ztweaks] TACZ Addon 1.x 兼容桥已就绪（随意配件=OK）");
            return;
        }
        LOGGER.info("[ztweaks] 检测到 TACZ Addon，但 1.x / 2.x 兼容桥均未能匹配符号，退回原生路径");
    }

    private static boolean probeV2() {
        try {
            Class<?> configClass = Class.forName(V2_CONFIG_CLASS);
            Method liberateMethod = configClass.getMethod("liberateAttachment");
            Object netChannel = Class.forName(V2_NETWORK_CLASS).getField("CHANNEL").get(null);
            Method sender = findSendToServer(netChannel);
            Constructor<?> pktCtor = Class.forName(LIBERATE_PACKET_CLASS)
                    .getConstructor(int.class, ResourceLocation.class);
            if (sender == null) {
                return false;
            }
            sender.setAccessible(true);
            isLiberatedV2 = liberateMethod;
            channel = netChannel;
            sendToServer = sender;
            liberatePacketCtor = pktCtor;
            try {
                unlockAttachmentsField = configClass.getField("unlockAttachments");
            } catch (NoSuchFieldException ignored) {
                unlockAttachmentsField = null;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean probeV1() {
        try {
            Method liberateMethod = Class.forName(V1_LIBERATE_CLASS).getMethod("isLiberated", Player.class);
            Object netChannel = Class.forName(V1_NETWORK_CLASS).getField("CHANNEL").get(null);
            Method sender = findSendToServer(netChannel);
            Constructor<?> pktCtor = Class.forName(LIBERATE_PACKET_CLASS)
                    .getConstructor(int.class, ResourceLocation.class);
            if (sender == null) {
                return false;
            }
            sender.setAccessible(true);
            isLiberatedV1 = liberateMethod;
            channel = netChannel;
            sendToServer = sender;
            liberatePacketCtor = pktCtor;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void probeExternalSources() {
        try {
            Field stateField = GunRefitScreen.class.getDeclaredField(V2_SOURCE_STATE_FIELD);
            stateField.setAccessible(true);
            Class<?> stateClass = stateField.getType();
            Method getCandidates = stateClass.getMethod("getExternalCandidates");
            Method getRequestId = stateClass.getMethod("getLatestAcceptedRefreshRequestId");
            Class<?> locatorClass = Class.forName(V2_LOCATOR_CLASS);
            Constructor<?> extCtor = Class.forName(V2_EXTERNAL_PACKET_CLASS).getConstructor(
                    locatorClass, ResourceLocation.class, AttachmentType.class, int.class, long.class);

            refitSourceStateField = stateField;
            getExternalCandidatesMethod = getCandidates;
            getLatestRequestIdMethod = getRequestId;
            externalPacketCtor = extCtor;
            externalReady = true;
        } catch (Throwable e) {
            LOGGER.debug("[ztweaks] TACZ Addon 外部容器桥未启用（{}）", e.toString());
            externalReady = false;
        }
    }

    @Nullable
    private static Method findSendToServer(@Nullable Object netChannel) {
        if (netChannel == null) {
            return null;
        }
        for (Method method : netChannel.getClass().getMethods()) {
            if (method.getName().equals("sendToServer") && method.getParameterCount() == 1) {
                return method;
            }
        }
        return null;
    }

    /** 桥是否可用（addon 在装 且 随意配件句柄已就绪）。 */
    public static boolean ready() {
        probe();
        return ready;
    }

    /** 外部容器 / 精妙背包改装来源桥是否可用（仅 TACZ Addon 2.x）。 */
    public static boolean externalReady() {
        probe();
        return externalReady;
    }

    /** addon 是否装了（不管桥通不通）。 */
    public static boolean addonPresent() {
        probe();
        return ModList.get().isLoaded(ADDON_MOD_ID);
    }

    /** 这名玩家的「随意配件」或「配件解锁」虚拟通道是否正生效。 */
    public static boolean isActive(@Nullable Player player) {
        probe();
        if (!ready || player == null) {
            return false;
        }
        try {
            if (modernV2 && isLiberatedV2 != null) {
                return Boolean.TRUE.equals(isLiberatedV2.invoke(null));
            }
            if (isLiberatedV1 != null) {
                return Boolean.TRUE.equals(isLiberatedV1.invoke(null, player));
            }
            return false;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 当前是否处于 TACZ Addon 2.x 的「枪械配件解锁制」（unlockGunAttachments）模式。 */
    public static boolean isUnlockMode() {
        probe();
        if (!ready || !modernV2 || unlockAttachmentsField == null) {
            return false;
        }
        try {
            return unlockAttachmentsField.getBoolean(null);
        } catch (Throwable e) {
            return false;
        }
    }

    /** 检查指定配件是否已在这把枪的 {@code taczaddon:unlocked_attachments} NBT 中解锁。 */
    public static boolean isUnlocked(ItemStack gun, @Nullable ResourceLocation attachmentId) {
        if (gun == null || gun.isEmpty() || attachmentId == null) {
            return false;
        }
        CompoundTag entries = gun.getTagElement(UNLOCKED_TAG_KEY);
        return entries != null && entries.getBoolean(attachmentId.toString());
    }

    /**
     * 指定配件是否可通过随意配件通道安装：
     * <ul>
     *   <li>纯随意配件模式（{@code liberateAttachment=true, unlock=false}）：白名单内全部放行；</li>
     *   <li>解锁制模式（{@code unlock=true}）：仅放行已在枪械 NBT 中解锁的配件。</li>
     * </ul>
     */
    public static boolean canInstallLiberated(@Nullable Player player, ItemStack gun,
                                              @Nullable ResourceLocation attachmentId) {
        if (!isActive(player)) {
            return false;
        }
        return !isUnlockMode() || isUnlocked(gun, attachmentId);
    }

    /** 读取当前改装界面上 TACZ Addon 2.x 同步到的最新外部快照请求 id（缓存键用）。 */
    public static long externalSnapshotId(@Nullable GunRefitScreen screen) {
        probe();
        if (!externalReady || screen == null || refitSourceStateField == null || getLatestRequestIdMethod == null) {
            return -1L;
        }
        try {
            Object state = refitSourceStateField.get(screen);
            if (state == null) {
                return -1L;
            }
            Object result = getLatestRequestIdMethod.invoke(state);
            return result instanceof Long value ? value : -1L;
        } catch (Throwable e) {
            return -1L;
        }
    }

    /**
     * 读取当前界面中由 TACZ Addon 2.x 从精妙背包、附近容器与存储网络同步过来的可用配件。
     * 只在非随意配件模式下使用。
     */
    public static List<ExternalCandidate> externalCandidates(@Nullable GunRefitScreen screen) {
        probe();
        if (!externalReady || screen == null || refitSourceStateField == null
                || getExternalCandidatesMethod == null || getLatestRequestIdMethod == null) {
            return List.of();
        }
        try {
            Object state = refitSourceStateField.get(screen);
            if (state == null) {
                return List.of();
            }
            Object rawList = getExternalCandidatesMethod.invoke(state);
            if (!(rawList instanceof List<?> list) || list.isEmpty()) {
                return List.of();
            }
            Object reqObj = getLatestRequestIdMethod.invoke(state);
            long requestId = reqObj instanceof Long value ? value : -1L;
            List<ExternalCandidate> out = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                if (candidateIdMethod == null) {
                    Class<?> cls = item.getClass();
                    candidateIdMethod = cls.getMethod("attachmentId");
                    candidateTypeMethod = cls.getMethod("type");
                    candidateLocatorMethod = cls.getMethod("locator");
                    candidateDisplayStackMethod = cls.getMethod("displayStack");
                }
                Object idObj = candidateIdMethod.invoke(item);
                Object typeObj = candidateTypeMethod.invoke(item);
                Object locatorObj = candidateLocatorMethod.invoke(item);
                Object stackObj = candidateDisplayStackMethod.invoke(item);
                if (idObj instanceof ResourceLocation id
                        && typeObj instanceof AttachmentType type
                        && locatorObj != null
                        && stackObj instanceof ItemStack stack
                        && !stack.isEmpty()) {
                    out.add(new ExternalCandidate(id, type, locatorObj, stack.copy(), requestId));
                }
            }
            return out;
        } catch (Throwable e) {
            LOGGER.warn("[ztweaks] 读取 TACZ Addon 外部容器配件快照失败", e);
            return List.of();
        }
    }

    /**
     * 用 addon 自己的包安装随意/已解锁配件。**只在 {@link #canInstallLiberated} 为真时调**。
     *
     * @return true = 包已发出；false = 发送失败
     */
    public static boolean install(int gunSlotIndex, ResourceLocation attachmentId) {
        probe();
        if (!ready || liberatePacketCtor == null || sendToServer == null || channel == null) {
            return false;
        }
        try {
            Object packet = liberatePacketCtor.newInstance(gunSlotIndex, attachmentId);
            sendToServer.invoke(channel, packet);
            return true;
        } catch (Throwable e) {
            LOGGER.warn("[ztweaks] 发 Liberate 装件包失败，退回 TACZ 原生路径", e);
            return false;
        }
    }

    /**
     * 用 addon 2.x 的包从随身背包或附近容器安装外部配件。
     *
     * @return true = 包已发出；false = 发送失败
     */
    public static boolean installExternal(ExternalCandidate candidate, int gunSlotIndex) {
        probe();
        if (!externalReady || externalPacketCtor == null || sendToServer == null || channel == null
                || candidate == null) {
            return false;
        }
        try {
            Object packet = externalPacketCtor.newInstance(
                    candidate.locator(),
                    candidate.id(),
                    candidate.type(),
                    gunSlotIndex,
                    candidate.snapshotRequestId());
            sendToServer.invoke(channel, packet);
            return true;
        } catch (Throwable e) {
            LOGGER.warn("[ztweaks] 发外部容器装件包失败", e);
            return false;
        }
    }
}
