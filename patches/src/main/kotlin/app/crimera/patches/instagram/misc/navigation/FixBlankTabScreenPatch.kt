/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.navigation

import app.crimera.patches.instagram.misc.hookFlags.hookFlagsPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.addFlags
import app.crimera.patches.shared.parameterRegisterStart
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderOffsetInstruction
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11n
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction30t
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference

private const val FRAGMENT_TYPE = "Landroidx/fragment/app/Fragment;"
private const val USER_SESSION_TYPE = "Lcom/instagram/common/session/UserSession;"
private const val VIEW_PAGER2_TYPE = "Landroidx/viewpager2/widget/ViewPager2;"

private val FRAGMENT_IS_ADDED_REF = ImmutableMethodReference(
    FRAGMENT_TYPE,
    "isAdded",
    emptyList(),
    "Z",
)

private object SwipeableTabHostLoadFragmentFingerprint : Fingerprint(
    returnType = "V",
    parameters = emptyList(),
    strings = listOf(
        "IgSwipeableTabHostFragment.loadFragment",
        "swipeable_tab_host_unsupported_fragment",
    ),
)

private object SwipeableTabHostInternalOnResumeFingerprint : Fingerprint(
    classFingerprint = SwipeableTabHostLoadFragmentFingerprint,
    returnType = "V",
    strings = listOf(
        "IgSwipeableTabHostFragment.internalOnResume",
        "swipeable_tab_host_loaded_but_empty",
    ),
)

private object TabHostLoadFragmentFingerprint : Fingerprint(
    returnType = "V",
    parameters = emptyList(),
    strings = listOf("IgTabHostFragment.loadFragment"),
)

private object TabHostOnResumeFingerprint : Fingerprint(
    classFingerprint = TabHostLoadFragmentFingerprint,
    name = "onResume",
    returnType = "V",
    parameters = emptyList(),
    strings = listOf("IgTabHostFragment.onResume"),
)

private object MainTabControllerOnActivityResumeFingerprint : Fingerprint(
    returnType = "V",
    parameters = emptyList(),
    strings = listOf(
        "MainTabController",
        "onActivityResume: viewPager is null, recovering",
        "feed_viewpager_null_on_resume",
    ),
)

private object MainTabControllerInitFingerprint : Fingerprint(
    classFingerprint = MainTabControllerOnActivityResumeFingerprint,
    name = "<init>",
    strings = listOf("MainTabControllerImpl.BUNDLE_KEY_IS_CURRENT_TAB_LOADED"),
)

@Suppress("unused")
val fixBlankTabScreenPatch =
    patch(
        description = "Enables Instagram tab host recovery flags and fixes blank Home, Search, and DM tabs on resume.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(hookFlagsPatch)

        execute {
            addFlags("tabHostRecoveryFlags")

            val swipeableLoadMethod = SwipeableTabHostLoadFragmentFingerprint.method
            val swipeableLoadInstructions = swipeableLoadMethod.implementation!!.instructions

            val getChildFragmentManagerRef = swipeableLoadInstructions
                .firstOrNull {
                    it.opcode == Opcode.INVOKE_VIRTUAL &&
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == FRAGMENT_TYPE &&
                                ref.name == "getChildFragmentManager" &&
                                ref.parameterTypes.isEmpty()
                        } == true
                }
                ?.getReference<MethodReference>()
                ?: throw PatchException("Could not resolve Fragment.getChildFragmentManager()")

            val fragmentManagerType = getChildFragmentManagerRef.returnType
            val executePendingTransactionsRef = swipeableLoadInstructions
                .firstOrNull {
                    it.opcode == Opcode.INVOKE_VIRTUAL &&
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == fragmentManagerType &&
                                ref.parameterTypes.isEmpty() &&
                                ref.returnType == "V"
                        } == true
                }
                ?.getReference<MethodReference>()
                ?: throw PatchException("Could not resolve FragmentManager.executePendingTransactions()")

            // 1. Fix IgSwipeableTabHostFragment.internalOnResume:
            //    - Prevent fall-through from the normal READY_TO_LOAD_ON_RESUME load into the
            //      recovery check before the async child commit has completed.
            //    - Recover empty tabs in any state other than READY_TO_LOAD_ON_RESUME (including
            //      ATTACHED, not only LOADED).
            //    - Flush pending child fragment transactions before checking getCurrentChildFragment() == null.
            //    - Sync the action bar after recovery loads the child fragment.
            SwipeableTabHostInternalOnResumeFingerprint.method.apply {
                val impl = implementation!!
                val insns = impl.instructions
                val thisReg = parameterRegisterStart(this)
                val loadRef = ImmutableMethodReference.of(swipeableLoadMethod)

                val loadIndices = insns.indices.filter { idx ->
                    val insn = insns[idx]
                    (insn.opcode == Opcode.INVOKE_DIRECT || insn.opcode == Opcode.INVOKE_DIRECT_RANGE) &&
                        insn.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == loadRef.definingClass &&
                                ref.name == loadRef.name &&
                                ref.parameterTypes == loadRef.parameterTypes &&
                                ref.returnType == loadRef.returnType
                        } == true
                }
                if (loadIndices.size != 2) {
                    throw PatchException(
                        "Expected 2 loadFragment calls in IgSwipeableTabHostFragment.internalOnResume, found ${loadIndices.size}",
                    )
                }
                val firstLoadIndex = loadIndices[0]
                val recoveryLoadIndex = loadIndices[1]

                val syncActionBarIndex = firstLoadIndex + 1
                val syncActionBarRef = insns[syncActionBarIndex].let { insn ->
                    if (insn.opcode != Opcode.INVOKE_STATIC && insn.opcode != Opcode.INVOKE_STATIC_RANGE) {
                        throw PatchException("Expected static action bar sync call after loadFragment")
                    }
                    insn.getReference<MethodReference>()?.takeIf { ref ->
                        ref.definingClass == definingClass &&
                            ref.parameterTypes == listOf(definingClass) &&
                            ref.returnType == "V"
                    } ?: throw PatchException("Unexpected static call after loadFragment: ${insn.getReference<MethodReference>()}")
                }

                val readyStatePut = insns[recoveryLoadIndex - 1]
                if (readyStatePut.opcode != Opcode.IPUT_OBJECT || readyStatePut !is TwoRegisterInstruction) {
                    throw PatchException("Could not resolve READY_TO_LOAD_ON_RESUME register before recovery loadFragment")
                }
                val readyStateReg = readyStatePut.registerA

                val loadedBranchIndex = (syncActionBarIndex + 1 until recoveryLoadIndex).firstOrNull { idx ->
                    insns[idx].opcode == Opcode.IF_NE
                } ?: throw PatchException("Could not find LOADED state check in IgSwipeableTabHostFragment.internalOnResume")

                val loadedBranch = insns[loadedBranchIndex] as BuilderOffsetInstruction
                val loadedBranchRegs = loadedBranch as TwoRegisterInstruction
                val stateValReg = loadedBranchRegs.registerA
                val scratchReg = loadedBranchRegs.registerB
                if (stateValReg >= 16 || readyStateReg >= 16 || scratchReg >= 16) {
                    throw PatchException("Unexpected high register in IgSwipeableTabHostFragment.internalOnResume")
                }

                val postRecoveryLocation = loadedBranch.target.location
                val getCurrentChildIndex = loadedBranchIndex + 1
                val getCurrentChildRef = insns[getCurrentChildIndex].getReference<MethodReference>()
                    ?.takeIf { ref ->
                        ref.definingClass == definingClass &&
                            ref.parameterTypes.isEmpty() &&
                            ref.returnType == FRAGMENT_TYPE
                    }
                    ?: throw PatchException("Expected getCurrentChildFragment() after LOADED state check")
                // Keep unused check explicit so structural validation stays strict.
                check(getCurrentChildRef.returnType == FRAGMENT_TYPE)

                // Apply edits from highest index to lowest index so earlier indices stay valid.

                // (a) Sync action bar after recovery loadFragment() without hijacking labels on postRecoveryLocation.
                impl.addInstruction(
                    recoveryLoadIndex,
                    BuilderInstruction3rc(Opcode.INVOKE_DIRECT_RANGE, thisReg, 1, loadRef),
                )
                impl.replaceInstruction(
                    recoveryLoadIndex + 1,
                    BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, thisReg, 1, syncActionBarRef),
                )

                // (b) Flush pending child transactions before getCurrentChildFragment() and broaden
                //     the state check from (state == LOADED) to (state != READY_TO_LOAD_ON_RESUME).
                val flushInstructions = listOf(
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, thisReg, 1, FRAGMENT_IS_ADDED_REF),
                    BuilderInstruction11x(Opcode.MOVE_RESULT, scratchReg),
                    BuilderInstruction21t(Opcode.IF_EQZ, scratchReg, postRecoveryLocation.addNewLabel()),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, thisReg, 1, getChildFragmentManagerRef),
                    BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, scratchReg),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, scratchReg, 1, executePendingTransactionsRef),
                )
                flushInstructions.forEachIndexed { offset, instruction ->
                    impl.addInstruction(getCurrentChildIndex + offset, instruction)
                }
                impl.replaceInstruction(
                    loadedBranchIndex,
                    BuilderInstruction22t(
                        Opcode.IF_EQ,
                        stateValReg,
                        readyStateReg,
                        postRecoveryLocation.addNewLabel(),
                    ),
                )

                // (c) Skip the recovery check right after the normal READY_TO_LOAD_ON_RESUME load,
                //     preserving labels on the instruction after syncActionBarIndex.
                impl.addInstruction(
                    syncActionBarIndex,
                    BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, thisReg, 1, syncActionBarRef),
                )
                impl.replaceInstruction(
                    syncActionBarIndex + 1,
                    BuilderInstruction30t(Opcode.GOTO_32, postRecoveryLocation.addNewLabel()),
                )
            }

            // 2. Add empty-child recovery to classic IgTabHostFragment.onResume.
            val tabHostLoadMethod = TabHostLoadFragmentFingerprint.method
            val tabHostGetChildRef = tabHostLoadMethod.implementation!!.instructions
                .firstOrNull {
                    it.opcode == Opcode.INVOKE_VIRTUAL &&
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == tabHostLoadMethod.definingClass &&
                                ref.parameterTypes.isEmpty() &&
                                ref.returnType == FRAGMENT_TYPE
                        } == true
                }
                ?.getReference<MethodReference>()
                ?: throw PatchException("Could not resolve IgTabHostFragment.getCurrentChildFragment()")

            TabHostOnResumeFingerprint.method.apply {
                val impl = implementation!!
                val insns = impl.instructions
                val thisReg = parameterRegisterStart(this)

                val loadCallIndex = insns.indices.firstOrNull { idx ->
                    val insn = insns[idx]
                    (insn.opcode == Opcode.INVOKE_DIRECT || insn.opcode == Opcode.INVOKE_DIRECT_RANGE) &&
                        insn.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == tabHostLoadMethod.definingClass &&
                                ref.name == tabHostLoadMethod.name &&
                                ref.parameterTypes == tabHostLoadMethod.parameterTypes &&
                                ref.returnType == tabHostLoadMethod.returnType
                        } == true
                } ?: throw PatchException("Could not find loadFragment() call in IgTabHostFragment.onResume")

                val readyBranchIndex = loadCallIndex - 1
                val readyBranch = insns[readyBranchIndex] as? BuilderOffsetInstruction
                    ?: throw PatchException("Expected IF_NE before loadFragment() in IgTabHostFragment.onResume")
                if (readyBranch.opcode != Opcode.IF_NE || readyBranch !is TwoRegisterInstruction) {
                    throw PatchException("Expected IF_NE before loadFragment() in IgTabHostFragment.onResume")
                }

                val stateReg = readyBranch.registerA
                val readyReg = readyBranch.registerB
                val scratchReg = readyReg
                val skipLocation = readyBranch.target.location

                val recoveryCheck = listOf(
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, thisReg, 1, FRAGMENT_IS_ADDED_REF),
                    BuilderInstruction11x(Opcode.MOVE_RESULT, scratchReg),
                    BuilderInstruction21t(Opcode.IF_EQZ, scratchReg, skipLocation.addNewLabel()),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, thisReg, 1, getChildFragmentManagerRef),
                    BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, scratchReg),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, scratchReg, 1, executePendingTransactionsRef),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, thisReg, 1, tabHostGetChildRef),
                    BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, scratchReg),
                    BuilderInstruction21t(Opcode.IF_NEZ, scratchReg, skipLocation.addNewLabel()),
                )
                recoveryCheck.forEachIndexed { offset, instruction ->
                    impl.addInstruction(loadCallIndex + offset, instruction)
                }
                impl.replaceInstruction(
                    readyBranchIndex,
                    BuilderInstruction22t(
                        Opcode.IF_EQ,
                        stateReg,
                        readyReg,
                        impl.newLabelForIndex(loadCallIndex + recoveryCheck.size),
                    ),
                )
            }

            // 3. Add classic (non-ViewPager2) empty-tab-host recovery to MainTabControllerImpl.onActivityResume.
            val mainTabClass = MainTabControllerOnActivityResumeFingerprint.classDef
            val mainTabInitInsns = MainTabControllerInitFingerprint.method.implementation!!.instructions
            val bundleKeyIndex = mainTabInitInsns.indices.firstOrNull { idx ->
                mainTabInitInsns[idx].opcode in setOf(Opcode.CONST_STRING, Opcode.CONST_STRING_JUMBO) &&
                    mainTabInitInsns[idx].getReference<StringReference>()?.string ==
                    "MainTabControllerImpl.BUNDLE_KEY_IS_CURRENT_TAB_LOADED"
            } ?: throw PatchException("Could not locate BUNDLE_KEY_IS_CURRENT_TAB_LOADED in MainTabControllerImpl.<init>")

            val isCurrentTabLoadedField = (bundleKeyIndex + 1 until minOf(bundleKeyIndex + 8, mainTabInitInsns.size))
                .firstNotNullOfOrNull { idx ->
                    mainTabInitInsns[idx].takeIf { it.opcode == Opcode.IPUT_BOOLEAN }
                        ?.getReference<FieldReference>()
                        ?.takeIf { it.definingClass == mainTabClass.type }
                }
                ?: throw PatchException("Could not resolve isCurrentTabLoaded field in MainTabControllerImpl")

            // Resolve navControllerField (A02) and its getCurrentTabHostFragment() method from MainTabControllerImpl.A06().
            var navControllerField: FieldReference? = null
            var navGetCurrentFragmentRef: MethodReference? = null
            for (m in mainTabClass.methods) {
                if (m.parameterTypes.isNotEmpty() || m.returnType != FRAGMENT_TYPE) continue
                val mInsns = m.implementation?.instructions ?: continue
                val field = mInsns.firstOrNull {
                    it.opcode == Opcode.IGET_OBJECT &&
                        it.getReference<FieldReference>()?.definingClass == mainTabClass.type
                }?.getReference<FieldReference>() ?: continue
                val call = mInsns.firstOrNull {
                    it.opcode == Opcode.INVOKE_VIRTUAL &&
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == field.type &&
                                ref.parameterTypes.isEmpty() &&
                                ref.returnType == FRAGMENT_TYPE
                        } == true
                }?.getReference<MethodReference>() ?: continue
                navControllerField = field
                navGetCurrentFragmentRef = call
                break
            }
            if (navControllerField == null || navGetCurrentFragmentRef == null) {
                throw PatchException("Could not resolve tab nav controller in MainTabControllerImpl")
            }

            MainTabControllerOnActivityResumeFingerprint.method.apply {
                val impl = implementation!!
                val insns = impl.instructions
                val thisReg = parameterRegisterStart(this)

                val viewPagerIndex = insns.indices.firstOrNull { idx ->
                    insns[idx].opcode == Opcode.IGET_OBJECT &&
                        insns[idx].getReference<FieldReference>()?.let { ref ->
                            ref.definingClass == definingClass && ref.type == VIEW_PAGER2_TYPE
                        } == true
                } ?: throw PatchException("Could not resolve ViewPager2 field in MainTabControllerImpl.onActivityResume")

                val isViewPagerCallIndex = (viewPagerIndex + 1 until insns.size).firstOrNull { idx ->
                    insns[idx].opcode == Opcode.INVOKE_STATIC &&
                        insns[idx].getReference<MethodReference>()?.let { ref ->
                            ref.parameterTypes == listOf(USER_SESSION_TYPE) && ref.returnType == "Z"
                        } == true
                } ?: throw PatchException("Could not resolve isViewPagerEnabled() in MainTabControllerImpl.onActivityResume")

                val isViewPagerBranchIndex = (isViewPagerCallIndex + 1 until minOf(isViewPagerCallIndex + 4, insns.size))
                    .firstOrNull { idx -> insns[idx].opcode == Opcode.IF_EQZ }
                    ?: throw PatchException("Could not resolve IF_EQZ after isViewPagerEnabled() in MainTabControllerImpl.onActivityResume")
                val isViewPagerBranch = insns[isViewPagerBranchIndex] as BuilderOffsetInstruction
                val isViewPagerReg = (isViewPagerBranch as OneRegisterInstruction).registerA
                val returnLocation = isViewPagerBranch.target.location
                if (returnLocation.instruction?.opcode != Opcode.RETURN_VOID) {
                    throw PatchException("Expected isViewPagerEnabled() IF_EQZ to target return-void")
                }

                val isDestroyedField = insns.firstOrNull {
                    it.opcode == Opcode.IGET_BOOLEAN &&
                        it.getReference<FieldReference>()?.definingClass == definingClass
                }?.getReference<FieldReference>()
                    ?: throw PatchException("Could not resolve isDestroyed field in MainTabControllerImpl.onActivityResume")

                val setDefaultTabRef = insns.lastOrNull {
                    it.opcode == Opcode.INVOKE_VIRTUAL &&
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == definingClass &&
                                ref.parameterTypes.isEmpty() &&
                                ref.returnType == "V"
                        } == true
                }?.getReference<MethodReference>()
                    ?: throw PatchException("Could not resolve setDefaultTab() in MainTabControllerImpl.onActivityResume")

                val setDefaultTabMethod = mainTabClass.methods.firstOrNull {
                    it.name == setDefaultTabRef.name &&
                        it.parameterTypes == setDefaultTabRef.parameterTypes &&
                        it.returnType == setDefaultTabRef.returnType
                } ?: throw PatchException("Could not locate setDefaultTab() implementation")

                val getCurrentTabRef = setDefaultTabMethod.implementation!!.instructions.firstOrNull {
                    it.opcode == Opcode.INVOKE_VIRTUAL &&
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == definingClass &&
                                ref.parameterTypes.isEmpty() &&
                                ref.returnType.startsWith("L")
                        } == true
                }?.getReference<MethodReference>()
                    ?: throw PatchException("Could not resolve getCurrentTab() from setDefaultTab()")

                // Append classic-mode empty-tab-host recovery after return-void and redirect the
                // !isViewPagerEnabled branch to it. ViewPager2 mode never enters this block.
                val classicRecoveryIndex = insns.size
                val classicRecoveryInsns = listOf(
                    BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 1, thisReg),
                    BuilderInstruction22c(Opcode.IGET_BOOLEAN, 0, 1, isDestroyedField),
                    BuilderInstruction21t(Opcode.IF_NEZ, 0, returnLocation.addNewLabel()),
                    BuilderInstruction22c(Opcode.IGET_OBJECT, 0, 1, navControllerField),
                    BuilderInstruction21t(Opcode.IF_EQZ, 0, returnLocation.addNewLabel()),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, 0, 1, navGetCurrentFragmentRef),
                    BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0),
                    BuilderInstruction21t(Opcode.IF_NEZ, 0, returnLocation.addNewLabel()),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, 1, 1, getCurrentTabRef),
                    BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0),
                    BuilderInstruction21t(Opcode.IF_EQZ, 0, returnLocation.addNewLabel()),
                    BuilderInstruction11n(Opcode.CONST_4, 0, 0),
                    BuilderInstruction22c(Opcode.IPUT_BOOLEAN, 0, 1, isCurrentTabLoadedField),
                    BuilderInstruction3rc(Opcode.INVOKE_VIRTUAL_RANGE, 1, 1, setDefaultTabRef),
                    BuilderInstruction10x(Opcode.RETURN_VOID),
                )
                classicRecoveryInsns.forEach { impl.addInstruction(it) }
                impl.replaceInstruction(
                    isViewPagerBranchIndex,
                    BuilderInstruction21t(
                        Opcode.IF_EQZ,
                        isViewPagerReg,
                        impl.newLabelForIndex(classicRecoveryIndex),
                    ),
                )
            }
        }
    }
