package dev.vexelray.gui.core.app;

import dev.supirvast.ffi.NativeException;
import dev.supirvast.vulkan.VulkanDevice;
import dev.supirvast.vulkan.VulkanInstance;
import dev.vexelray.diag.Diagnostics;

/**
 * Whether the application's one device can present to a window's surface, asked of every window as it is created
 * (todo §6.10). The device was chosen against the main window's surface alone; every platform this runs on presents
 * sibling windows of one display from the same queue family, but "every platform so far" is not a check, and a
 * swapchain made on a surface the queue cannot present to is undefined behaviour rather than an error.
 *
 * <p>The question is supirvast's ({@link VulkanInstance#surfaceSupported}); what this class adds is the decision. Only
 * the swapchain path asks: a window a {@code PresenterProvider} presents (DXGI on Windows) has no Vulkan surface to
 * ask about.
 */
final class SurfaceSupport {

    private SurfaceSupport() {
    }

    /**
     * Whether {@code device}'s queue family can present to {@code surface}. A query that fails (a surface already lost)
     * answers no, as an unsupported one does: either way no swapchain may be made on it, and {@link #require} says so.
     */
    static boolean presents(VulkanInstance instance, VulkanDevice device, long surface) {
        try {
            return instance.surfaceSupported(device.physicalDevice(), device.queueFamilyIndex(), surface);
        } catch (NativeException failed) {
            return false;
        }
    }

    /**
     * Refuse a window whose surface the device cannot present to: say so through {@link Diagnostics}, then throw,
     * because drawing on would be undefined behaviour. Separate from the native call so the decision can be watched
     * firing without a GPU. {@code window} names it for the reader.
     */
    static void require(boolean supported, String window) {
        if (supported) {
            return;
        }
        String what = "the window " + window;
        String why = "the device was chosen against the main window's surface, and its queue cannot present to this"
                + " one's (a second display adapter, or a remote session, can do this)";
        Diagnostics.dropped("GuiWindow/surfaceUnsupported", what, why);
        throw new IllegalStateException(what + " cannot be shown: " + why);
    }
}
