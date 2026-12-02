/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.stories.viewstorymention

import app.crimera.patches.instagram.entity.dialogbox.instagramDialogBoxEntity
import app.crimera.patches.instagram.entity.mediadata.mediaDataEntity
import app.crimera.patches.instagram.entity.userdata.userDataEntity
import app.crimera.patches.instagram.entity.videoData.videoDataEntity
import app.crimera.patches.instagram.misc.settings.settingsPatch
import app.crimera.patches.instagram.misc.stories.handleStoryButtonPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.Constants.PATCHES_DESCRIPTOR
import app.crimera.patches.instagram.utils.enableSettings
import app.crimera.patches.instagram.entity.decoder.MEDIA_CLASS_NAME
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.fieldAccess
import app.morphe.patcher.patch.classDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

private const val PEOPLE_CELL_CLASS = "Lcom/instagram/igds/components/peoplecell/IgdsPeopleCell;"

private object SupportingTextViewFingerprint : Fingerprint(
    definingClass = PEOPLE_CELL_CLASS,
    name = "getAdditionalSupportingTextView",
    parameters = emptyList(),
    returnType = "Landroid/widget/TextView;",
    filters = listOf(
        fieldAccess(definingClass = "this", type = "Landroid/widget/TextView;", opcode = Opcode.IGET_OBJECT),
    ),
)

/**
 * People cell setter with [parameters]. The supporting text setter is told apart by [field], the view it updates.
 */
private fun peopleCellSetterFingerprint(parameters: List<String>, field: FieldReference?) = Fingerprint(
    definingClass = PEOPLE_CELL_CLASS,
    returnType = "V",
    parameters = parameters,
    filters = field?.let { listOf(fieldAccess(reference = it, opcode = Opcode.IGET_OBJECT)) },
)

private const val REEL_VIEWER_CLASS = "Linstagram/features/stories/fragment/ReelViewerFragment;"
private const val REEL_ITEM_CLASS = "Lcom/instagram/model/reels/ReelItem;"
private const val PILL_CLASS = "$PATCHES_DESCRIPTOR/story/StoryMentionsPill;"

// Runs each time a story becomes the one on screen.
private object StoryShownFingerprint : Fingerprint(
    definingClass = REEL_VIEWER_CLASS,
    returnType = "V",
    parameters = listOf(REEL_ITEM_CLASS, "L"),
    strings = listOf("ReelViewerFragment.onCurrentActiveItemBound"),
)

private object PauseStoryFingerprint : Fingerprint(
    definingClass = REEL_VIEWER_CLASS,
    returnType = "V",
    parameters = listOf(REEL_VIEWER_CLASS, "Ljava/lang/String;"),
    strings = listOf("pause_story"),
)

private object ResumeStoryFingerprint : Fingerprint(
    definingClass = REEL_VIEWER_CLASS,
    returnType = "V",
    parameters = listOf(REEL_VIEWER_CLASS, "Ljava/lang/String;"),
    strings = listOf("ReelViewerFragment.handleResume"),
)

@Suppress("unused")
val viewStoryMentionsPatch =
    patch(
        name = "View story mentions",
        description = "Add option to view visible and hidden story mentions.",
    ) {
        dependsOn(settingsPatch, handleStoryButtonPatch, userDataEntity, mediaDataEntity, instagramDialogBoxEntity, videoDataEntity)

        compatibleWith(COMPATIBILITY_INSTAGRAM)

        execute {
            val supportingField = SupportingTextViewFingerprint.instructionMatches.first().fieldReference

            val setters = mapOf(
                "setPrimaryText" to listOf("Ljava/lang/CharSequence;", "Z"),
                "setSupportingText" to listOf("Ljava/lang/CharSequence;"),
                "setProfileImage" to listOf("Lcom/instagram/common/typedurl/ImageUrl;", "Landroid/view/View\$OnClickListener;"),
            )
            setters.forEach { (name, parameters) ->
                val target = peopleCellSetterFingerprint(
                    parameters,
                    supportingField.takeIf { name == "setSupportingText" },
                ).originalMethod

                Fingerprint(
                    definingClass = "$PATCHES_DESCRIPTOR/story/ViewStoryMentionsPatch;",
                    name = name,
                    parameters = listOf(PEOPLE_CELL_CLASS) + parameters,
                    returnType = "V",
                    accessFlags = listOf(AccessFlags.PRIVATE, AccessFlags.STATIC),
                ).method.addInstruction(
                    0,
                    "invoke-virtual/range {p0 .. p${parameters.size}}, $target",
                )
            }

            mapOf("pauseStory" to PauseStoryFingerprint, "resumeStory" to ResumeStoryFingerprint).forEach { (name, target) ->
                Fingerprint(
                    definingClass = PILL_CLASS,
                    name = name,
                    parameters = listOf("Ljava/lang/Object;", "Ljava/lang/String;"),
                    returnType = "V",
                    accessFlags = listOf(AccessFlags.PRIVATE, AccessFlags.STATIC),
                ).method.addInstructions(
                    0,
                    """
                    check-cast p0, $REEL_VIEWER_CLASS
                    invoke-static { p0, p1 }, ${target.originalMethod}
                    """.trimIndent(),
                )
            }

            // The item's own media is the final field; the other Media field can change.
            val mediaField = classDefBy(REEL_ITEM_CLASS).instanceFields.single {
                it.type == MEDIA_CLASS_NAME && AccessFlags.FINAL.isSet(it.accessFlags)
            }
            StoryShownFingerprint.method.addInstructionsWithLabels(
                0,
                """
                move-object/from16 v0, p0
                invoke-virtual { v0 }, Landroidx/fragment/app/Fragment;->getView()Landroid/view/View;
                move-result-object v1
                move-object/from16 v2, p1
                if-eqz v2, :piko_no_story_item
                iget-object v2, v2, $mediaField
                :piko_no_story_item
                invoke-static { v0, v1, v2 }, $PILL_CLASS->onStoryShown(Ljava/lang/Object;Landroid/view/View;Ljava/lang/Object;)V
                """.trimIndent(),
            )

            enableSettings("viewStoryMentions")
        }
    }
