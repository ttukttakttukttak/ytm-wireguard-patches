package app.morphe.patches.music.misc.wireguard

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.listApkEntries
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.patch.resourceXmlOrNull
import app.morphe.patcher.util.returnEarly
import app.morphe.patches.all.misc.clone.setOrGetFallbackPackageName
import app.morphe.patches.music.misc.extension.hooks.YouTubeMusicApplicationInitFingerprint
import app.morphe.patches.music.misc.extension.sharedExtensionPatch
import app.morphe.patches.music.misc.gms.Constants.MUSIC_PACKAGE_NAME
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import app.morphe.patches.music.shared.MusicActivityOnCreateFingerprint
import app.morphe.util.findInstructionIndicesReversedOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import java.io.InputStream
import java.util.logging.Logger

private const val SETTINGS_ACTIVITY_CLASS = "app.ytmwg.extension.ui.WireGuardSettingsActivity"
private const val NATIVE_LIB_NAME = "libwgproxy.so"
private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

@Suppress("unused")
val wireGuardProxyPatch = patch(
    name = "WireGuard built-in proxy",
    description = "Embeds a userspace WireGuard HTTP CONNECT proxy (wireguard-go + netstack) inside YouTube Music. " +
        "Supports standard WireGuard .conf files (including Surfshark hostname endpoints) without using Android VpnService.",
    default = true
) {
    dependsOn(sharedExtensionPatch)

    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)

    extendWith("extensions/wireguard.mpe")

    execute {
        val logger = Logger.getLogger("WireGuardProxyPatch")

        listOf(
            WgBuildExperimentalFingerprint,
            WgBuildCronetFingerprint,
            WgMainCronetEngineFingerprint,
            WgSetProxyOptionsFingerprint,
            WgCreateHttpProxyFingerprint,
            WgFromProxyListWithIntFingerprint,
            WgFromProxyListLegacyFingerprint,
            WgExtensionUseProxyListIntFingerprint,
            WgCronetEnableQuicFingerprint,
            WgExperimentalCronetEnableQuicFingerprint
        ).forEach { it.clearMatch() }

        // 1. Verify required Cronet ProxyOptions APIs exist and detect overload signature.
        WgSetProxyOptionsFingerprint.method
        WgCreateHttpProxyFingerprint.method

        val usesProxyListInt = when {
            WgFromProxyListWithIntFingerprint.methodOrNull != null -> true
            WgFromProxyListLegacyFingerprint.methodOrNull != null -> false
            else -> throw PatchException("Target YouTube Music APK does not expose Cronet ProxyOptions.fromProxyList.")
        }
        logger.info("Cronet ProxyOptions.fromProxyList uses int fail-behavior overload: $usesProxyListInt")
        WgExtensionUseProxyListIntFingerprint.method.returnEarly(usesProxyListInt)

        // 2. Hook Application.onCreate and MusicActivity.onCreate using invoke-static/range + Object.
        YouTubeMusicApplicationInitFingerprint.method.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, $EXTENSION_HOOK_CLASS->initialize(Ljava/lang/Object;)V"
        )
        MusicActivityOnCreateFingerprint.method.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, $EXTENSION_HOOK_CLASS->initialize(Ljava/lang/Object;)V"
        )

        // 3. Hook CronetEngine$Builder.buildExperimental() AND build() to apply our local WireGuard HTTP proxy
        // and register every built CronetEngine with Morphe's CronetTransport (for SpoofVideoStreams).
        val buildExpMethod = WgBuildExperimentalFingerprint.method
        buildExpMethod.apply {
            addInstruction(
                0,
                "invoke-static/range { p0 .. p0 }, $EXTENSION_HOOK_CLASS->applyProxyOptions($CRONET_BUILDER_CLASS)V"
            )
            findInstructionIndicesReversedOrThrow(Opcode.RETURN_OBJECT).forEach { index ->
                val register = getInstruction<OneRegisterInstruction>(index).registerA
                addInstruction(
                    index,
                    "invoke-static/range { v$register .. v$register }, $EXTENSION_HOOK_CLASS->recordCronetEngine(Ljava/lang/Object;)V"
                )
            }
        }
        WgBuildCronetFingerprint.methodOrNull?.let { buildMethod ->
            if (buildMethod != buildExpMethod) {
                buildMethod.apply {
                    addInstruction(
                        0,
                        "invoke-static/range { p0 .. p0 }, $EXTENSION_HOOK_CLASS->applyProxyOptions($CRONET_BUILDER_CLASS)V"
                    )
                    findInstructionIndicesReversedOrThrow(Opcode.RETURN_OBJECT).forEach { index ->
                        val register = getInstruction<OneRegisterInstruction>(index).registerA
                        addInstruction(
                            index,
                            "invoke-static/range { v$register .. v$register }, $EXTENSION_HOOK_CLASS->recordCronetEngine(Ljava/lang/Object;)V"
                        )
                    }
                }
            }
        }
        WgMainCronetEngineFingerprint.methodOrNull?.apply {
            findInstructionIndicesReversedOrThrow(Opcode.RETURN_OBJECT).forEach { index ->
                val register = getInstruction<OneRegisterInstruction>(index).registerA
                addInstruction(
                    index,
                    "invoke-static/range { v$register .. v$register }, $EXTENSION_HOOK_CLASS->setMainCronetEngine(Ljava/lang/Object;)V"
                )
            }
        }

        // 4. Hook Cronet enableQuic(Z) so QUIC is cleanly disabled while WireGuard proxy is active.
        listOf(
            WgCronetEnableQuicFingerprint,
            WgExperimentalCronetEnableQuicFingerprint
        ).forEach { fp ->
            fp.methodOrNull?.addInstructions(
                0,
                """
                    invoke-static/range { p1 .. p1 }, $EXTENSION_HOOK_CLASS->overrideEnableQuic(Z)Z
                    move-result p1
                """
            )
        }

        // 5. Inject libwgproxy.so for every supported ABI already present in the target APK.
        val apkAbis = listApkEntries("lib/")
            .mapNotNull { entry ->
                val parts = entry.split('/')
                if (parts.size >= 3 && parts[0] == "lib") parts[1] else null
            }
            .filter { it in SUPPORTED_ABIS }
            .toSet()

        if (apkAbis.isEmpty()) {
            throw PatchException(
                "No supported native ABI found under lib/ in target APK. Supported: $SUPPORTED_ABIS"
            )
        }

        val bundleClassLoader = WgBuildExperimentalFingerprint::class.java.classLoader
            ?: throw PatchException("Unable to obtain patch bundle ClassLoader.")

        apkAbis.forEach { abi ->
            val resourcePath = "wgproxy/$abi/$NATIVE_LIB_NAME"
            val stream: InputStream = bundleClassLoader.getResourceAsStream(resourcePath)
                ?: throw PatchException("Bundled WireGuard native binary missing: $resourcePath")

            val outFile = resourceFile("lib/$abi/$NATIVE_LIB_NAME", copy = false)
            outFile.parentFile?.mkdirs()
            stream.use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            logger.info("Injected $NATIVE_LIB_NAME for ABI $abi (${outFile.length()} bytes)")
        }

        // 6. Add English & Korean string resources before referencing them in XML.
        addStringResource("res/values/strings.xml", "ytmwg_settings_title", "WireGuard VPN")
        addStringResource(
            "res/values/strings.xml",
            "ytmwg_settings_summary",
            "Built-in WireGuard proxy settings (no VpnService)"
        )
        addStringResource("res/values-ko/strings.xml", "ytmwg_settings_title", "WireGuard VPN")
        addStringResource(
            "res/values-ko/strings.xml",
            "ytmwg_settings_summary",
            "내장 WireGuard 프록시 설정 (시스템 VPN 미사용)"
        )

        // 7. Patch AndroidManifest.xml: enable extractNativeLibs and register WireGuardSettingsActivity.
        resourceXml("AndroidManifest.xml").use { manifest ->
            val application = manifest.elements("application").firstOrNull()
                ?: throw PatchException("AndroidManifest.xml missing <application> element.")

            application.setAttribute("android:extractNativeLibs", "true")

            val alreadyRegistered = application.children("activity").any {
                it.attribute("android:name") == SETTINGS_ACTIVITY_CLASS
            }
            if (!alreadyRegistered) {
                application.appendChild("activity") {
                    setAttribute("android:name", SETTINGS_ACTIVITY_CLASS)
                    setAttribute("android:exported", "false")
                    setAttribute("android:excludeFromRecents", "true")
                    setAttribute("android:label", "@string/ytmwg_settings_title")
                }
            }
        }
    }

    finalize {
        // 8. Inject an explicit-Intent "WireGuard VPN" entry in finalize so the final package name
        // (e.g. app.morphe.android.apps.youtube.music after GmsCore support) is resolved accurately.
        // Android 14+ blocks implicit intents targeting android:exported="false" activities.
        val targetPackage = setOrGetFallbackPackageName(MUSIC_PACKAGE_NAME)
        resourceXmlOrNull("res/xml/settings_headers.xml")?.use { xml ->
            val screen = xml.elements("PreferenceScreen").firstOrNull() ?: return@use
            val alreadyPresent = screen.children.any {
                it.attribute("android:key") == "ytmwg_settings"
            }
            if (!alreadyPresent) {
                screen.insertChild(0, "Preference") {
                    setAttribute("android:key", "ytmwg_settings")
                    setAttribute("android:title", "@string/ytmwg_settings_title")
                    setAttribute("android:summary", "@string/ytmwg_settings_summary")
                    appendChild("intent") {
                        setAttribute("android:targetPackage", targetPackage)
                        setAttribute("android:targetClass", SETTINGS_ACTIVITY_CLASS)
                    }
                }
            }
        }
    }
}

private fun addStringResource(path: String, name: String, value: String) {
    resourceXml(path, copy = false).use { strings ->
        val existing = strings.root.children("string").firstOrNull { it.attribute("name") == name }
        if (existing != null) {
            existing.text = value
        } else {
            strings.root.appendChild("string") {
                setAttribute("name", name)
                text = value
            }
        }
    }
}
