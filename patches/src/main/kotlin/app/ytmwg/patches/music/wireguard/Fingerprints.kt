package app.ytmwg.patches.music.wireguard

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.AccessFlags

internal const val EXTENSION_HOOK_CLASS = "Lapp/ytmwg/extension/WireGuardHook;"

internal const val CRONET_BUILDER_CLASS = "Lorg/chromium/net/CronetEngine\$Builder;"
private const val PROXY_CLASS = "Lorg/chromium/net/Proxy;"
private const val PROXY_HTTP_CONNECT_CALLBACK_CLASS = "Lorg/chromium/net/Proxy\$HttpConnectCallback;"
private const val PROXY_OPTIONS_CLASS = "Lorg/chromium/net/ProxyOptions;"

internal object YouTubeMusicApplicationInitFingerprint : Fingerprint(
    name = "onCreate",
    returnType = "V",
    parameters = emptyList(),
    filters = listOf(
        string("activity")
    )
)

internal object MusicActivityOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/google/android/apps/youtube/music/activities/MusicActivity;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;")
)

internal object BuildExperimentalFingerprint : Fingerprint(
    definingClass = CRONET_BUILDER_CLASS,
    name = "buildExperimental",
    returnType = "Lorg/chromium/net/ExperimentalCronetEngine;",
    parameters = emptyList()
)

internal object SetProxyOptionsFingerprint : Fingerprint(
    definingClass = CRONET_BUILDER_CLASS,
    name = "setProxyOptions",
    returnType = CRONET_BUILDER_CLASS,
    parameters = listOf(PROXY_OPTIONS_CLASS)
)

internal object CreateHttpProxyFingerprint : Fingerprint(
    definingClass = PROXY_CLASS,
    name = "createHttpProxy",
    returnType = PROXY_CLASS,
    parameters = listOf(
        "I",
        "Ljava/lang/String;",
        "I",
        "Ljava/util/concurrent/Executor;",
        PROXY_HTTP_CONNECT_CALLBACK_CLASS
    )
)

internal object FromProxyListWithIntFingerprint : Fingerprint(
    definingClass = PROXY_OPTIONS_CLASS,
    name = "fromProxyList",
    returnType = PROXY_OPTIONS_CLASS,
    parameters = listOf("Ljava/util/List;", "I")
)

internal object FromProxyListLegacyFingerprint : Fingerprint(
    definingClass = PROXY_OPTIONS_CLASS,
    name = "fromProxyList",
    returnType = PROXY_OPTIONS_CLASS,
    parameters = listOf("Ljava/util/List;")
)

internal object ExtensionUseProxyListIntFingerprint : Fingerprint(
    definingClass = EXTENSION_HOOK_CLASS,
    name = "useProxyListInt",
    returnType = "Z",
    parameters = emptyList()
)

internal object CronetEngineBuilderEnableQuicFingerprint : Fingerprint(
    definingClass = "/CronetEngine\$Builder;",
    name = "enableQuic",
    accessFlags = listOf(AccessFlags.PUBLIC),
    returnType = "L",
    parameters = listOf("Z")
)

internal object ExperimentalCronetEngineBuilderEnableQuicFingerprint : Fingerprint(
    definingClass = "/ExperimentalCronetEngine\$Builder;",
    name = "enableQuic",
    accessFlags = listOf(AccessFlags.PUBLIC),
    returnType = "L",
    parameters = listOf("Z")
)
