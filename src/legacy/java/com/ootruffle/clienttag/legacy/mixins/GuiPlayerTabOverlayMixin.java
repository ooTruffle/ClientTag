package com.ootruffle.clienttag.legacy.mixins;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.ootruffle.clienttag.legacy.render.TabIconRenderer;
import net.minecraft.client.gui.GuiPlayerTabOverlay;
import net.minecraft.client.network.NetworkPlayerInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * In renderPlayerlist, getPlayerName is called once while measuring the column width and
 * once per row while drawing; both get the icon glyphs, so the width fits what's drawn.
 */
@Mixin(GuiPlayerTabOverlay.class)
public abstract class GuiPlayerTabOverlayMixin {

    @WrapOperation(
            method = "renderPlayerlist",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiPlayerTabOverlay;getPlayerName(Lnet/minecraft/client/network/NetworkPlayerInfo;)Ljava/lang/String;")
    )
    private String clienttag$addIcons(GuiPlayerTabOverlay instance, NetworkPlayerInfo info, Operation<String> original) {
        return TabIconRenderer.withIcons(info, original.call(instance, info));
    }

}
