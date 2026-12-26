package com.ghostlocation

import android.content.Context
import android.content.SharedPreferences

/**
 * 会员与试用管理（位置精灵商业化核心）
 *
 * 规则（2026-08-19 修订）：
 * - 游客（未登录）安装后可直接进入主界面，享有 [FREE_SIM_LIMIT] 次免费模拟额度（设备级）。
 * - 注册 / 登录账号后，一次性赠送 [REGISTER_BONUS_LIMIT] 次「注册奖励」模拟额度。奖励为
 *   【独立池】，与免费池分开计数；用 [DeviceTrialStore] 一次性设备标志保证每设备仅
 *   发放一次，防止换号 / 反复注册白嫖。
 *   → 游客先注册：免费 5 次 + 奖励 5 次 = 共 10 次可用。
 *   → 免费 5 次用完后再注册：免费池已空（不退），奖励池补 5 次 = 注册后仅多 5 次。
 * - 付费会员（对接 WordPress / WeChat Pay）= 全部功能 + 无限地址 + 无限模拟。
 * - 模拟计数按【设备】记录（不随退出登录清零），且持久化到共享外部存储，
 *   见 [DeviceTrialStore]（/sdcard/.ghostlocation_trial_v1.dat），卸载重装不重置。
 *
 * 付费状态以 [PaymentManager] 的本地缓存为准，建议进入页面时先 [refreshPaid]。
 */
object MembershipManager {

    /** 游客免费模拟次数 */
    const val FREE_SIM_LIMIT = 5

    /** 注册 / 登录后一次性赠送的模拟次数（独立奖励池） */
    const val REGISTER_BONUS_LIMIT = 5

    /** 产品定价（仅前端展示用，服务端 wechat_pay.php 才是唯一真值） */
    const val PRICE_MONTHLY_YUAN = 19.9
    const val PRICE_ANNUAL_YUAN = 99.0
    const val DURATION_MONTHLY_DAYS = 30
    const val DURATION_ANNUAL_DAYS = 365

    /** 付费会员可见/可用的功能分组 */
    enum class Feature {
        /** 核心：添加模拟位置（免费用户唯一可用功能） */
        MOCK_LOCATION,
        /** WiFi 模拟 */
        WIFI_MOCK,
        /** 基站模拟 */
        BASESTATION_MOCK,
        /** 摇杆悬浮 */
        JOYSTICK,
        /** Root 模式（高级注入） */
        ROOT_MODE
    }

    /** 管理员账号（开发者 owner）：免付费、全功能直通。仅用于内部账号。 */
    const val ADMIN_USERNAME = "eakecn"

    /** 当前登录用户是否为管理员账号（免付费、全功能） */
    fun isAdmin(context: Context): Boolean {
        if (!UserManager.isLoggedIn()) return false
        return UserManager.getUserInfo()?.username == ADMIN_USERNAME
    }

    /**
     * 功能权限：
     * - 付费会员 / 管理员 → 全部功能可用。
     * - 免费（已登录）用户 → 仅开放核心 [Feature.MOCK_LOCATION]（添加模拟位置 + 5 次模拟 + 2 个地址）。
     *   其余功能（WiFi/基站/摇杆/Root 模式）需开通会员。
     */
    fun hasFeature(context: Context, feature: Feature): Boolean {
        if (isPaid(context)) return true
        return feature == Feature.MOCK_LOCATION
    }

    /** 是否已付费（本地缓存）；管理员账号恒为 true */
    fun isPaid(context: Context): Boolean {
        if (isAdmin(context)) return true
        return PaymentManager.isPaidLocal(context)
    }

    /** 联网刷新付费状态，返回是否付费 */
    suspend fun refreshPaid(context: Context): Boolean = PaymentManager.checkPaid(context)

    // ───────────────────────── 免费池（游客） ─────────────────────────

    /** 免费档已用模拟次数（设备级，跨账号、跨卸载保留） */
    fun getFreeSimUsed(context: Context): Int = DeviceTrialStore.get(context).freeUsed

    /** 免费池剩余；付费会员返回 [Int.MAX_VALUE] 表示无限 */
    fun getRemainingFreeSims(context: Context): Int {
        if (isPaid(context)) return Int.MAX_VALUE
        return (FREE_SIM_LIMIT - getFreeSimUsed(context)).coerceAtLeast(0)
    }

    // ─────────────────── 注册奖励池（一次性赠送） ───────────────────

    /** 本设备是否已发放过注册奖励（每设备仅一次，跨卸载保留） */
    fun hasRegisterBonusBeenGranted(context: Context): Boolean =
        DeviceTrialStore.get(context).bonusGiven

    /** 注册奖励池已用次数 */
    fun getBonusSimUsed(context: Context): Int = DeviceTrialStore.get(context).bonusUsed

    /** 注册奖励池剩余；未发放或付费会员返回 0 / [Int.MAX_VALUE] */
    fun getRemainingBonusSims(context: Context): Int {
        if (isPaid(context)) return Int.MAX_VALUE
        if (!hasRegisterBonusBeenGranted(context)) return 0
        return (REGISTER_BONUS_LIMIT - getBonusSimUsed(context)).coerceAtLeast(0)
    }

    /** 总剩余（免费池 + 奖励池）；付费会员返回 [Int.MAX_VALUE] 表示无限 */
    fun getTotalRemainingSims(context: Context): Int {
        if (isPaid(context)) return Int.MAX_VALUE
        return getRemainingFreeSims(context) + getRemainingBonusSims(context)
    }

    // ─────────────────────────── 消耗 / 门禁 ───────────────────────────

    /**
     * 消耗一次模拟额度：先扣免费池，免费池用满后再扣注册奖励池。
     * 付费会员不扣（无限）。改动即时落盘到设备级文件，避免刚扣完就退出导致写入丢失。
     */
    fun consumeSim(context: Context) {
        if (isPaid(context)) return
        val s = DeviceTrialStore.get(context)
        val kind = if (s.freeUsed < FREE_SIM_LIMIT) {
            s.freeUsed += 1
            "free"
        } else if (s.bonusGiven && s.bonusUsed < REGISTER_BONUS_LIMIT) {
            s.bonusUsed += 1
            "bonus"
        } else {
            "" // 无可用池（通常已被 canSimulate 拦截）
        }
        DeviceTrialStore.save(context, s)
        if (kind.isNotEmpty()) DeviceTrialStore.reportConsume(context, kind)
    }

    /** 是否还能继续模拟（免费池有剩余 或 奖励池有剩余 或 已付费） */
    fun canSimulate(context: Context): Boolean {
        if (isPaid(context)) return true
        val s = DeviceTrialStore.get(context)
        return s.freeUsed < FREE_SIM_LIMIT ||
               (s.bonusGiven && s.bonusUsed < REGISTER_BONUS_LIMIT)
    }

    /**
     * 注册 / 登录成功后调用：每设备仅发放一次注册奖励（跨卸载保留）。
     * 已付费会员调用时仅标记已发放（避免将来退费后被重复赠送），不增加额度。
     * @return 本次是否【新发放】了奖励（用于决定是否弹 Toast 提示）
     */
    fun grantRegisterBonus(context: Context): Boolean {
        val s = DeviceTrialStore.get(context)
        if (s.bonusGiven) return false
        s.bonusGiven = true
        DeviceTrialStore.save(context, s)
        DeviceTrialStore.reportGrantBonus(context)
        return !isPaid(context)
    }

    /** 仅用于测试 / 重置设备试用（正常流程不调用，避免被换号利用） */
    fun resetTrial(context: Context) {
        val s = DeviceTrialStore.get(context)
        s.freeUsed = 0
        s.bonusUsed = 0
        s.bonusGiven = false
        DeviceTrialStore.save(context, s)
    }
}
