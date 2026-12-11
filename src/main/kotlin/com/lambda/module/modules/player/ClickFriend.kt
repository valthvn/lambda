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

package com.lambda.module.modules.player

import com.lambda.config.settings.complex.Bind
import com.lambda.config.settings.complex.bindSetting
import com.lambda.context.SafeContext
import com.lambda.interaction.handler.handlers.FriendHandler
import com.lambda.interaction.handler.handlers.FriendHandler.addEnemy
import com.lambda.interaction.handler.handlers.FriendHandler.befriend
import com.lambda.interaction.handler.handlers.FriendHandler.isEnemy
import com.lambda.interaction.handler.handlers.FriendHandler.isFriend
import com.lambda.interaction.handler.handlers.FriendHandler.removeEnemy
import com.lambda.interaction.handler.handlers.FriendHandler.unfriend
import com.lambda.interaction.handler.handlers.SocialClickAction
import com.lambda.interaction.handler.handlers.SocialClicks
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.InputUtils.isSatisfied
import com.lambda.util.world.raycast.RayCastUtils.entityResult
import net.minecraft.client.network.OtherClientPlayerEntity
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFW.GLFW_MOD_ALT
import org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT

@Suppress("unused")
object ClickFriend : Module(
    name = "ClickFriend",
    description = "Add or remove friends and enemies with a single click",
    tag = ModuleTag.PLAYER,
    modulePriority = 100
) {
    private val friendBind: Bind by bindSetting("Friend Bind", Bind(0, 0, GLFW.GLFW_MOUSE_BUTTON_MIDDLE), "Bind to press to befriend a player")
        .onPress { if (shouldAct(SocialClickAction.AddFriend)) if (checkSetSocial(SocialClickAction.AddFriend)) it.cancel() }

    private val unfriendBind: Bind by bindSetting("Unfriend Bind", Bind(0, GLFW_MOD_SHIFT, GLFW.GLFW_MOUSE_BUTTON_MIDDLE), "Bind to press to unfriend a player")
        .onPress { if (shouldAct(SocialClickAction.RemoveFriend)) if (checkSetSocial(SocialClickAction.RemoveFriend)) it.cancel() }

    private val enemyBind: Bind by bindSetting("Enemy Bind", Bind(0, GLFW_MOD_ALT, GLFW.GLFW_MOUSE_BUTTON_MIDDLE), "Bind to press to mark a player as enemy")
        .onPress { if (shouldAct(SocialClickAction.AddEnemy)) if (checkSetSocial(SocialClickAction.AddEnemy)) it.cancel() }

    private val removeEnemyBind: Bind by bindSetting("Remove Enemy Bind", Bind(0, GLFW_MOD_SHIFT or GLFW_MOD_ALT, GLFW.GLFW_MOUSE_BUTTON_MIDDLE), "Bind to press to remove a player from the enemy list")
        .onPress { if (shouldAct(SocialClickAction.RemoveEnemy)) if (checkSetSocial(SocialClickAction.RemoveEnemy)) it.cancel() }

    /**
     * A press can satisfy several binds at once (plain middle-click also
     * satisfies the shifted and alt ones), so only the winning bind
     * acts; see [SocialClicks.choose] for the resolution rule.
     */
    private fun shouldAct(action: SocialClickAction): Boolean {
        val satisfied = listOf(
            SocialClickAction.AddFriend to friendBind,
            SocialClickAction.RemoveFriend to unfriendBind,
            SocialClickAction.AddEnemy to enemyBind,
            SocialClickAction.RemoveEnemy to removeEnemyBind
        ).filter { (_, bind) -> bind.isSatisfied() }
            .map { (candidate, bind) -> candidate to bind.trueMods.size }

        return SocialClicks.choose(satisfied) == action
    }

    private fun SafeContext.checkSetSocial(action: SocialClickAction): Boolean {
        val target = mc.crosshairTarget?.entityResult?.entity as? OtherClientPlayerEntity
            ?: return false

        when (action) {
            SocialClickAction.AddFriend ->
                if (!target.isFriend && target.befriend()) info(FriendHandler.befriendedText(target.name))
            SocialClickAction.RemoveFriend ->
                if (target.isFriend && target.unfriend()) info(FriendHandler.unfriendedText(target.name))
            SocialClickAction.AddEnemy ->
                if (!target.isEnemy && target.addEnemy()) info(FriendHandler.enemiedText(target.name))
            SocialClickAction.RemoveEnemy ->
                if (target.isEnemy && target.removeEnemy()) info(FriendHandler.unenemiedText(target.name))
        }
        return true
    }
}
