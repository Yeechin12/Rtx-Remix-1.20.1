/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads/writes non-default setting overrides as {version, settings:{id:value}}.
 *
 * <p>Save writes a temporary file beside the target, fsyncs it, and renames it
 * over the target, so a crash mid-save leaves either the old file or the new
 * one, never a truncated one. Load of a valid file aligns the whole registry
 * with it: entries present are applied (including explicit defaults, when the
 * live value differs), and settings missing from the file, or carrying an
 * invalid or out-of-range value, are restored to their defaults instead of
 * keeping whatever live value a previous load or edit left behind. A missing,
 * unreadable, or wrong-version file is ignored entirely and changes nothing.
 * Save and load are serialized on this store; two store instances pointed at
 * the same file are not.
 */
public final class RtxSettingsStore {

    private static final Logger LOGGER = LoggerFactory.getLogger(RtxSettingsStore.class);
    // A file whose version does not match is rejected, never converted: the
    // meaning of a stored value can change with the version, and a mismatched
    // file read as if it matched is a silent wrong setting. Defaults re-apply
    // on the next launch.
    private static final int VERSION = 2;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path file;
    private final Object lock = new Object();

    public RtxSettingsStore(Path file) {
        this.file = file;
    }

    public void save(RtxSettings settings) {
        synchronized (lock) {
            JsonObject root = new JsonObject();
            root.addProperty("version", VERSION);
            JsonObject values = new JsonObject();
            for (RtxSetting<?> s : settings.all()) {
                if (s.isDefault()) {
                    continue;
                }
                switch (s.kind()) {
                    case BOOL:
                        values.addProperty(s.id(), (Boolean) s.get());
                        break;
                    case INT:
                        values.addProperty(s.id(), (Integer) s.get());
                        break;
                    case FLOAT: {
                        double v = (Double) s.get();
                        if (Double.isNaN(v) || Double.isInfinite(v)) {
                            // Gson rejects non-finite doubles; skip this one setting
                            // instead of failing the whole save.
                            LOGGER.warn("Not saving RTX setting '{}': non-finite value {}", s.id(), v);
                            break;
                        }
                        values.addProperty(s.id(), v);
                        break;
                    }
                }
            }
            root.add("settings", values);
            Path temp = null;
            try {
                if (values.size() == 0) {
                    Files.deleteIfExists(file);
                    return;
                }
                Path parent = file.toAbsolutePath().getParent();
                Files.createDirectories(parent);
                // Serialize fully before touching the filesystem.
                byte[] json = GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
                temp = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
                try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    channel.write(ByteBuffer.wrap(json));
                    channel.force(true);
                }
                try {
                    Files.move(temp, file,
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    // Some Windows filesystems reject ATOMIC_MOVE with REPLACE_EXISTING;
                    // a plain replace is still far better than truncating in place.
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
                temp = null;
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Failed to save RTX settings to {}", file, e);
            } finally {
                if (temp != null) {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException ignored) {
                        // A leftover .tmp beside the settings file is harmless.
                    }
                }
            }
        }
    }

    public void load(RtxSettings settings) {
        synchronized (lock) {
            if (!Files.exists(file)) {
                return;
            }
            JsonObject values;
            try (Reader r = new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(r).getAsJsonObject();
                int version = root.has("version") ? root.get("version").getAsInt() : 0;
                if (version != VERSION) {
                    LOGGER.warn("RTX settings file {} is version {}, expected {}; ignoring it and "
                            + "using defaults, because a file from another version cannot be read "
                            + "safely.", file, version, VERSION);
                    return;
                }
                if (!root.has("settings") || !root.get("settings").isJsonObject()) {
                    LOGGER.warn("RTX settings file {} has no settings object; ignoring it", file);
                    return;
                }
                values = root.getAsJsonObject("settings");
            } catch (Exception e) {
                LOGGER.warn("Failed to read RTX settings from {}, ignoring", file, e);
                return;
            }
            for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
                if (settings.byId(entry.getKey()) == null) {
                    LOGGER.warn("Unknown RTX setting id '{}' in config, skipping", entry.getKey());
                }
            }
            // Align every registered setting with the file, not just the ids in it.
            for (RtxSetting<?> setting : settings.all()) {
                JsonElement entry = values.get(setting.id());
                if (entry == null) {
                    resetQuietly(setting);
                } else {
                    applyEntry(setting, entry);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void applyEntry(RtxSetting<?> setting, JsonElement value) {
        try {
            switch (setting.kind()) {
                case BOOL: {
                    if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
                        throw new IllegalArgumentException("not a boolean: " + value);
                    }
                    applyIfChanged((RtxSetting<Boolean>) setting, value.getAsBoolean());
                    break;
                }
                case INT: {
                    int v = parseIntExact(setting, value);
                    if (!setting.inRange(v)) {
                        warnRange(setting, v);
                        resetQuietly(setting);
                        return;
                    }
                    applyIfChanged((RtxSetting<Integer>) setting, v);
                    break;
                }
                case FLOAT: {
                    if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
                        throw new IllegalArgumentException("not a number: " + value);
                    }
                    double v = value.getAsDouble();
                    if (Double.isNaN(v) || Double.isInfinite(v) || !setting.inRange(v)) {
                        warnRange(setting, v);
                        resetQuietly(setting);
                        return;
                    }
                    applyIfChanged((RtxSetting<Double>) setting, v);
                    break;
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to apply saved RTX setting '{}', restoring its default",
                    setting.id(), e);
            resetQuietly(setting);
        }
    }

    /** Applies the file value (explicit defaults included) unless live already equals it. */
    private <T> void applyIfChanged(RtxSetting<T> setting, T value) {
        if (!setting.valuesEqual(setting.get(), value)) {
            setting.apply(value);
        }
    }

    /**
     * Parses a JSON number as an exact int: a fractional value such as 1.5 or an
     * overflowing one such as 3000000000 is invalid, never truncated or wrapped
     * the way {@code getAsInt()} would.
     */
    private int parseIntExact(RtxSetting<?> setting, JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("not a number: " + value);
        }
        try {
            return value.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(
                    "not an exact int for setting '" + setting.id() + "': " + value, e);
        }
    }

    private void resetQuietly(RtxSetting<?> setting) {
        try {
            setting.reset();
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to restore default for RTX setting '{}'", setting.id(), e);
        }
    }

    private void warnRange(RtxSetting<?> setting, double v) {
        LOGGER.warn("Saved RTX setting '{}' value {} out of range [{}, {}], restoring default",
                setting.id(), v, setting.min(), setting.max());
    }
}
