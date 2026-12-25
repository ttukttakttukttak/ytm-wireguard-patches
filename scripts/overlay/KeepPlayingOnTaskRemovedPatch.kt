package app.morphe.patches.music.misc.wireguard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.util.getFreeRegisterProvider
import app.morphe.patcher.util.returnEarly
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import com.android.tools.smali.dexlib2.iface.ClassDef
import java.util.logging.Logger

private const val KEEP_PLAYING_HOOK_CLASS = "Lapp/ytmwg/extension/KeepPlayingHook;"

@Suppress("unused")
val keepPlayingOnTaskRemovedPatch = patch(
    name = "Keep playing on task removed",
    description = "Keeps YouTube Music playing in the background even when swiped away from Recent Apps, " +
        "similar to Samsung Music (sets stopWithTask=false and intercepts Service.onTaskRemoved).",
    default = true
) {
    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)

    extendWith("extensions/wireguard.mpe")

    execute {
        val logger = Logger.getLogger("KeepPlayingOnTaskRemovedPatch")

        // 1. Ensure playback/media services in AndroidManifest.xml do not stop when task is removed.
        resourceXml("AndroidManifest.xml").use { manifest ->
            val application = manifest.elements("application").firstOrNull()
                ?: throw PatchException("AndroidManifest.xml missing <application> element.")

            var updatedServices = 0
            application.children("service").forEach { service ->
                val stopWithTask = service.attribute("android:stopWithTask")
                val fgType = service.attribute("android:foregroundServiceType").orEmpty().lowercase()
                val name = service.attribute("android:name").orEmpty().lowercase()

                val isMediaOrPlayback = fgType.contains("mediaplayback") ||
                    name.contains("player") ||
                    name.contains("playback") ||
                    name.contains("music") ||
                    name.contains("media") ||
                    name.contains("background")

                if (stopWithTask == "true" || isMediaOrPlayback) {
                    service.setAttribute("android:stopWithTask", "false")
                    updatedServices++
                }
            }
            logger.info("Set android:stopWithTask=\"false\" on $updatedServices service(s)")
        }

        // 2. Collect all non-framework classes overriding Service.onTaskRemoved(Intent).
        val targetClasses = mutableListOf<ClassDef>()
        classDefForEach { classDef ->
            val type = classDef.type
            if (type.startsWith("Landroid/") || type.startsWith("Lapp/ytmwg/")) {
                return@classDefForEach
            }
            val hasOnTaskRemoved = classDef.methods.any { m ->
                m.name == "onTaskRemoved" &&
                    m.returnType == "V" &&
                    m.parameterTypes == listOf("Landroid/content/Intent;") &&
                    m.implementation != null
            }
            if (hasOnTaskRemoved) {
                targetClasses += classDef
            }
        }

        if (targetClasses.isEmpty()) {
            logger.warning("No Service.onTaskRemoved(Intent) methods found in target APK.")
            return@execute
        }

        // 3. Intercept each onTaskRemoved(Intent) so playback continues when the toggle is enabled.
        var patchedCount = 0
        targetClasses.forEach { classDef ->
            val mutableClass = mutableClassDefBy(classDef)
            val mutableMethod = mutableClass.methods.firstOrNull { m ->
                m.name == "onTaskRemoved" &&
                    m.returnType == "V" &&
                    m.parameterTypes == listOf("Landroid/content/Intent;") &&
                    m.implementation != null
            } ?: return@forEach

            val freeReg = runCatching {
                mutableMethod.getFreeRegisterProvider(0, 1).getFreeRegister()
            }.getOrNull()

            if (freeReg != null && freeReg in 0..255) {
                mutableMethod.addInstructionsWithLabels(
                    0,
                    """
                        invoke-static {}, $KEEP_PLAYING_HOOK_CLASS->shouldKeepPlayingOnTaskRemoved()Z
                        move-result v$freeReg
                        if-eqz v$freeReg, :ytmwg_continue_task_removed
                        return-void
                        :ytmwg_continue_task_removed
                        nop
                    """
                )
            } else {
                mutableMethod.returnEarly()
            }
            patchedCount++
            logger.info("Patched onTaskRemoved in ${classDef.type} (freeReg=$freeReg)")
        }
        logger.info("Patched $patchedCount Service.onTaskRemoved(Intent) method(s)")
    }
}
