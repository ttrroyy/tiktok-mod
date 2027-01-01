/* Copyright 2026 ttrroyy. https://github.com/ttrroyy/tiktok-mod */
package app.morphe.patches.tiktok.misc.theme

import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.util.addInstructionsAtControlFlowLabel
import com.android.tools.smali.dexlib2.Opcode

private const val MONOCHROME_BUTTONS = "Lapp/morphe/extension/tiktok/theme/MonochromeButtons;"
private const val TUX_BUTTON = "Lcom/bytedance/tux/button/TuxButton;"

/**
 * Ensures monochrome white accent buttons always remain visible and consistent across all screens
 * (including sign-up, birthday/age gate, profile and dialogs), even when styled programmatically.
 */
internal fun monochromeButtonsPatch(active: () -> Boolean) = bytecodePatch {
    dependsOn(sharedExtensionPatch)
    execute {
        if (!active()) return@execute
        val tux = mutableClassDefBy(TUX_BUTTON)
        val targets = listOf("setButtonVariant", "setBackground", "setBackgroundDrawable")
        var hooked = 0
        for (method in tux.methods) {
            if (method.name !in targets) continue
            val mutable = method as? MutableMethod ?: continue
            val instructions = mutable.implementation?.instructions?.toList() ?: continue
            val returns = instructions.withIndex()
                .filter { it.value.opcode == Opcode.RETURN_VOID }
                .map { it.index }
            if (returns.isEmpty()) continue
            returns.asReversed().forEach { index ->
                mutable.addInstructionsAtControlFlowLabel(
                    index,
                    "invoke-static/range { p0 .. p0 }, $MONOCHROME_BUTTONS->normalize(Landroid/view/View;)V",
                )
            }
            hooked++
        }
        println("[Accent color] Hooked $hooked TuxButton methods for monochrome contrast and light-theme borders.")
    }
}
