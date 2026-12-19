package dev.ryan.autobuilder.mixin;

import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractSignEditScreen.class)
public interface SignEditScreenAccessor {
    @Accessor("blockEntity") SignBlockEntity autobuilder$getBlockEntity();
    @Accessor("messages") String[] autobuilder$getMessages();
    @Accessor("front") boolean autobuilder$isFront();
}
