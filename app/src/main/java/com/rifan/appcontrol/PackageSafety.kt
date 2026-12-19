package com.rifan.appcontrol

enum class SafetyLevel {
    USER,
    SAFE,
    CAUTION,
    CRITICAL
}

object PackageSafety {

    /**
     * Hard-locked packages that can cause bootloop, SystemUI crash, or recovery wipe
     * (especially on Xiaomi HyperOS / MIUI and AOSP Android).
     */
    private val criticalExact: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.shell",
        "com.android.keychain",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.providers.settings",
        "com.android.providers.telephony",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.android.providers.downloads",
        "com.android.externalstorage",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.android.inputdevices",
        "com.android.webview",
        "com.google.android.webview",
        "com.android.bluetooth",
        "com.android.networkstack",
        "com.google.android.networkstack",
        "com.android.se",
        "com.android.localtransport",
        "com.android.statementservice",
        // Xiaomi / HyperOS / MIUI bootloop-critical packages
        "com.miui.securitycenter",
        "com.miui.securitycore",
        "com.miui.securityadd",
        "com.xiaomi.finddevice",
        "com.xiaomi.account",
        "com.miui.home",
        "com.miui.core",
        "com.miui.rom",
        "com.miui.system",
        "com.miui.powerkeeper",
        "com.lbe.security.miui",
        "com.miui.guardprovider",
        "com.miui.notification",
        "com.miui.packageinstaller",
        "com.xiaomi.xmsf",
        "com.xiaomi.xmsfkeeper",
        "com.miui.aod",
        "com.miui.screenrecorder"
    )

    private val criticalPrefixes: List<String> = listOf(
        "com.android.internal.",
        "android.auto_generated_rro",
        "com.qualcomm.qti.telephony",
        "com.mediatek.ims",
        "com.miui.systemAdSolution.core"
    )

    /**
     * Common OEM / Xiaomi HyperOS / Google / Facebook preinstalled bloatware
     * generally safe to uninstall for user 0 (and restorable via install-existing).
     */
    private val safeBloatware: Set<String> = setOf(
        "com.miui.msa.global",
        "com.miui.analytics",
        "com.miui.daemon",
        "com.miui.bugreport",
        "com.miui.yellowpage",
        "com.miui.hybrid",
        "com.miui.hybrid.accessory",
        "com.miui.miservice",
        "com.miui.videoplayer",
        "com.miui.player",
        "com.miui.compass",
        "com.miui.notes",
        "com.miui.weather2",
        "com.miui.cleaner",
        "com.miui.touchassistant",
        "com.miui.android.fashiongallery",
        "com.miui.miwallpaper",
        "com.miui.phrase",
        "com.miui.translation.kingsoft",
        "com.miui.translation.xmcloud",
        "com.miui.translationservice",
        "com.miui.cloudservice",
        "com.miui.cloudbackup",
        "com.miui.micloudsync",
        "com.miui.backup",
        "com.xiaomi.mipicks",
        "com.xiaomi.glgm",
        "com.xiaomi.joyose",
        "com.xiaomi.payment",
        "com.xiaomi.midrop",
        "com.xiaomi.scanner",
        "com.xiaomi.calendar",
        "com.xiaomi.discover",
        "com.mi.globalbrowser",
        "com.mi.globalminusscreen",
        "com.mi.android.globalFileexplorer",
        "com.mipay.wallet.in",
        "com.mipay.wallet.id",
        "com.facebook.services",
        "com.facebook.system",
        "com.facebook.appmanager",
        "com.facebook.katana",
        "com.google.android.apps.tachyon",
        "com.google.android.videos",
        "com.google.android.apps.wellbeing",
        "com.google.android.feedback",
        "com.google.android.marvin.talkback",
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.google.android.apps.podcasts",
        "com.google.android.apps.subscriptions.red",
        "com.google.android.apps.googleassistant",
        "com.google.android.music",
        "com.google.android.apps.magazines",
        "com.netflix.partner.activation",
        "com.opera.browser",
        "com.opera.preinstall",
        "com.spotify.music",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "cn.wps.xiaomi.abroad.lite"
    )

    fun classify(packageName: String, isSystem: Boolean): SafetyLevel {
        if (!isSystem) return SafetyLevel.USER
        if (criticalExact.contains(packageName) || criticalPrefixes.any { packageName.startsWith(it) }) {
            return SafetyLevel.CRITICAL
        }
        if (safeBloatware.contains(packageName)) {
            return SafetyLevel.SAFE
        }
        return SafetyLevel.CAUTION
    }

    fun isUninstallLocked(packageName: String, isSystem: Boolean): Boolean {
        return classify(packageName, isSystem) == SafetyLevel.CRITICAL
    }
}
