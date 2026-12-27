package com.skystormer.skysstructuremap.mixin.settings;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.skystormer.skysstructuremap.gui.SettingsColumn;
import com.skystormer.skysstructuremap.gui.SettingsScreen;
import me.shedaniel.clothconfig2.api.AbstractConfigEntry;
import me.shedaniel.clothconfig2.gui.entries.BooleanListEntry;
import me.shedaniel.clothconfig2.gui.entries.IntegerSliderEntry;
import me.shedaniel.clothconfig2.gui.entries.SelectionListEntry;
import me.shedaniel.clothconfig2.gui.entries.TextFieldListEntry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Cloth Config always gives a switch, slider, choice or text box and its Reset button the last 150
 * pixels of a row (148 for a box) and writes the row's name under whatever is left, so on a small
 * screen the buttons cover the names. On this mod's settings screen that column narrows to leave
 * the name room ({@link SettingsColumn}); other mods' screens keep their 150.
 * <p>
 * Sky's other mods do the same on their own screens, so what is given is passed on elsewhere.
 * Optional: a Cloth Config that lays its rows out another way only brings back the covered names.
 */
@Mixin({BooleanListEntry.class, IntegerSliderEntry.class, SelectionListEntry.class, TextFieldListEntry.class})
public abstract class ClothColumnMixin {

    /** This row's column, worked out as it starts drawing. */
    @Unique
    private int skysstructuremap$column = SettingsColumn.FULL;

    @Inject(method = "extractRenderState", at = @At("HEAD"), require = 0)
    //? if >=26.4 {
    /*private void skysstructuremap$narrowStart(GuiGraphicsExtractor graphics, int index, int y, int x, int entryWidth, int entryHeight,
                                            boolean hovered, CallbackInfo ci) {
    *///?} else {
    private void skysstructuremap$narrowStart(GuiGraphicsExtractor graphics, int index, int y, int x, int entryWidth, int entryHeight,
                                            int mouseX, int mouseY, boolean hovered, float delta, CallbackInfo ci) {
    //?}
        skysstructuremap$column = SettingsColumn.of((AbstractConfigEntry<?>) (Object) this, entryWidth);
    }

    @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "CONSTANT", args = "intValue=150"), require = 0)
    private int skysstructuremap$narrowColumn(int full) {
        return SettingsScreen.isShown() ? skysstructuremap$column : full;
    }

    // A text box's column is two narrower, so its edge lines up with a button's.
    @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "CONSTANT", args = "intValue=148"), require = 0)
    private int skysstructuremap$narrowBox(int full) {
        return SettingsScreen.isShown() ? skysstructuremap$column - 2 : full;
    }
}
