/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.module.modules.combat

import com.lambda.config.Tab
import com.lambda.config.automation.setDefaultAutomationConfig
import com.lambda.config.blocks.TargetingSettings
import com.lambda.config.editSetting
import com.lambda.config.hide
import com.lambda.config.hideAllExcept
import com.lambda.config.settings.comparable.boolSetting
import com.lambda.config.settings.comparable.enumSetting
import com.lambda.config.settings.numeric.doubleSetting
import com.lambda.config.settings.numeric.intSetting
import com.lambda.config.withEdits
import com.lambda.context.AutomatedSafeContext
import com.lambda.context.SafeContext
import com.lambda.event.events.ConnectionEvent
import com.lambda.event.events.HudRenderEvent
import com.lambda.event.events.InventoryEvent
import com.lambda.event.events.MovementEvent
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.event.listener.UnsafeListener.Companion.listenUnsafe
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapKind
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapMode
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapSpec
import com.lambda.interaction.manager.managers.hotbar.hotbarRequest
import com.lambda.interaction.manager.managers.rotating.RotationManager
import com.lambda.interaction.manager.managers.rotating.rotationRequest
import com.lambda.interaction.tools.PlayerDeepSwap
import com.lambda.interaction.tools.PlayerToolSearch
import com.lambda.interaction.tools.ToolSearch
import com.lambda.interaction.tools.WeaponSearch
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.module.modules.player.PacketMine
import com.lambda.threading.withSafeAutomated
import com.lambda.util.NamedEnum
import com.lambda.util.item.ItemStackUtils.attackDamage
import com.lambda.util.item.ItemStackUtils.attackSpeed
import com.lambda.util.math.random
import com.lambda.util.player.RotationUtils.lookAtEntity
import net.minecraft.entity.Entity
import net.minecraft.item.ItemStack
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket
import net.minecraft.util.Hand
import net.minecraft.world.GameMode

object KillAura : Module(
    name = "KillAura",
    description = "Attacks entities",
    tag = ModuleTag.COMBAT,
    modulePriority = 90
) {
    private const val GENERAL_TAB = "General"
    private const val TARGETING_TAB = "Targeting"

    @Tab(GENERAL_TAB) private val rotationMode by enumSetting("Rotation Mode", RotationMode.Minimal)
    @Tab(GENERAL_TAB) private val swap by boolSetting("Swap", true, "Silently swap to the item with the highest damage; only the server-held slot changes, your selected slot and hand stay put")
    @Tab(GENERAL_TAB) private val disableWhileGliding by boolSetting("Disable While Gliding", false, "Disables when gliding with an elytra")
    @Tab(GENERAL_TAB) private val pauseOnUsingItem by boolSetting("Pause On Using Item", true, "Pauses attacking while using an item, such as eating, drinking, shielding, or drawing a bow")
    @Tab(GENERAL_TAB) private val pauseOnBreakingBlock by boolSetting("Pause On Breaking Block", true, "Pauses attacking while a block is being broken")
    @Tab(GENERAL_TAB) private val pauseOnLag by boolSetting("Pause On Lag", true, "Pauses attacking while server latency exceeds the lag pause threshold")
    @Tab(GENERAL_TAB) private val lagPauseThreshold by intSetting("Lag Pause Threshold", KillAuraPauseGates.DEFAULT_LAG_THRESHOLD_MS, 0..5000, 50, "Latency in milliseconds above which Pause On Lag pauses attacking", unit = " ms") { pauseOnLag }
    @Tab(GENERAL_TAB) private val damageMode by enumSetting("Damage Mode", DamageMode.Dps)
    @Tab(GENERAL_TAB) private val attackMode by enumSetting("Attack Mode", AttackMode.Cooldown)
    @Tab(GENERAL_TAB) private val cooldownShrink by intSetting("Cooldown Offset", 0, 0..5, 1) { attackMode == AttackMode.Cooldown }
    @Tab(GENERAL_TAB) private val hitDelay1 by doubleSetting("Hit Delay 1", 2.0, 0.0..20.0, 1.0) { attackMode == AttackMode.Delay }
    @Tab(GENERAL_TAB) private val hitDelay2 by doubleSetting("Hit Delay 2", 6.0, 0.0..20.0, 1.0) { attackMode == AttackMode.Delay }

    @Tab(TARGETING_TAB) private val targetingSettings by configBlock(TargetingSettings.CombatSettings(this))

    @Suppress("unused")
    private enum class RotationMode {
        Full,
        Minimal,
        None
    }

    private enum class AttackMode {
        Cooldown,
        Delay
    }

    val target: Entity?
        get() = targetingSettings.target<Entity>()

    private var lastAttackTime = 0L
    private var hitDelay = 100.0
    private var cooldownFromSwap = false

    /** Main-inventory home slots of weapons this module Deep Swap staged. */
    private val stagedWeaponHomeSlots = mutableSetOf<Int>()
    private var deepSwapIdleTicks = 0

    /** Ticks without a target before staged weapons are restored. */
    private const val DEEP_SWAP_IDLE_RESTORE_TICKS = 20

    /** Listener priority so settle-gated Deep Swap clicks precede input-stage requests. */
    private const val DEEP_SWAP_CLICK_PRIORITY = 1000

    /**
     * PacketMine registers the shared Deep Swap drivers while it is
     * enabled; KillAura drives the same shared service only while
     * PacketMine is disabled, so a pending click is never pumped twice
     * when both modules are on.
     */
    private val deepSwapDriversActive: Boolean get() = PacketMine.isDisabled

    @Suppress("unused")
    enum class DamageMode(
        override val displayName: String,
        val block: SafeContext.(ItemStack) -> Double
    ) : NamedEnum {
        Dps("Damage Per Second", { player.attackDamage(stack = it) * player.attackSpeed(stack = it) }),
        Total("Hit Damage", { player.attackDamage(stack = it) })
    }

    private fun SafeContext.attackReady(ticks: Int) =
        when (attackMode) {
            AttackMode.Cooldown -> cooldownFromSwap || player.getAttackCooldownProgress(0.5f + ticks) + cooldownShrink / 20f >= 1f
            AttackMode.Delay -> System.currentTimeMillis() - lastAttackTime + ticks * 50 >= hitDelay
        }

    /**
     * The pause gate applying this tick, if any (see
     * [KillAuraPauseGates]). Lag reads the player-list latency sample
     * (0 when none is known yet, which never pauses). An open chest,
     * shulker, or inventory screen is recorded in the input but is
     * deliberately not a gate: attacks are issued as packets while
     * the screen stays open and it is never force-closed. The cursor
     * gate is the one deliberate deviation and always applies.
     */
    private fun SafeContext.currentPauseReason(): KillAuraPauseReason? =
        KillAuraPauseGates.pauseReason(
            KillAuraPauseInput(
                cursorHasItem = !player.currentScreenHandler.cursorStack.isEmpty,
                usingItem = player.isUsingItem,
                breakingBlock = interaction.isBreakingBlock,
                pingMs = connection.getPlayerListEntry(player.uuid)?.latency?.toLong() ?: 0L,
                pauseOnUsingItem = pauseOnUsingItem,
                pauseOnBreakingBlock = pauseOnBreakingBlock,
                pauseOnLag = pauseOnLag,
                lagThresholdMs = lagPauseThreshold,
                screenOpen = mc.currentScreen != null
            )
        )

    /**
     * Queues the restore click for every weapon this module staged, so
     * each displaced stack returns to its home hotbar slot. The click is
     * settle-gated and attributed to this module's Packet Budget by the
     * shared Deep Swap service.
     */
    private fun SafeContext.restoreStagedWeapons() {
        if (stagedWeaponHomeSlots.isEmpty()) return
        stagedWeaponHomeSlots.toList().forEach { homeSlot ->
            PlayerDeepSwap.sessionForHomeSlot(homeSlot)?.let { session ->
                PlayerDeepSwap.queueRestore(session, name)
            }
        }
        stagedWeaponHomeSlots.clear()
    }

    /**
     * Holds [slot] as the server-held slot through the shared Hidden
     * Swap arbitration at weapon priority, above PacketMine mining, in
     * silent mode: only held-slot packets are emitted (counted against
     * this module's Packet Budget by the hotbar manager), while the
     * client selected slot, hotbar rendering, and rendered hand stay
     * with the player's own selection. Renewing the hold is what keeps
     * the server fighting with the chosen weapon; attack simulation
     * reads the server-held stack through the manager's stage window.
     */
    context(automatedSafeContext: AutomatedSafeContext)
    private fun acquireWeapon(slot: Int): Boolean =
        automatedSafeContext.hotbarRequest(slot) {
            hiddenSwap(
                HiddenSwapSpec(
                    owner = name,
                    priority = HiddenSwapSpec.WEAPON_PRIORITY,
                    kind = HiddenSwapKind.Hold,
                    mode = HiddenSwapMode.Silent,
                    consumerModule = name
                )
            )
        }.submit().done

    /**
     * Deep Swap staging for a best weapon that sits in the main
     * inventory. The stage is queued when the weapon beats the hotbar
     * baseline under the shared ranking; fighting then continues with
     * the baseline weapon until the staged weapon lands in the hotbar,
     * or defers this tick when the hotbar holds no baseline at all.
     * Returns the hotbar slot to hold this tick, or null to defer.
     *
     * While a non-player container menu (chest, shulker, ...) is open
     * or the cursor carries an item, no staging (or stale-session
     * restore) click is queued at all: a click could land in that
     * menu's slot space or corrupt the user's drag. Fighting simply
     * continues with the hotbar baseline (or the already server-held
     * weapon) through Hidden Swap, whose held-slot packets work
     * identically with the screen open, and staging resumes once the
     * menu closes and the cursor is empty. The shared
     * [PlayerDeepSwap] service additionally never executes a pending
     * click while either condition holds, covering a stage queued
     * just before the menu opened.
     */
    context(automatedSafeContext: AutomatedSafeContext)
    private fun stageBestWeapon(
        best: PlayerToolSearch.WeaponChoice,
        choices: List<PlayerToolSearch.WeaponChoice>
    ): Int? {
        val baseline = PlayerToolSearch.hotbarWeaponBaseline(choices)

        val stagingPlayer = automatedSafeContext.player
        if (KillAuraPauseGates.shouldDeferDeepSwapStaging(
                nonPlayerContainerOpen = stagingPlayer.currentScreenHandler !== stagingPlayer.playerScreenHandler,
                cursorHasItem = !stagingPlayer.currentScreenHandler.cursorStack.isEmpty
            )
        ) {
            return baseline?.candidate?.slotIndex
        }

        // A live session claims this tool is staged but it sits in the
        // main inventory again (moved by hand): restore the displaced
        // stack and fight on with the baseline this tick, as PacketMine
        // does for a stale tool session.
        PlayerDeepSwap.sessionForHomeSlot(best.candidate.slotIndex)?.let { stale ->
            stagedWeaponHomeSlots.remove(best.candidate.slotIndex)
            PlayerDeepSwap.queueRestore(stale, name)
            return baseline?.candidate?.slotIndex
        }

        if (baseline == null || WeaponSearch.beatsHotbarBaseline(best.candidate, baseline.candidate)) {
            if (!PlayerDeepSwap.hasPendingStageFor(best.candidate.slotIndex)) {
                val target = ToolSearch.chooseStagingSlot(
                    PlayerToolSearch.hotbarWeaponSlotStates(choices),
                    automatedSafeContext.player.inventory.selectedSlot
                )
                if (target != null &&
                    PlayerDeepSwap.queueStage(PlayerToolSearch.deepSwapChoice(best), target, name)
                ) {
                    stagedWeaponHomeSlots.add(best.candidate.slotIndex)
                }
            }
        }

        return baseline?.candidate?.slotIndex
    }

    /**
     * Picks the best weapon across all 36 inventory slots under the
     * current damage mode and holds it as the server-held slot. A main
     * inventory winner is Deep Swap staged first (see [stageBestWeapon]).
     * Returns false when the attack must defer this tick: no baseline
     * weapon to fight with while the winner stages, or the hidden swap
     * hold was denied (for example while a visible item use excludes
     * hidden swapping). With no weapon stack at all there is nothing to
     * swap and the attack proceeds with the held item.
     */
    context(automatedSafeContext: AutomatedSafeContext)
    private fun handleWeaponSwap(): Boolean {
        val choices = PlayerToolSearch.weaponChoices { stack -> damageMode.block(automatedSafeContext, stack) }
        if (choices.isEmpty()) return true

        val best = PlayerToolSearch.bestWeapon(choices) ?: return true
        val slot = if (WeaponSearch.needsTransfer(best.candidate)) {
            stageBestWeapon(best, choices)
        } else {
            best.candidate.slotIndex
        } ?: return false

        return acquireWeapon(slot)
    }

    init {
        setDefaultAutomationConfig()
            .withEdits {
                hideAllExcept(::buildConfig, ::hotbarConfig, ::rotationConfig)
                buildConfig.apply {
                    hide(
                        ::pathing,
                        ::spleefEntities, ::maxPendingActions, ::actionTimeout,
                        ::maxBuildDependencies, ::blockReach
                    )
                }
                hotbarConfig::tickStageMask.editSetting { defaultValue(mutableSetOf(TickEvent.Pre)) }
            }

        listen<InventoryEvent.HotbarSlot.Update> { cooldownFromSwap = true }

        // Shared Deep Swap drivers for a main-inventory best weapon,
        // active only while PacketMine does not drive the service.
        listen<MovementEvent.InputUpdate> { event ->
            if (deepSwapDriversActive) PlayerDeepSwap.onInputUpdate(event.input)
        }

        listen<TickEvent.Input.Post>({ DEEP_SWAP_CLICK_PRIORITY }) {
            if (deepSwapDriversActive) withSafeAutomated { PlayerDeepSwap.executePendingClick() }
        }

        // Deep Swap HUD masking (hotbar HUD only; see PlayerDeepSwap).
        listen<HudRenderEvent> { event ->
            if (deepSwapDriversActive) PlayerDeepSwap.renderHudMask(event.context)
        }

        listen<TickEvent.Post> {
            if (deepSwapDriversActive) {
                PlayerDeepSwap.onTickEnd()
                PlayerDeepSwap.pumpSettle()
            }
            // No target (or swapping turned off) for a while: restore
            // every staged weapon so each displaced stack returns to
            // its home hotbar slot.
            if (!swap || target == null) {
                if (stagedWeaponHomeSlots.isNotEmpty() &&
                    ++deepSwapIdleTicks >= DEEP_SWAP_IDLE_RESTORE_TICKS
                ) {
                    restoreStagedWeapons()
                    deepSwapIdleTicks = 0
                }
            } else {
                deepSwapIdleTicks = 0
            }
        }

        listenUnsafe<ConnectionEvent.Disconnect> {
            // The server resends the inventory on reconnect: drop all
            // staging state, as PacketMine does for its sessions.
            PlayerDeepSwap.resetAll()
            stagedWeaponHomeSlots.clear()
            deepSwapIdleTicks = 0
        }

        onDisable {
            restoreStagedWeapons()
            deepSwapIdleTicks = 0
        }

        listen<TickEvent.Pre> {
            if (disableWhileGliding && player.isGliding) return@listen

            // Pause gates run before rotation, weapon swapping, and
            // attacking, so a paused tick emits none of them. There is
            // deliberately no screen-open check here: with a chest,
            // shulker, or inventory screen open the aura keeps
            // fighting, its attack packets leave while the screen
            // stays open, and nothing force-closes it. The cursor
            // gate (see currentPauseReason) is the one deviation.
            if (currentPauseReason() != null) return@listen

            target?.let { entity ->
                val rotated = rotationMode == RotationMode.None ||
                        withSafeAutomated {
                            if (rotationMode == RotationMode.Minimal && !attackReady(1)) return@withSafeAutomated false
                            val rotation = lookAtEntity(entity)?.rotation ?: return@listen
                            rotationRequest { rotation(rotation) }.submit().done &&
                                (entity.boundingBox.contains(player.eyePos) ||
                                    RotationManager.serverRotation.castBox(entity.boundingBox, buildConfig.entityReach) != null)
                        }

                if (swap && !withSafeAutomated { handleWeaponSwap() }) return@listen

                if (!rotated || !attackReady(0)) return@listen

                cooldownFromSwap = false

                // Attack
                connection.sendPacket(PlayerInteractEntityC2SPacket.attack(target, player.isSneaking))
                if (interaction.gameMode != GameMode.SPECTATOR) {
                    player.attack(target)
                    player.resetTicksSince()
                }
                if (interactConfig.swing) player.swingHand(Hand.MAIN_HAND)

                lastAttackTime = System.currentTimeMillis()
                hitDelay = (hitDelay1..hitDelay2).random() * 50
            }
        }
    }
}
