package dev.vexelray.gui.iconplugin;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The icon Windows shows for an executable, read out of the executable: the first group in its resource directory,
 * which is what Explorer, a pinned button and a shortcut take. Read from the file's own bytes, so it says what was
 * linked rather than what Explorer's icon cache remembers.
 */
final class ExeIcon {

    /** One size of an icon: its side in pixels, and its image as the {@code .ico} or the executable holds it. */
    record Frame(int side, byte[] image) {
    }

    private static final int RT_ICON = 3, RT_GROUP_ICON = 14;
    private static final int SUBDIRECTORY = 0x80000000;

    /** The section the resources are in, from the resource directory on, and the directory's address in memory. */
    private final ByteBuffer resources;
    private final int address;

    private ExeIcon(ByteBuffer resources, int address) {
        this.resources = resources;
        this.address = address;
    }

    /** The frames of {@code exe}'s icon, in its order; empty when it has none. */
    static List<Frame> ofExe(Path exe) throws IOException {
        // Read, not mapped: a mapping holds the file open on Windows until it is collected, and the next build could
        // not replace the executable.
        try (FileChannel in = FileChannel.open(exe)) {
            ByteBuffer head = read(in, 0, 64 * 1024);
            int pe = head.getShort(0) == 0x5A4D ? head.getInt(0x3C) : -1;
            if (pe < 0 || head.getInt(pe) != 0x4550) {
                throw new IOException(exe + " is not a Windows executable");
            }
            int optional = pe + 24;
            boolean wide = head.getShort(optional) == 0x20B;
            int rva = head.getInt(optional + (wide ? 112 : 96) + 2 * 8);
            if (rva == 0) {
                return List.of();
            }
            int section = optional + Short.toUnsignedInt(head.getShort(pe + 20));
            for (int i = 0; i < Short.toUnsignedInt(head.getShort(pe + 6)); i++, section += 40) {
                int start = head.getInt(section + 12), size = head.getInt(section + 16);
                if (rva >= start && rva < start + size) {
                    long at = Integer.toUnsignedLong(head.getInt(section + 20)) + rva - start;
                    return new ExeIcon(read(in, at, size - (rva - start)), rva).icon();
                }
            }
            throw new IOException(exe + " has its resources outside its sections");
        } catch (IndexOutOfBoundsException | BufferUnderflowException e) {
            throw new IOException(exe + " cannot be read as a Windows executable", e);
        }
    }

    /** The frames of an {@code .ico}, in its order. */
    static List<Frame> ofIco(Path ico) throws IOException {
        byte[] bytes = Files.readAllBytes(ico);
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        try {
            if (b.getInt(0) != 0x00010000) {
                throw new IOException(ico + " is not an .ico");
            }
            List<Frame> frames = new ArrayList<>();
            for (int i = 0; i < Short.toUnsignedInt(b.getShort(4)); i++) {
                int at = 6 + 16 * i;
                byte[] image = new byte[b.getInt(at + 8)];
                b.get(b.getInt(at + 12), image);
                frames.add(new Frame(side(b.get(at)), image));
            }
            return frames;
        } catch (IndexOutOfBoundsException e) {
            throw new IOException(ico + " is cut short", e);
        }
    }

    /** How the executable's icon is not the one wanted, in words; {@code null} when it is. */
    static String difference(List<Frame> exe, List<Frame> ico) {
        if (exe.isEmpty()) {
            return "it has no icon at all";
        }
        List<Integer> has = exe.stream().map(Frame::side).toList();
        List<Integer> wants = ico.stream().map(Frame::side).toList();
        if (!has.equals(wants)) {
            return "its icon has the sizes " + has + ", not " + wants;
        }
        List<Integer> other = new ArrayList<>();
        for (int i = 0; i < exe.size(); i++) {
            if (!Arrays.equals(exe.get(i).image(), ico.get(i).image())) {
                other.add(exe.get(i).side());
            }
        }
        return other.isEmpty() ? null : "its icon is another picture at " + other + " px";
    }

    private List<Frame> icon() throws IOException {
        int groups = entry(0, RT_GROUP_ICON), icons = entry(0, RT_ICON);
        if (groups == 0 || icons == 0) {
            return List.of();
        }
        // Entries are sorted, names before numbers and then ascending: the first is the one the shell shows.
        ByteBuffer group = ByteBuffer.wrap(data(groups)).order(ByteOrder.LITTLE_ENDIAN);
        List<Frame> frames = new ArrayList<>();
        for (int i = 0; i < Short.toUnsignedInt(group.getShort(4)); i++) {
            int at = 6 + 14 * i;
            int image = entry(icons & ~SUBDIRECTORY, Short.toUnsignedInt(group.getShort(at + 12)));
            if (image == 0) {
                throw new IOException("the executable's icon names an image it does not hold");
            }
            frames.add(new Frame(side(group.get(at)), data(image)));
        }
        return frames;
    }

    /** What the entry numbered {@code id} in the directory at {@code dir} points to; 0 with none. */
    private int entry(int dir, int id) {
        int count = Short.toUnsignedInt(resources.getShort(dir + 12))
                + Short.toUnsignedInt(resources.getShort(dir + 14));
        for (int i = 0; i < count; i++) {
            if (resources.getInt(dir + 16 + 8 * i) == id) {
                return resources.getInt(dir + 16 + 8 * i + 4);
            }
        }
        return 0;
    }

    /** The bytes an entry leads to, by the first entry of every directory on the way. */
    private byte[] data(int entry) {
        while ((entry & SUBDIRECTORY) != 0) {
            entry = resources.getInt((entry & ~SUBDIRECTORY) + 16 + 4);
        }
        byte[] out = new byte[resources.getInt(entry + 4)];
        resources.get(resources.getInt(entry) - address, out);
        return out;
    }

    /** A side of 256 is written as 0. */
    private static int side(byte b) {
        return b == 0 ? 256 : Byte.toUnsignedInt(b);
    }

    private static ByteBuffer read(FileChannel in, long at, int size) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(size);
        while (b.hasRemaining() && in.read(b, at + b.position()) >= 0) {
            // until it is full, or the file is out
        }
        return b.flip().order(ByteOrder.LITTLE_ENDIAN);
    }
}
