/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/**
 * A key assignment button that works like the game Controls screen: click it (it shows "> key <"), then press the
 * key or a mouse button to assign it. Delete or Escape clears the binding. Clicking anywhere else cancels. The
 * binding is the game own KeyMapping, so it is also listed in Controls and saved in options.txt.
 */
final class KeyBindButton extends Button {
    private final KeyMapping binding;
    private final Component label;
    private boolean listening;

    KeyBindButton(KeyMapping binding, int width, Component label) {
        super(0, 0, width, 20, Component.empty(), button -> { }, DEFAULT_NARRATION);
        this.binding = binding;
        this.label = label;
        refresh();
    }

    private void refresh() {
        Component key = binding.getTranslatedKeyMessage();
        Component shown = listening
                ? Component.literal("> ").append(key.copy().withStyle(ChatFormatting.YELLOW))
                        .append(Component.literal(" <")).withStyle(ChatFormatting.YELLOW)
                : key;
        setMessage(label.copy().append(Component.literal(": ")).append(shown));
    }

    /** Clears the key (the Unbind button next to this one). */
    void unbind() {
        assign(InputConstants.UNKNOWN);
    }

    private void assign(InputConstants.Key key) {
        binding.setKey(key);
        KeyMapping.resetMapping();
        try {
            Minecraft.getInstance().options.save();
        } catch (Throwable t) {
            // the binding still works this session
        }
        listening = false;
        refresh();
    }

    @Override
    public void onPress() {
        listening = true;
        refresh();
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (listening && isHoveredOrFocused()) {
            // a second click on the button itself assigns that mouse button, as in Controls
            assign(InputConstants.Type.MOUSE.getOrCreate(button));
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (listening) {
            if (keyCode == 256 || keyCode == 261) {
                assign(InputConstants.UNKNOWN);
            } else {
                assign(InputConstants.getKey(keyCode, scanCode));
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (!focused && listening) {
            listening = false;
            refresh();
        }
    }
}
