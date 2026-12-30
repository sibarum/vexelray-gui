package dev.vexelray.gui.iconplugin;

import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which icons an application has, by its drawings' names; and whether an executable has the one it should. */
class MarksTest {

    @TempDir
    Path dir;

    @Test
    void everyIconIsFoundByItsDrawingsName() throws Exception {
        touch("pix.svg", "pix-light.svg", "pix-window.svg", "pix-window-light.svg", "pix-background.svg",
                "pix-background-16.svg", "pix-background-24.svg", "pix-background-light-16.svg", "pix-file.svg",
                "file-video.svg", "file-video-16.svg", "wordmark.svg", "terminal.svg", "pix.rc");
        List<PairArt> marks = MarksMojo.find(dir, "pix", List.of("terminal"));
        assertEquals(List.of("pix.ico", "pix-window.ico", "pix-background.ico", "file-video.ico", "terminal.ico"),
                marks.stream().map(m -> m.icon).toList());
        assertTrue(marks.get(0).pair && marks.get(0).drawing, "the mark is drawn and condensed as well");
        assertFalse(marks.get(2).pair || marks.get(2).drawing, "the others are only icons");
        assertEquals(List.of("16=" + dir.resolve("pix-background-16.svg"), "24=" + dir.resolve("pix-background-24.svg")),
                marks.get(2).smalls);
        assertEquals(List.of("16=" + dir.resolve("file-video-16.svg")), marks.get(3).smalls);
        assertEquals(List.of(), marks.get(0).smalls);
    }

    @Test
    void anIconLeftBesideItsDrawingIsRefused() throws IOException {
        touch("pix.svg", "pix.ico", "pix-background.ico", "unrelated.ico");
        String said = assertThrows(MojoFailureException.class, () -> MarksMojo.find(dir, "pix", List.of())).getMessage();
        assertTrue(said.startsWith("delete pix-background.ico, pix.ico from"), said);
    }

    @Test
    void aMissingDrawingIsNamed() throws IOException {
        touch("other.svg");
        String said = assertThrows(MojoFailureException.class, () -> MarksMojo.find(dir, "pix", List.of())).getMessage();
        assertTrue(said.startsWith("no pix.svg in "), said);
    }

    @Test
    void anExecutableIsHeldToItsIcon() throws Exception {
        byte[][] mark = {{1, 2, 3}, {4, 5, 6, 7}}, other = {{1, 2, 3}, {4, 5, 6, 8}};
        Path ico = write("pix.ico", ico(mark));
        assertDoesNotThrow(() -> CheckExeMojo.check(write("right.exe", exe(1, mark, 2, other)), ico));

        assertRefused("another picture at [256] px", write("wrong.exe", exe(1, other)), ico);
        // The right icon is in it, and it is not the one Windows shows.
        assertRefused("another picture", write("second.exe", exe(1, other, 2, mark)), ico);
        assertRefused("the sizes [16], not [16, 256]", write("small.exe", exe(1, new byte[][]{{1, 2, 3}})), ico);
        assertRefused("no icon at all", write("bare.exe", exe()), ico);
        assertRefused("there is no ", dir.resolve("none.exe"), ico);
        assertThrows(IOException.class, () -> CheckExeMojo.check(write("not.exe", new byte[80]), ico));
    }

    private static void assertRefused(String why, Path exe, Path ico) {
        String said = assertThrows(MojoFailureException.class, () -> CheckExeMojo.check(exe, ico)).getMessage();
        assertTrue(said.contains(why), said);
    }

    private void touch(String... names) throws IOException {
        for (String n : names) {
            Files.writeString(dir.resolve(n), "");
        }
    }

    private Path write(String name, byte[] bytes) throws IOException {
        return Files.write(dir.resolve(name), bytes);
    }

    /** An .ico of the images, the first 16 px and the second 256. */
    private static byte[] ico(byte[][] images) {
        ByteBuffer b = little(512);
        b.putInt(0x00010000).putShort((short) images.length);
        int at = 6 + 16 * images.length;
        for (int i = 0; i < images.length; i++) {
            b.put(i == 0 ? (byte) 16 : 0).put(new byte[7]).putInt(images[i].length).putInt(at);
            at += images[i].length;
        }
        for (byte[] image : images) {
            b.put(image);
        }
        return b.array();
    }

    /** The least of an executable: headers and one section holding the icons, given as number then images. */
    private static byte[] exe(Object... icons) {
        int address = 0x3000, raw = 0x400;
        ByteBuffer b = little(0x1400);
        b.putShort(0, (short) 0x5A4D).putInt(0x3C, 0x80).putInt(0x80, 0x4550);
        b.putShort(0x86, (short) 1).putShort(0x94, (short) 240).putShort(0x98, (short) 0x20B);
        if (icons.length == 0) {
            return b.array();
        }
        b.putInt(0x98 + 128, address);
        int section = 0x98 + 240;
        b.putInt(section + 8, 0x1000).putInt(section + 12, address).putInt(section + 16, 0x1000).putInt(section + 20, raw);
        ByteBuffer r = b.slice(raw, 0x1000).order(ByteOrder.LITTLE_ENDIAN);
        int groups = icons.length / 2, images = 0;
        for (int g = 0; g < groups; g++) {
            images += ((byte[][]) icons[2 * g + 1]).length;
        }
        int subdir = 0x80000000, iconDir = 0x100, groupDir = 0x200, leaves = 0x300, bytes = 0x500;
        r.putShort(14, (short) 2).putInt(16, 3).putInt(20, subdir | iconDir).putInt(24, 14).putInt(28, subdir | groupDir);
        r.putShort(iconDir + 14, (short) images).putShort(groupDir + 14, (short) groups);
        int image = 0;
        for (int g = 0; g < groups; g++) {
            byte[][] of = (byte[][]) icons[2 * g + 1];
            ByteBuffer group = little(6 + 14 * of.length).putShort(2, (short) 1).putShort(4, (short) of.length);
            for (int i = 0; i < of.length; i++) {
                group.put(6 + 14 * i, i == 0 ? (byte) 16 : 0).putShort(6 + 14 * i + 12, (short) (image + 1));
                r.putInt(iconDir + 16 + 8 * image, image + 1).putInt(iconDir + 20 + 8 * image, leaves);
                r.putInt(leaves, address + bytes).putInt(leaves + 4, of[i].length).put(bytes, of[i]);
                leaves += 16;
                bytes += of[i].length;
                image++;
            }
            r.putInt(groupDir + 16 + 8 * g, (Integer) icons[2 * g]).putInt(groupDir + 20 + 8 * g, leaves);
            r.putInt(leaves, address + bytes).putInt(leaves + 4, group.capacity()).put(bytes, group.array());
            leaves += 16;
            bytes += group.capacity();
        }
        return b.array();
    }

    private static ByteBuffer little(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }
}
