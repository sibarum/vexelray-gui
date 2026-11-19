package dev.vexelray.gui.core.app;

import dev.supirvast.vulkan.VkLoader;
import dev.supirvast.vulkan.VulkanDevice;
import dev.supirvast.vulkan.VulkanInstance;
import dev.vexelray.diag.Diagnostics;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Whether the application's one device can present to a window's surface, asked of every window as it is created
 * (todo §6.10). The device was chosen against the main window's surface alone; every platform this runs on presents
 * sibling windows of one display from the same queue family, but "every platform so far" is not a check, and a
 * swapchain made on a surface the queue cannot present to is undefined behaviour rather than an error.
 *
 * <p><b>The call belongs upstream.</b> {@code VulkanInstance} has exactly this as a private {@code surfaceSupported};
 * until supirvast makes it public this resolves {@code vkGetPhysicalDeviceSurfaceSupportKHR} itself, through
 * {@link VkLoader#instanceCommand}, which is the only Vulkan call this package makes by hand. Only the swapchain path
 * asks: a window a {@code PresenterProvider} presents (DXGI on Windows) has no Vulkan surface to ask about.
 */
final class SurfaceSupport {

    private static final FunctionDescriptor SURFACE_SUPPORT =
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS);
    private static final int VK_SUCCESS = 0;
    private static final int VK_TRUE = 1;

    private SurfaceSupport() {
    }

    /** Whether {@code device}'s queue family can present to {@code surface}. */
    static boolean presents(VulkanInstance instance, VulkanDevice device, long surface) {
        MethodHandle support = VkLoader.instanceCommand(instance.handle(),
                "vkGetPhysicalDeviceSurfaceSupportKHR", SURFACE_SUPPORT);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment supported = arena.allocate(JAVA_INT);
            int r = (int) support.invokeExact(device.physicalDevice(), device.queueFamilyIndex(), surface, supported);
            return r == VK_SUCCESS && supported.get(JAVA_INT, 0) == VK_TRUE;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("vkGetPhysicalDeviceSurfaceSupportKHR", t);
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
