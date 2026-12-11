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

import com.lambda.module.modules.render.StorageEspCore
import com.lambda.module.modules.render.StorageKind
import net.minecraft.block.entity.BarrelBlockEntity
import net.minecraft.block.entity.BeaconBlockEntity
import net.minecraft.block.entity.BrewingStandBlockEntity
import net.minecraft.block.entity.ChestBlockEntity
import net.minecraft.block.entity.ChiseledBookshelfBlockEntity
import net.minecraft.block.entity.CrafterBlockEntity
import net.minecraft.block.entity.DecoratedPotBlockEntity
import net.minecraft.block.entity.DispenserBlockEntity
import net.minecraft.block.entity.DropperBlockEntity
import net.minecraft.block.entity.EnderChestBlockEntity
import net.minecraft.block.entity.FurnaceBlockEntity
import net.minecraft.block.entity.HopperBlockEntity
import net.minecraft.block.entity.ShulkerBoxBlockEntity
import net.minecraft.block.entity.SignBlockEntity
import net.minecraft.block.entity.TrappedChestBlockEntity
import java.awt.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StorageEspCoreTest {

	// Fade factors are the squared-distance ratios from the reference
	// behavior: inside the fade range the factor grows with distance,
	// beyond it the highlight is fully opaque.

	@Test
	fun `fade alpha is the squared distance ratio inside the fade distance`() {
		assertEquals(0.0, StorageEspCore.fadeAlpha(0.0, 6.0))
		assertEquals(0.25, StorageEspCore.fadeAlpha(9.0, 6.0))
		assertEquals(1.0, StorageEspCore.fadeAlpha(36.0, 6.0))
	}

	@Test
	fun `fade alpha is full opacity beyond the fade distance`() {
		assertEquals(1.0, StorageEspCore.fadeAlpha(100.0, 6.0))
		assertEquals(1.0, StorageEspCore.fadeAlpha(10_000.0, 6.0))
	}

	@Test
	fun `non-positive fade distance disables fading`() {
		assertEquals(1.0, StorageEspCore.fadeAlpha(0.0, 0.0))
		assertEquals(1.0, StorageEspCore.fadeAlpha(4.0, 0.0))
		assertEquals(1.0, StorageEspCore.fadeAlpha(4.0, -2.0))
	}

	@Test
	fun `highlights at or below the minimum fade alpha are skipped`() {
		assertFalse(StorageEspCore.isVisible(0.0))
		assertFalse(StorageEspCore.isVisible(0.05))
		assertTrue(StorageEspCore.isVisible(0.075))
		assertTrue(StorageEspCore.isVisible(1.0))
	}

	// Opened-state handling: hiding wins over recoloring, and a transparent
	// opened color leaves the per-type color in place.

	private val chestColor = Color(255, 160, 0)
	private val openedColor = Color(203, 90, 203, 255)
	private val transparentOpened = Color(203, 90, 203, 0)

	@Test
	fun `opened containers are hidden when hide opened is on`() {
		assertNull(StorageEspCore.resolveColor(true, true, openedColor, chestColor))
		assertNull(StorageEspCore.resolveColor(true, true, transparentOpened, chestColor))
	}

	@Test
	fun `opened containers use the opened color when it is not transparent`() {
		assertSame(openedColor, StorageEspCore.resolveColor(true, false, openedColor, chestColor))
	}

	@Test
	fun `opened containers keep their type color when the opened color is transparent`() {
		assertSame(chestColor, StorageEspCore.resolveColor(true, false, transparentOpened, chestColor))
	}

	// Classification: each storage block entity maps to its own kind.
	// Trapped chests extend the plain chest class, so they must not be
	// reported as plain chests; droppers and furnaces fall into the
	// reference "other" bucket through their superclasses.

	@Test
	fun `storage block entities classify into their kinds`() {
		assertEquals(StorageKind.CHEST, StorageEspCore.storageKind(ChestBlockEntity::class.java))
		assertEquals(StorageKind.TRAPPED_CHEST, StorageEspCore.storageKind(TrappedChestBlockEntity::class.java))
		assertEquals(StorageKind.BARREL, StorageEspCore.storageKind(BarrelBlockEntity::class.java))
		assertEquals(StorageKind.SHULKER, StorageEspCore.storageKind(ShulkerBoxBlockEntity::class.java))
		assertEquals(StorageKind.ENDER_CHEST, StorageEspCore.storageKind(EnderChestBlockEntity::class.java))
	}

	@Test
	fun `other storage block entities classify as other`() {
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(FurnaceBlockEntity::class.java))
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(DispenserBlockEntity::class.java))
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(DropperBlockEntity::class.java))
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(HopperBlockEntity::class.java))
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(BrewingStandBlockEntity::class.java))
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(ChiseledBookshelfBlockEntity::class.java))
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(CrafterBlockEntity::class.java))
		assertEquals(StorageKind.OTHER, StorageEspCore.storageKind(DecoratedPotBlockEntity::class.java))
	}

	@Test
	fun `non-storage block entities do not classify`() {
		assertNull(StorageEspCore.storageKind(SignBlockEntity::class.java))
		assertNull(StorageEspCore.storageKind(BeaconBlockEntity::class.java))
	}

	@Test
	fun `unopened containers always use their type color`() {
		assertSame(chestColor, StorageEspCore.resolveColor(false, false, openedColor, chestColor))
		assertSame(chestColor, StorageEspCore.resolveColor(false, true, openedColor, chestColor))
	}
}
