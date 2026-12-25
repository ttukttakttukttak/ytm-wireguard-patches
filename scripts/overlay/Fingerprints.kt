package app.morphe.patches.music.misc.wireguard

import app.morphe.patcher.Fingerprint
import com.android.tools.smali.dexlib2.AccessFlags

internal const val EXTENSION_HOOK_CLASS = "Lapp/ytmwg/extension/WireGuardHook;"
internal const val CRONET_ENGINE_CLASS = "Lorg/chromium/net/CronetEngine;"
internal const val CRONET_BUILDER_CLASS = "Lorg/chromium/net/CronetEngine\$Builder;"

private const val PROXY_CLASS = "Lorg/chromium/net/Proxy;"
private const val PROXY_HTTP_CONNECT_CALLBACK_CLASS = "Lorg/chromium/net/Proxy\$HttpConnectCallback;"
private const val PROXY_OPTIONS_CLASS = "Lorg/chromium/net/ProxyOptions;"

internal object WgBuildExperimentalFingerprint : Fingerprint(
    definingClass = CRONET_BUILDER_CLASS,
    name = "buildExperimental",
    returnType = "Lorg/chromium/net/ExperimentalCronetEngine;",
    parameters = emptyList()
)

internal object WgBuildCronetFingerprint : Fingerprint(
    definingClass = CRONET_BUILDER_CLASS,
    name = "build",
    returnType = CRONET_ENGINE_CLASS,
    parameters = emptyList()
)

internal object WgMainCronetEngineFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = CRONET_ENGINE_CLASS,
    strings = listOf("Could not create CronetEngine")
)

internal object WgSetProxyOptionsFingerprint : Fingerprint(
    definingClass = CRONET_BUILDER_CLASS,
    name = "setProxyOptions",
    returnType = CRONET_BUILDER_CLASS,
    parameters = listOf(PROXY_OPTIONS_CLASS)
)

internal object WgCreateHttpProxyFingerprint : Fingerprint(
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

internal object WgFromProxyListWithIntFingerprint : Fingerprint(
    definingClass = PROXY_OPTIONS_CLASS,
    name = "fromProxyList",
    returnType = PROXY_OPTIONS_CLASS,
    parameters = listOf("Ljava/util/List;", "I")
)

internal object WgFromProxyListLegacyFingerprint : Fingerprint(
    definingClass = PROXY_OPTIONS_CLASS,
    name = "fromProxyList",
    returnType = PROXY_OPTIONS_CLASS,
    parameters = listOf("Ljava/util/List;")
)

internal object WgExtensionUseProxyListIntFingerprint : Fingerprint(
    definingClass = EXTENSION_HOOK_CLASS,
    name = "useProxyListInt",
    returnType = "Z",
    parameters = emptyList()
)

internal object WgCronetEnableQuicFingerprint : Fingerprint(
    definingClass = "/CronetEngine\$Builder;",
    name = "enableQuic",
    accessFlags = listOf(AccessFlags.PUBLIC),
    returnType = "L",
    parameters = listOf("Z")
)

internal object WgExperimentalCronetEnableQuicFingerprint : Fingerprint(
    definingClass = "/ExperimentalCronetEngine\$Builder;",
    name = "enableQuic",
    accessFlags = listOf(AccessFlags.PUBLIC),
    returnType = "L",
    parameters = listOf("Z")
)
