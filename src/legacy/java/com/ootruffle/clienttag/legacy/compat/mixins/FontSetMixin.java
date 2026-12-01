package com.ootruffle.clienttag.legacy.compat.mixins;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Adds ClientTag's icon glyphs (assets/clienttag/font/argentum.json) to the
 * {@code minecraft:default} font Argentum builds its glyph atlas from.
 * <p>
 * The glyphs used to be in a {@code minecraft:font/default.json} of ClientTag's own, but OSL serves
 * all mods' assets from one pack that returns just the first mod's copy of a path. PolyPlus ships
 * that file too, so only one of the two was ever loaded - whichever mod came first.
 */
@Pseudo
@Mixin(targets = "dev.rdh.argentum.impl.render.gui.font.FontSet", remap = false)
public abstract class FontSetMixin {

    @Unique private static final ResourceLocation CLIENTTAG$GLYPHS = new ResourceLocation("clienttag", "font/argentum.json");

    @WrapOperation(
            method = "load",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/resources/IResourceManager;getAllResources(Lnet/minecraft/util/ResourceLocation;)Ljava/util/List;", remap = true),
            require = 0
    )
    private List<IResource> clienttag$addIconGlyphs(IResourceManager resources, ResourceLocation location, Operation<List<IResource>> original) {
        final List<IResource> stack = new ArrayList<>();
        try {
            stack.addAll(original.call(resources, location));
        } catch (Exception e) {
            // getAllResources throws when no pack has a minecraft:font/default.json (vanilla
            // 1.8.9 has none); Operation.call doesn't declare it, hence the broad catch.
            if (!(e instanceof IOException)) {
                throw e;
            }
        }
        try {
            // First in the stack is loaded last, so every other definition keeps its priority.
            stack.add(0, resources.getResource(CLIENTTAG$GLYPHS));
        } catch (IOException e) {
            // Not there (e.g. a resource pack hiding it); icons just go missing under Argentum.
        }
        return stack;
    }

}
