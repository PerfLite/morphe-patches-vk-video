package app.morphe.patches.vkvideo.layout

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patches.vkvideo.shared.Constants.COMPATIBILITY_VK_VIDEO
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val SPLASH_CONFIG = "Lcom/vk/splashscreen/api/SplashScreenConfig;"
private const val HAPTIC_TYPE = "Lcom/vk/splashscreen/api/SplashScreenConfig\$HapticType;"
private const val SPLASH_VIDEO_URI = "asset:///lego_splash_screen_460_30fps.mp4"

internal object SplashScreenConfigInitFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("J", "J", "J", "Z", HAPTIC_TYPE, "Z"),
    custom = { method, classDef ->
        classDef.type == SPLASH_CONFIG && method.name == "<init>"
    }
)

internal object SplashControllerVideoFingerprint : Fingerprint(
    strings = listOf(SPLASH_VIDEO_URI)
)

@Suppress("unused")
val disableSplashPatch = bytecodePatch(
    name = "Disable splash animation & vibration",
    description = "Removes the startup video splash playback (ExoPlayer), skips the artificial splash delay (minDurationMillis), and disables startup haptic vibration.",
    default = false
) {
    compatibleWith(COMPATIBILITY_VK_VIDEO)

    execute {
        val configInit = SplashScreenConfigInitFingerprint.methodOrNull
            ?: throw IllegalStateException("DisableSplashPatch: SplashScreenConfig.<init> not found")

        // Overwrite constructor parameters before they are stored into fields:
        // p1-p2 = minDurationMillis, p3-p4 = maxDurationMillis,
        // p5-p6 = maxSystemSplashScreenDurationMillis, p8 = hapticType, p9 = isHapticLooped.
        configInit.addInstructions(
            0,
            """
                const-wide/16 p1, 0x0
                const-wide/16 p3, 0x0
                const-wide/16 p5, 0x0
                sget-object p8, $HAPTIC_TYPE->NONE:$HAPTIC_TYPE
                const/4 p9, 0x0
            """
        )
        println("DisableSplashPatch: zeroed splash durations and forced HapticType.NONE")

        val controllerMethod = SplashControllerVideoFingerprint.methodOrNull
            ?: throw IllegalStateException("DisableSplashPatch: splash video controller method not found")
        val impl = controllerMethod.implementation
            ?: throw IllegalStateException("DisableSplashPatch: splash video controller method has no implementation")

        val instructions = impl.instructions.toList()
        val uriIndex = instructions.indexOfFirst {
            it is ReferenceInstruction && it.reference.toString().contains(SPLASH_VIDEO_URI)
        }
        var noppedCalls = 0
        if (uriIndex >= 0) {
            val end = minOf(instructions.size, uriIndex + 25)
            for (i in uriIndex until end) {
                val insn = instructions[i]
                if (insn is ReferenceInstruction &&
                    (insn.opcode == Opcode.INVOKE_INTERFACE || insn.opcode == Opcode.INVOKE_VIRTUAL)
                ) {
                    val ref = insn.reference as? MethodReference ?: continue
                    if (ref.returnType == "V" && ref.definingClass.startsWith("Landroidx/media3/")) {
                        controllerMethod.replaceInstruction(i, "nop")
                        noppedCalls++
                    }
                }
            }
        }

        // Also guard against any void call left right after Uri.parse if player type changed.
        if (noppedCalls == 0 && uriIndex >= 0) {
            println("WARNING: DisableSplashPatch: no androidx.media3 void calls found after splash URI; durations & haptic still disabled")
        } else {
            println("DisableSplashPatch: nopped $noppedCalls ExoPlayer call(s) after splash video URI")
        }
    }
}
