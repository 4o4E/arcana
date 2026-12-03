package dev.mcharry.arcana.preview.capture;

import static org.lwjgl.sdl.SDLHints.*;
import static org.lwjgl.sdl.SDLVideo.*;

/** Preview-only SDL rules, shared by the backend and the game-window checks. */
public final class PreviewWindowSafety {
    private static final long REQUIRED = SDL_WINDOW_HIDDEN | SDL_WINDOW_NOT_FOCUSABLE;
    private static final long FORBIDDEN = SDL_WINDOW_INPUT_FOCUS | SDL_WINDOW_MOUSE_FOCUS
            | SDL_WINDOW_FULLSCREEN | SDL_WINDOW_MAXIMIZED | SDL_WINDOW_MINIMIZED
            | SDL_WINDOW_ALWAYS_ON_TOP | SDL_WINDOW_MODAL | SDL_WINDOW_MOUSE_GRABBED | SDL_WINDOW_KEYBOARD_GRABBED;

    private PreviewWindowSafety() {}

    public static long createHiddenGlWindow(CharSequence title, int width, int height, long flags) {
        // Apply the hints before the native create: even an implicit Win32 show/raise must not activate.
        if (!SDL_SetHintWithPriority(SDL_HINT_WINDOW_ACTIVATE_WHEN_SHOWN, "0", SDL_HINT_OVERRIDE)
                || !SDL_SetHintWithPriority(SDL_HINT_WINDOW_ACTIVATE_WHEN_RAISED, "0", SDL_HINT_OVERRIDE)) {
            throw new IllegalStateException("Could not disable SDL window activation for Arcana preview");
        }
        long handle = SDL_CreateWindow(title, width, height, (flags & ~FORBIDDEN) | REQUIRED);
        if (handle != 0) {
            try {
                requireHidden(handle);
            } catch (IllegalStateException failure) {
                SDL_DestroyWindow(handle);
                throw failure;
            }
        }
        return handle;
    }

    public static void requireHidden(long handle) {
        long flags = SDL_GetWindowFlags(handle);
        if ((flags & REQUIRED) != REQUIRED || (flags & FORBIDDEN) != 0) {
            throw new IllegalStateException("Arcana preview SDL window is not hidden and non-focusable (flags 0x"
                    + Long.toHexString(flags) + ")");
        }
    }
}
