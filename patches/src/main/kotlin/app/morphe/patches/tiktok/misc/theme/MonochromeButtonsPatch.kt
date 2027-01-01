/* Copyright 2026 ttrroyy. https://github.com/ttrroyy/tiktok-mod */
package app.morphe.patches.tiktok.misc.theme

import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.util.addInstructionsAtControlFlowLabel
import com.android.tools.smali.dexlib2.Opcode

private const val MONOCHROME_BUTTONS = "Lapp/morphe/extension/tiktok/theme/MonochromeButtons;"
private const val TUX_BUTTON = "Lcom/bytedance/tux/button/TuxButton;"
private const val RELATION_BUTTON = "Lcom/ss/android/ugc/aweme/relation/follow/ui/RelationButton;"
private val DUAL_BALL_CLASSES = listOf(
    "LX/03I6;",
    "LX/07VO;",
    "Lcom/ss/android/ugc/tools/view/widget/DoubleColorBallAnimationView;",
)
private val INBOX_BUBBLE_INFLATERS = listOf(
    "Lcom/by/andInflater/awemenotice_mus_new_popview_notification;",
    "Lcom/by/andInflater/awemenotice_mus_new_popview_notification_side;",
)

/**
 * Ensures monochrome white accent buttons, dual-ball spinners, and AndInflater notification bubbles
 * always remain visible and consistent across both light and dark screens.
 */
internal fun monochromeButtonsPatch(active: () -> Boolean) = bytecodePatch {
    dependsOn(sharedExtensionPatch)
    execute {
        if (!active()) return@execute
        val tux = mutableClassDefBy(TUX_BUTTON)
        val targets = listOf("setButtonVariant", "setButtonVariantInner", "setBackground", "setBackgroundDrawable")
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
        // Hook RelationButton ("Подписаться") separately because it overrides setButtonVariant.
        runCatching { mutableClassDefBy(RELATION_BUTTON) }.getOrNull()?.let { rel ->
            for (method in rel.methods) {
                if (method.name != "setButtonVariant") continue
                val mutable = method as? MutableMethod ?: continue
                val returns = mutable.implementation?.instructions?.toList()?.withIndex()
                    ?.filter { it.value.opcode == Opcode.RETURN_VOID }?.map { it.index }.orEmpty()
                returns.asReversed().forEach { index ->
                    mutable.addInstructionsAtControlFlowLabel(
                        index,
                        "invoke-static/range { p0 .. p0 }, $MONOCHROME_BUTTONS->normalize(Landroid/view/View;)V",
                    )
                }
                hooked++
            }
        }
        // Hook all 3 dual-ball loading spinners (LX/03I6, LX/07VO, DoubleColorBallAnimationView)
        // in <init> and LIZ() (zero per-frame overhead at 120 Hz).
        var spinnersHooked = 0
        for (cls in DUAL_BALL_CLASSES) {
            val def = runCatching { mutableClassDefBy(cls) }.getOrNull() ?: continue
            for (method in def.methods) {
                val isTarget = (method.name == "<init>" && method.parameterTypes.isNotEmpty()) || method.name == "LIZ"
                if (!isTarget) continue
                val mutable = method as? MutableMethod ?: continue
                val impl = mutable.implementation ?: continue
                val returns = impl.instructions.toList().withIndex()
                    .filter { it.value.opcode == Opcode.RETURN_VOID }.map { it.index }
                if (returns.isEmpty()) continue
                returns.asReversed().forEach { index ->
                    mutable.addInstructionsAtControlFlowLabel(
                        index,
                        """
                            invoke-static/range { p0 .. p0 }, $MONOCHROME_BUTTONS->dualBallColor1(Landroid/view/View;)I
                            move-result v0
                            iput v0, p0, $cls->LL:I
                            invoke-static/range { p0 .. p0 }, $MONOCHROME_BUTTONS->dualBallColor2(Landroid/view/View;)I
                            move-result v0
                            iput v0, p0, $cls->LLJJJIL:I
                        """.trimIndent(),
                    )
                }
                spinnersHooked++
            }
        }
        // Hook AndInflater floating Inbox bubble classes (they bypass XML and hardcode ?attr/hr white).
        var bubblesHooked = 0
        for (cls in INBOX_BUBBLE_INFLATERS) {
            val def = runCatching { mutableClassDefBy(cls) }.getOrNull() ?: continue
            for (method in def.methods) {
                if (method.name != "LIZ" || method.returnType != "Landroid/view/View;") continue
                val mutable = method as? MutableMethod ?: continue
                val instructions = mutable.implementation?.instructions?.toList() ?: continue
                val returns = instructions.withIndex()
                    .filter { it.value.opcode == Opcode.RETURN_OBJECT }.map { it.index }
                returns.asReversed().forEach { index ->
                    val reg = (instructions[index] as com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction).registerA
                    mutable.addInstructionsAtControlFlowLabel(
                        index,
                        "invoke-static/range { v$reg .. v$reg }, $MONOCHROME_BUTTONS->applyInboxBubbleContrast(Landroid/view/View;)V",
                    )
                }
                bubblesHooked++
            }
        }
        println("[Accent color] Hooked $hooked button methods, $spinnersHooked spinner methods, $bubblesHooked inbox bubble inflaters.")
    }
}
