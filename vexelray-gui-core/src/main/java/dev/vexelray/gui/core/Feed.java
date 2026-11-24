package dev.vexelray.gui.core;

import dev.vexelray.target.ImageHandle;
import dev.vexelray.vulkan.present.FeedBuffers;
import dev.vexelray.vulkan.present.FeedSlots;
import dev.vexelray.vulkan.present.ImageImport;
import dev.vexelray.vulkan.present.ImportedImage;
import dev.vexelray.vulkan.present.MipChain;
import dev.vexelray.vulkan.present.PlaneLayout;

import java.lang.foreign.MemorySegment;

import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pictures handed in from off the GUI thread: the frame contract's feed (docs/plans/frame-contract.md D). A fixed
 * ring of slots of one size, each written by a producer and handed over with a stamp, and shown by whichever node
 * names the feed ({@link Node#image(Feed)}). A still picture is a feed of one slot, written once; a video is a feed of
 * three, written for as long as it plays.
 *
 * <p><b>Pixels never cross the bus; the feed does.</b> A feed is a handle: it may be the payload of a message (a job's
 * reply carries the feed it wrote) and part of a view's state (the asked half chooses among its slots), and the
 * processor accepts it in both places as it accepts a node in a view's state. What it refers to, the slots' pixels, is
 * the one memory the producer and the GUI thread share (threading.md T7.3), and nothing else of either side is.
 *
 * <p><b>Made anywhere, drawn on any device.</b> Like {@link Pixels}, a feed holds no texture: the renderer of each
 * device that draws it keeps a texture of its own and uploads the slot it shows when that slot changes. So a job can
 * make one before there is a window, a headless capture draws it as a window does, and nothing about a feed is the
 * main thread's until it is drawn.
 *
 * <p><b>The life of a slot</b>, from the producer's side, on any thread: {@link #take} a free one (it is now the
 * caller's), write its levels into {@link #level}, and {@link #handOver} it with a stamp; or {@link #drop} it unwritten.
 * {@link #write} does the three at once for a picture already in hand. When no slot is free, {@code take} answers
 * {@code -1}: that is the backpressure, and a producer that gets it tries again later rather than waiting. A slot comes
 * free again when a newer one has been shown in its place, so a producer is never more than {@link #slots} frames
 * ahead of what is seen.
 *
 * <p><b>Which slot is shown</b> is the newest handed over, unless a part's asked half chooses another
 * ({@link Drawn#show}), which a video does by its stamps ({@link #due}). A still needs no asked half at all.
 *
 * <p><b>Its time is the producer's</b> (frame-contract.md, open question 2). A producer that plays says what the feed's
 * time is at a moment on the machine's clock, and whether it runs on from there ({@link #time}); an asked half then
 * asks which slot is due for its frame ({@link #due(Frame)}) and when the next one will be ({@link #next(Frame)}),
 * and holds no clock of its own. So a video that follows its sound re-times the feed from the sound as it goes, a
 * pause is a time that stops, and the part's state is the feed and nothing else. Stamps are on that time, and a
 * producer keeps them increasing for as long as the feed lives, round a loop and across a seek alike; a seek also says
 * which stamps are {@linkplain #stale stale}, so the frames made for where it was are never shown and their slots
 * come free.
 *
 * <p><b>Given back with {@link #close}</b>, from any thread, by whoever owns it: the producer stops being given slots,
 * a node naming it draws nothing, and each renderer lets go of its texture once no frame in flight samples it.
 *
 * <p><b>Or made on the device</b> ({@link Feeds}, docs/plans/device-feed.md A and B): the same contract, with each slot
 * a picture on the application's device and staging the producer writes ({@link #staging}) instead of heap levels.
 * The producer writes level 0 only, on its own thread and with no call into Vulkan; the frame that first shows the slot
 * copies it in and makes its mips on the GPU, so the GUI thread copies no byte. A slot given up comes free only once
 * the frames that sampled it have finished on the GPU ({@link Retirement}), so a producer is one slot nearer to what
 * is seen than with a heap feed, which frees a slot the moment it is replaced. An asked half cannot tell the two apart.
 *
 * <p><b>Or written on the device</b> ({@link Feeds#buffers}, device-feed.md A, 4d): each slot a buffer, written by a
 * producer on a queue of its own (a simulation's step), which a technique binds ({@link TechniqueView#bind}). The
 * producer takes a slot, records its writes into {@link #buffer}, has the submission that finishes them signal
 * {@link #timeline} at {@link #signal}, and hands the slot over as soon as it has submitted, never waiting for its own GPU
 * work. The slot is <i>landed</i> once the host has seen that value reached, and until then it is a frame not shown
 * yet: {@link #due}, {@link #newest} and an asked half's choice answer among landed slots only. The frame that reads a
 * slot also waits for its value inside the GPU, which then costs nothing and makes the producer's writes visible to it.
 */
public final class Feed implements ImageHandle {

    private static final int FREE = 0;
    private static final int TAKEN = 1;
    private static final int HANDED = 2;
    /** A device feed's slot replaced on screen, waiting for the frames that sampled it to finish on the GPU. */
    private static final int RETIRING = 3;

    private final int width;
    private final int height;
    private final int slots;
    private final boolean picture;
    private final int levels;

    private final AtomicIntegerArray state;
    private final AtomicLongArray stamps;
    private final AtomicLongArray generations;
    /** Each slot's levels, made the first time it is taken, by whoever takes it, and kept: a feed allocates once. */
    private final byte[][][] chains;
    /** What wakes the window that draws this feed, set by its renderer when it first draws it. */
    private final AtomicReference<Runnable> wake = new AtomicReference<>();

    /** The feed's time, as its producer last said it ({@link #time}); null until it has. */
    private final AtomicReference<Timebase> time = new AtomicReference<>();
    /** Stamps below this are stale ({@link #stale}): never chosen, and freed when not shown. */
    private volatile long floor = Long.MIN_VALUE;

    /** The slot shown, and the one an asked half last chose; the GUI thread's alone. */
    private int shown = -1;
    private int chosen = -1;
    private volatile boolean closed;

    /**
     * A device feed's slots on the device, made when it is first staged ({@link #stage}, or the first {@link #take});
     * null before that, and always for a feed in the heap.
     */
    private volatile FeedSlots device;
    /** Where a device feed's slots are made; null for a feed in the heap. */
    private final Feeds maker;
    /** What a device feed's given-up slot waits on; null for a feed in the heap. */
    private final Retirement retirement;
    /** The serial each retiring slot waits for ({@link Retirement#reached}). */
    private final AtomicLongArray retireAt;
    /** The writing of each slot last landed on the device: the GUI thread's alone. */
    private final long[] landed;

    /** A device-written feed's slots and the timeline they are handed over on; null for every other feed. */
    private final FeedBuffers buffers;
    /** The value each slot's current writing signals ({@link #signal}); zero until it is asked. */
    private final AtomicLongArray signals;
    /** The last value given out ({@link #signal}), so values rise in the order they are asked. */
    private final java.util.concurrent.atomic.AtomicLong lastSignal = new java.util.concurrent.atomic.AtomicLong();
    /** The writing of each slot whose value the host has seen reached ({@link #poll}): the slot is landed. */
    private final AtomicLongArray reached;

    /**
     * A lent feed's ({@link #stageLent}): the token each slot was handed over with, 0 for none, and where its planes
     * are: the chunk, each plane's offset into it and stride. A token stays until the producer takes it back
     * ({@link #reclaim}), and a slot holding one is not given out again before.
     */
    private final AtomicLongArray tokens;
    private final int[] lentChunk;
    private final long[][] lentOffsets;
    private final int[][] lentStrides;
    /** The producer has said its decoder is closed and nothing writes the lent chunks again ({@link #letGo}). */
    private volatile boolean letGo;

    /**
     * A lent feed's: the layout lent memory is decoded into now ({@link #stageLent}), and the layout each slot's frame
     * was handed over in. A video whose decoding moved from the GPU to the CPU, or back, hands over both.
     */
    private volatile PlaneLayout lentLayout;
    private final PlaneLayout[] slotLayout;
    /**
     * A lent feed's: the decoder's image each slot's frame is in ({@link #handOver(int, long, long, long, long)}), or
     * null for a frame in lent memory; with its value in {@link #signals}.
     */
    private final java.util.concurrent.atomic.AtomicReferenceArray<Decoded> slotImage;
    /** Images a decoder's frames are in, imported from it ({@link #importImage}), by the producer's key. */
    private final java.util.concurrent.ConcurrentHashMap<Long, Decoded> images =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** An imported image, how many slots hold a frame of it, and whether its producer is done with it. */
    private static final class Decoded {
        final ImportedImage image;
        final java.util.concurrent.atomic.AtomicInteger holders = new java.util.concurrent.atomic.AtomicInteger();
        volatile boolean forgotten;

        Decoded(ImportedImage image) {
            this.image = image;
        }
    }

    /** At {@code monoNanos} on the machine's clock the feed's time was {@code stamp}, and ran on from there or not. */
    private record Timebase(long monoNanos, long stamp, boolean running) {
    }

    private Feed(int width, int height, int slots, boolean picture) {
        this(width, height, slots, picture, null, null, null);
    }

    /** A device feed of this shape, made by {@code maker}; its slots are made when it is first staged. */
    Feed(Feeds maker, int width, int height, int slots, boolean picture, Retirement retirement) {
        this(width, height, slots, picture, retirement, maker, null);
    }

    /** A device-written feed over {@code buffers}, made by {@code maker}: each slot a buffer, no picture. */
    Feed(Feeds maker, FeedBuffers buffers, Retirement retirement) {
        this(0, 0, buffers.slots(), false, retirement, maker, buffers);
    }

    private Feed(int width, int height, int slots, boolean picture, Retirement retirement, Feeds maker,
                 FeedBuffers buffers) {
        if (buffers == null && (width <= 0 || height <= 0)) {
            throw new IllegalArgumentException("a feed has a size: " + width + " x " + height);
        }
        if (slots < 1) {
            throw new IllegalArgumentException("a feed has a slot at least: " + slots);
        }
        this.width = width;
        this.height = height;
        this.slots = slots;
        this.picture = picture;
        this.levels = picture ? MipChain.count(width, height) : 1;
        this.state = new AtomicIntegerArray(slots);
        this.stamps = new AtomicLongArray(slots);
        this.generations = new AtomicLongArray(slots);
        this.chains = new byte[slots][][];
        this.maker = maker;
        this.retirement = retirement;
        this.retireAt = new AtomicLongArray(slots);
        this.landed = new long[slots];
        this.buffers = buffers;
        this.signals = new AtomicLongArray(slots);
        this.reached = new AtomicLongArray(slots);
        this.tokens = new AtomicLongArray(slots);
        this.lentChunk = new int[slots];
        this.lentOffsets = new long[slots][4];
        this.lentStrides = new int[slots][4];
        this.slotLayout = new PlaneLayout[slots];
        this.slotImage = new java.util.concurrent.atomic.AtomicReferenceArray<>(slots);
    }

    /**
     * A feed of {@code slots} pictures of {@code width x height}. With {@code picture}, as {@code GuiApp.picture}
     * uploads: sRGB texels read in linear light, each slot a mip chain of {@link #levels} levels, so a picture drawn
     * smaller than it is reads the level nearest its size. One slot for a still; three for a picture that plays: one
     * shown, one landing, one being written.
     */
    public static Feed of(int width, int height, int slots, boolean picture) {
        return new Feed(width, height, slots, picture);
    }

    /**
     * A still: a feed of one slot holding {@code chain}, handed over now. For a producer with the picture already in
     * hand (a job that decoded a file), so the feed it answers with is the picture.
     */
    public static Feed still(int width, int height, boolean picture, byte[][] chain) {
        Feed f = new Feed(width, height, 1, picture);
        f.write(chain, 0L);
        return f;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int slots() {
        return slots;
    }

    public boolean picture() {
        return picture;
    }

    /** How many levels each slot holds: a whole mip chain for a picture, one otherwise. */
    public int levels() {
        return levels;
    }

    /** The size in bytes of level {@code level}: RGBA8, each level half the one above, at least one texel. */
    public int levelBytes(int level) {
        return MipChain.size(width, level) * MipChain.size(height, level) * 4;
    }

    // ------------------------------------------------------------------ the producer's side, any thread

    /** A free slot, now the caller's to write and hand over, or {@code -1} when none is free or the feed is closed. */
    public int take() {
        if (closed) {
            return -1;
        }
        if (maker != null) {
            if (device == null && buffers == null) {
                stage(null);   // never said: RGBA8, as a picture is staged
            }
            long passed = retirement.reached();
            for (int i = 0; i < slots; i++) {
                if (tokens.get(i) != 0L) {
                    continue;   // its token is the producer's to take back first (reclaim)
                }
                if (state.compareAndSet(i, FREE, TAKEN)) {
                    signals.set(i, 0L);
                    return i;
                }
                if (state.get(i) == RETIRING && retireAt.get(i) <= passed
                        && state.compareAndSet(i, RETIRING, TAKEN)) {
                    signals.set(i, 0L);
                    return i;
                }
            }
            return -1;
        }
        for (int i = 0; i < slots; i++) {
            if (state.compareAndSet(i, FREE, TAKEN)) {
                if (chains[i] == null) {
                    byte[][] chain = new byte[levels][];
                    for (int l = 0; l < levels; l++) {
                        chain[l] = new byte[levelBytes(l)];
                    }
                    chains[i] = chain;
                }
                return i;
            }
        }
        return -1;
    }

    /** Level {@code level} of a slot the caller {@linkplain #take took}, to write into. A feed in the heap only. */
    public byte[] level(int slot, int level) {
        if (maker != null) {
            throw new IllegalStateException("a device feed is written through staging(slot), level 0 only; " + this);
        }
        requireState(slot, TAKEN, "write into");
        return chains[slot][level];
    }

    /** Whether this feed's slots are on a device ({@link Feeds}): staged, or written there ({@link #deviceWritten}). */
    public boolean onDevice() {
        return maker != null;
    }

    /** Whether each slot is a buffer written on the device by a producer's queue ({@link Feeds#buffers}). */
    public boolean deviceWritten() {
        return buffers != null;
    }

    /** The bytes of each slot's buffer, on a device-written feed. */
    public long bytes() {
        return written().bytes();
    }

    /**
     * The buffer of a slot the caller {@linkplain #take took}, on a device-written feed: a {@code VkBuffer} for the
     * producer's own commands to write (storage, or a copy's destination), on its own queue. Shared with the queue that
     * draws, so no ownership transfer is recorded.
     */
    public long buffer(int slot) {
        written();
        requireState(slot, TAKEN, "write into");
        return buffers.buffer(slot);
    }

    /**
     * The timeline semaphore a device-written feed is handed over on: the producer's submission that finishes a slot's
     * writes signals it at {@link #signal}. The feed's, made and freed with its buffers, since a frame in flight waits
     * on it; the producer neither makes nor closes it.
     */
    public long timeline() {
        return written().timeline();
    }

    /**
     * The value the submission that finishes a taken slot's writes signals on {@link #timeline}: asked just before
     * submitting, and the same answer if asked again for the same writing. Values rise in the order they are asked, so
     * a producer submitting in the order it asks never moves the timeline backwards. Asked is owed: the feed's buffers
     * are freed only once its timeline has reached the last value asked, so a producer that stops between asking and
     * submitting holds them until the device closes.
     */
    public long signal(int slot) {
        written();
        requireState(slot, TAKEN, "be signalled");
        long v = signals.get(slot);
        if (v == 0L) {
            v = lastSignal.incrementAndGet();
            signals.set(slot, v);
        }
        return v;
    }

    private FeedBuffers written() {
        if (buffers == null) {
            throw new IllegalStateException("not written on the device: " + this);
        }
        return buffers;
    }

    /**
     * The producer's, on a device feed, once and before its first {@link #take}: how its slots are staged. A decoder's
     * {@code planes}, converted to RGB on the GPU where the slot lands ({@link PlaneLayout}), or null for RGBA8, which is
     * what a feed never told is staged as. The slots are made here, on the caller's thread: allocating on a device is
     * not a queue's business. Staged again, or after a slot was taken, is refused.
     */
    public synchronized void stage(PlaneLayout planes) {
        if (buffers != null) {
            throw new IllegalStateException("a device-written feed's slots are buffers, made with it; " + this);
        }
        if (maker == null) {
            throw new IllegalStateException("a feed in the heap is staged as RGBA8 levels; " + this);
        }
        if (device != null) {
            throw new IllegalStateException("a device feed is staged once, before its first slot is taken; " + this);
        }
        if (closed) {
            throw new IllegalStateException("closed before it was staged: " + this);
        }
        device = maker.slots(width, height, slots, picture, planes, false);
    }

    /**
     * As {@link #stage}, for a producer that decodes straight into memory the feed lends it, so no byte is copied
     * between the decoder and the GPU: a decoder's {@code planes}, in chunks of host-visible memory of the device
     * ({@link #lend}), which a slot is landed from wherever its planes are ({@link #handOver(int, long, long, int,
     * long[], int[])}). Before the first {@link #take} of a frame in lent memory, and again whenever the decoder's
     * layout changes (a video whose decoding moved from the GPU to the CPU): frames handed over before are landed as
     * they were laid out. The producer then owes the feed a {@link #letGo} once nothing writes the chunks again, and they
     * are freed after that and the close, whichever is later.
     */
    public synchronized void stageLent(PlaneLayout planes) {
        if (planes == null) {
            throw new IllegalArgumentException("lent memory is decoded into: it holds a decoder's planes");
        }
        if (buffers != null || maker == null) {
            throw new IllegalStateException("only a device feed lends memory to decode into; " + this);
        }
        if (device != null && !device.lent()) {
            throw new IllegalStateException("a device feed staged with staging of its own lends nothing; " + this);
        }
        if (closed) {
            throw new IllegalStateException("closed before it was staged: " + this);
        }
        if (device == null) {
            device = maker.slots(width, height, slots, picture, planes, true);
        } else if (!device.prepared(planes)) {
            device.prepare(planes);
        }
        lentLayout = planes;
    }

    /**
     * As {@link #stageLent}, for a producer whose decoder is on the GPU (device-feed.md, open question 5): the slots are
     * landed from the decoder's own images, imported once each ({@link #importImage}) and handed over by reference
     * ({@link #handOver(int, long, long, long, long)}), with no byte copied. Lent memory may be staged as well, before or
     * after, for frames decoded on the CPU. Before the first {@link #take}; a feed already lent needs nothing more.
     */
    public synchronized void stageImages() {
        if (buffers != null || maker == null) {
            throw new IllegalStateException("only a device feed lands a decoder's images; " + this);
        }
        if (device != null && !device.lent()) {
            throw new IllegalStateException("a device feed staged with staging of its own lands nothing else; " + this);
        }
        if (closed) {
            throw new IllegalStateException("closed before it was staged: " + this);
        }
        if (device == null) {
            device = maker.slots(width, height, slots, picture, null, true);
        }
    }

    /**
     * Whether a decoder in another process may hand this feed its images on the GPU: a device feed whose device was
     * made able to import them ({@code ImportedImage.extensions}), and not a device-written feed. False for a feed in
     * the heap, and on a device that cannot (no video decoding or no sharing by handle: llvmpipe, lavapipe).
     */
    public boolean importsImages() {
        return maker != null && buffers == null && maker.importsImages();
    }

    /**
     * The device's device and driver UUIDs, 32 bytes: what names its GPU to a decoder in another process, which decodes
     * on the very same one ({@link #importsImages}). A device feed's only.
     */
    public byte[] deviceUuids() {
        if (maker == null) {
            throw new IllegalStateException("a feed in the heap is on no device; " + this);
        }
        return maker.device().uuids();
    }

    /**
     * The producer's, on a feed staged for images ({@link #stageImages}): import a decoder's image, which the decoder's
     * frames are then handed over in by {@code key}, the producer's own name for it, once each. Every number of
     * {@code spec} came from the decoder and is checked against the device ({@link FeedSlots#importImage}); what does not
     * fit is refused with {@link IllegalArgumentException} and nothing is made. The handles in {@code spec} are the
     * feed's from now, whatever this answers. Allocated on the caller's thread.
     */
    public void importImage(long key, ImageImport spec) {
        FeedSlots d;
        try {
            d = lentSlots();
            if (images.containsKey(key)) {
                throw new IllegalArgumentException("an image is imported once: " + key + " already is; " + this);
            }
        } catch (RuntimeException e) {
            closeHandles(spec);
            throw e;
        }
        ImportedImage image = d.importImage(spec);
        images.put(key, new Decoded(image));
        maker.watch(this);
    }

    private static void closeHandles(ImageImport spec) {
        if (spec.memoryHandle() != 0L) {
            dev.vexelray.os.Handles.close(spec.memoryHandle());
        }
        if (spec.semaphoreHandle() != 0L) {
            dev.vexelray.os.Handles.close(spec.semaphoreHandle());
        }
    }

    /** Whether an image is imported under {@code key} and not forgotten. */
    public boolean imported(long key) {
        Decoded d = images.get(key);
        return d != null && !d.forgotten;
    }

    /**
     * The producer's: no frame will be handed over again in an image imported with a key below {@code below} (the
     * decoder made new ones, or a decoder that died is replaced). Each is freed once no slot holds a frame of it and no
     * frame samples it.
     */
    public void forgetImages(long below) {
        for (java.util.Map.Entry<Long, Decoded> e : images.entrySet()) {
            if (e.getKey() < below) {
                e.getValue().forgotten = true;
            }
        }
    }

    /**
     * The host's: every image forgotten ({@link #forgetImages}) that no slot holds a frame of any more, taken out of the
     * feed and added to {@code out}, to be closed once no frame in flight samples it, as a released texture is.
     */
    void sweepImages(java.util.List<AutoCloseable> out) {
        for (java.util.Iterator<Decoded> it = images.values().iterator(); it.hasNext(); ) {
            Decoded d = it.next();
            if (d.forgotten && d.holders.get() == 0) {
                it.remove();
                device.forget(d.image);
                out.add(d.image);
            }
        }
    }

    /** Whether an image is imported here: the host polls such a feed's semaphores ({@link Feeds#poll}). */
    boolean holdsImages() {
        return !images.isEmpty();
    }

    /** Whether the feed lends memory its producer decodes into ({@link #stageLent}). */
    public boolean lent() {
        FeedSlots d = device;
        return d != null && d.lent();
    }

    /**
     * The producer's, on a lent feed: a new chunk of {@code bytes} of host-visible memory of the device, mapped, to
     * decode into. Its index, or {@code -1} once {@link FeedSlots#MAX_CHUNKS} are lent. Host-cached where the device
     * has it, as a decoder reads its reference frames back. Allocated on the caller's thread.
     */
    public int lend(long bytes) {
        return lentSlots().lend(bytes);
    }

    /** Chunk {@code index} of a lent feed, as {@link #lend} made it. */
    public MemorySegment chunk(int index) {
        return lentSlots().chunk(index);
    }

    private FeedSlots lentSlots() {
        FeedSlots d = device;
        if (d == null || !d.lent()) {
            throw new IllegalStateException("lends no memory: " + this);
        }
        return d;
    }

    /**
     * Hand over a slot of a lent feed, stamped, whose frame is in lent memory: chunk {@code chunk}, plane {@code p}
     * starting {@code offsets[p]} bytes in with rows {@code strides[p]} bytes apart, as the decoder laid it out. The
     * slot is landed from there by the frame that first shows it. {@code token} (not 0) is the producer's for the
     * frame, a reference that keeps its memory from being decoded into again; the feed gives it back through
     * {@link #reclaim} once no frame can read the memory any more, and until then the slot is not given out again.
     */
    public void handOver(int slot, long stamp, long token, int chunk, long[] offsets, int[] strides) {
        FeedSlots d = lentSlots();
        if (token == 0L) {
            throw new IllegalArgumentException("a lent slot is handed over with a token, which 0 is not");
        }
        if (chunk < 0 || chunk >= d.chunks()) {
            throw new IllegalArgumentException("no chunk " + chunk + " lent; " + this);
        }
        requireState(slot, TAKEN, "hand over");
        PlaneLayout layout = lentLayout;
        if (layout == null) {
            throw new IllegalStateException("no lent memory is staged to decode into (stageLent); " + this);
        }
        checkPlanes(layout, d, chunk, offsets, strides);
        lentChunk[slot] = chunk;
        System.arraycopy(offsets, 0, lentOffsets[slot], 0, Math.min(4, offsets.length));
        System.arraycopy(strides, 0, lentStrides[slot], 0, Math.min(4, strides.length));
        slotLayout[slot] = layout;
        slotImage.set(slot, null);
        tokens.set(slot, token);
        handOver(slot, stamp);
    }

    /**
     * Hand over a slot of a feed staged for images ({@link #stageImages}), stamped, whose frame is in the decoder's image
     * imported as {@code key} ({@link #importImage}), decoded once the image's semaphore reaches {@code value}. The slot
     * is <i>landed</i>, shown and chosen like any other, once the host has seen that value reached ({@link #poll}), and
     * landed from the image where it is by the frame that first shows it, which waits for the value inside the GPU too.
     * {@code token} (not 0) is the producer's for the frame, as for a frame in lent memory: the feed gives it back through
     * {@link #reclaim} once no frame can read the image for it any more, and the decoder must not decode into the image
     * again before. Handed over at once, whether the decode is done or not: the producer never waits for its GPU.
     */
    public void handOver(int slot, long stamp, long token, long key, long value) {
        lentSlots();
        if (token == 0L) {
            throw new IllegalArgumentException("a decoder's frame is handed over with a token, which 0 is not");
        }
        if (value <= 0L) {
            throw new IllegalArgumentException("a decoder's frame is decoded at a value above 0, not " + value);
        }
        Decoded image = images.get(key);
        if (image == null || image.forgotten) {
            throw new IllegalArgumentException("no image imported as " + key + (image != null ? " any more" : "")
                    + "; " + this);
        }
        requireState(slot, TAKEN, "hand over");
        image.holders.incrementAndGet();
        slotImage.set(slot, image);
        slotLayout[slot] = image.image.planes();
        signals.set(slot, value);
        tokens.set(slot, token);
        handOver(slot, stamp);
    }

    /**
     * Where a lent frame's planes are said to be, checked against the chunk and the staged {@link PlaneLayout} before
     * anything is recorded from them: each plane's rows inside the chunk, at a stride no shorter than a row and a whole
     * number of samples, starting on a sample. A producer in another process is trusted with none of it (vexelray-codec's
     * worker; Rasterware's FN-47), since a copy recorded from a wrong offset or row length would be the GPU reading
     * outside the memory, and a lost device in this process for a fault in that one.
     */
    private void checkPlanes(PlaneLayout planes, FeedSlots d, int chunk, long[] offsets, int[] strides) {
        int n = planes.planes();
        if (offsets == null || strides == null || offsets.length < n || strides.length < n) {
            throw new IllegalArgumentException("a frame of " + planes.format() + " has " + n + " planes");
        }
        long size = d.chunk(chunk).byteSize();
        for (int p = 0; p < n; p++) {
            int sample = planes.sampleBytes(p);
            long row = planes.rowBytes(p, width);
            long rows = planes.planeHeight(p, height);
            long at = offsets[p];
            long stride = strides[p];
            if (at < 0 || at % sample != 0 || stride < row || stride % sample != 0
                    || at + stride * (rows - 1) + row > size) {
                throw new IllegalArgumentException("plane " + p + " at " + at + ", rows " + stride + " bytes apart, "
                        + "does not fit chunk " + chunk + " (" + size + " bytes) as " + rows + " rows of " + row
                        + " bytes of " + sample + "-byte samples");
            }
        }
    }

    /**
     * Whether every page a producer writes is shared memory the device imported ({@link FeedSlots#shared}): the chunks
     * a lent feed lends, or a staged feed's staging. Then a producer in another process can be given them
     * ({@link #section}, {@link #stagingSection}) and write them as one in this process would, with no copy. False
     * before the feed is staged, and for a feed in the heap.
     */
    public boolean shared() {
        FeedSlots d = device;
        return d != null && d.shared();
    }

    /**
     * Whether the feed will be {@link #shared} once staged, asked before it is: a picture feed made on a device that
     * imports host memory. What a producer in another process asks before choosing to be lent memory.
     */
    public boolean shareable() {
        return maker != null && buffers == null && maker.shares();
    }

    /** Chunk {@code index} of a {@link #shared} lent feed, as the section a producer in another process maps. */
    public dev.vexelray.os.Section section(int index) {
        return lentSlots().section(index);
    }

    /**
     * A {@link #shared} staged feed's staging, as the section a producer in another process maps: slot {@code s}'s at
     * {@code s * stagingBytes()}, written only while the producer has taken it, as {@link #staging} is.
     */
    public dev.vexelray.os.Section stagingSection() {
        FeedSlots d = device;
        if (d == null || d.lent()) {
            throw new IllegalStateException("no staging of its own to share: " + this);
        }
        return d.stagingSection();
    }

    /**
     * The producer's, on a lent feed: give each token whose slot no frame can read any more to {@code release}, and
     * take it out of the feed: a slot never landed and let go, or one replaced on screen whose frames have finished on
     * the GPU. How many were given back. Called before {@link #take}, which never gives out a slot still holding a
     * token. Allocates nothing.
     */
    public int reclaim(java.util.function.LongConsumer release) {
        if (maker == null) {
            return 0;
        }
        long passed = -1L;
        int n = 0;
        for (int i = 0; i < slots; i++) {
            long t = tokens.get(i);
            if (t == 0L) {
                continue;
            }
            int st = state.get(i);
            boolean done = st == FREE;
            if (!done && st == RETIRING) {
                if (passed < 0L) {
                    passed = retirement.reached();
                }
                done = retireAt.get(i) <= passed;
            }
            if (done && tokens.compareAndSet(i, t, 0L)) {
                // No frame reads the decoder's image for this slot any more: one holder fewer, so a forgotten image
                // can go once none holds it (sweepImages).
                Decoded image = slotImage.getAndSet(i, null);
                if (image != null) {
                    image.holders.decrementAndGet();
                }
                release.accept(t);
                n++;
            }
        }
        return n;
    }

    /**
     * The producer's, on a lent feed, once its decoder is closed and nothing will write the lent chunks again: every
     * token still in the feed is given to {@code release}, whatever reads its memory, since nothing can overwrite it
     * now, and the chunks may be freed once the feed is closed too and no frame reads them. Any thread; once.
     */
    public void letGo(java.util.function.LongConsumer release) {
        for (int i = 0; i < slots; i++) {
            long t = tokens.getAndSet(i, 0L);
            if (t != 0L) {
                release.accept(t);
            }
        }
        synchronized (this) {
            letGo = true;
            notifyAll();
        }
    }

    /** Whether a lent feed's producer has let go of its chunks ({@link #letGo}); true of every other feed. */
    public boolean letGone() {
        return letGo || !lent();
    }

    /** The host's: wait at most {@code millis} for a lent feed's producer to let go, as the device closes. */
    synchronized boolean awaitLetGo(long millis) throws InterruptedException {
        long until = System.nanoTime() + millis * 1_000_000L;
        while (!letGone()) {
            long left = until - System.nanoTime();
            if (left <= 0) {
                return false;
            }
            wait(Math.max(1L, left / 1_000_000L));
        }
        return true;
    }

    /** The renderer's: the chunk a handed-over slot of a lent feed is in. */
    public int lentChunk(int slot) {
        return lentChunk[slot];
    }

    /** The renderer's: each plane's offset into {@link #lentChunk}, for a handed-over slot of a lent feed. */
    public long[] lentOffsets(int slot) {
        return lentOffsets[slot];
    }

    /** The renderer's: each plane's stride, for a handed-over slot of a lent feed. */
    public int[] lentStrides(int slot) {
        return lentStrides[slot];
    }

    /** The renderer's: how a handed-over slot of a lent feed is laid out, in lent memory or in a decoder's image. */
    public PlaneLayout lentLayout(int slot) {
        return slotLayout[slot];
    }

    /**
     * The renderer's: the decoder's image a handed-over slot's frame is in ({@link #handOver(int, long, long, long,
     * long)}), to land it from, or null for a frame in lent memory. A frame landing from it waits on its semaphore at
     * {@link #signalled}.
     */
    public ImportedImage lentImage(int slot) {
        Decoded image = slotImage.get(slot);
        return image == null ? null : image.image;
    }

    /** How a device feed is staged: its planes, or null for RGBA8 (and for a feed in the heap, or one not staged yet). */
    public PlaneLayout planes() {
        FeedSlots d = device;
        return d == null ? null : d.planes();
    }

    /** The bytes of one slot's staging on a device feed: the planes packed, or level 0's RGBA8. */
    public long stagingBytes() {
        FeedSlots d = device;
        if (d == null) {
            throw new IllegalStateException("not staged yet: " + this);
        }
        return d.stagingBytes();
    }

    /**
     * The staging of a slot the caller {@linkplain #take took}, on a device feed: {@link #width} x {@link #height} RGBA8
     * texels, row after row with no padding, or, staged as planes, the planes packed one after another
     * ({@link PlaneLayout#planeOffset}), to write on the producer's own thread. Level 0 only: the GPU makes the rest.
     * Mapped device memory, so write it once, front to back, rather than reading it back.
     */
    public MemorySegment staging(int slot) {
        if (buffers != null) {
            throw new IllegalStateException("a device-written feed is written on the device, into buffer(slot); " + this);
        }
        if (maker == null) {
            throw new IllegalStateException("a feed in the heap is written through level(slot, level); " + this);
        }
        requireState(slot, TAKEN, "write into");
        return device.staging(slot);
    }

    /**
     * Give a written slot to the feed, stamped: from now it may be shown, and it is not the caller's any more. The stamp
     * is whatever the producer and the part that chooses agree on (a video's presentation time); a still's is zero.
     */
    public void handOver(int slot, long stamp) {
        requireState(slot, TAKEN, "hand over");
        if (buffers != null && signals.get(slot) == 0L) {
            throw new IllegalStateException("slot " + slot + " of a device-written feed is handed over once the submission "
                    + "that writes it signals timeline() at signal(slot), and signal(slot) was never asked; " + this);
        }
        stamps.set(slot, stamp);
        generations.incrementAndGet(slot);
        state.set(slot, HANDED);
        Runnable w = wake.get();
        if (w != null) {
            w.run();
        }
    }

    /** Give back a slot taken and not handed over. */
    public void drop(int slot) {
        requireState(slot, TAKEN, "drop");
        state.set(slot, FREE);
    }

    /**
     * Take a slot, copy {@code chain} into it and hand it over: {@code false}, with nothing written, when no slot is
     * free. {@code chain} has {@link #levels} levels of {@link #levelBytes} each, as {@code MipChain.of} makes them.
     */
    public boolean write(byte[][] chain, long stamp) {
        if (buffers != null) {
            throw new IllegalStateException("a device-written feed is written on the device, into buffer(slot); " + this);
        }
        if (maker != null) {
            if (device != null && device.planes() != null) {
                throw new IllegalStateException("a feed staged as planes is written through staging(slot); " + this);
            }
            // A device feed's lower levels are the GPU's: level 0 is all it takes, from a chain or alone.
            if (chain.length != levels && chain.length != 1) {
                throw new IllegalArgumentException("a device feed takes level 0, alone or with " + (levels - 1)
                        + " more; was given " + chain.length + " levels");
            }
            if (chain[0].length != levelBytes(0)) {
                throw new IllegalArgumentException("level 0 is " + levelBytes(0) + " bytes; was given " + chain[0].length);
            }
            int slot = take();
            if (slot < 0) {
                return false;
            }
            MemorySegment.copy(MemorySegment.ofArray(chain[0]), 0, device.staging(slot), 0, levelBytes(0));
            handOver(slot, stamp);
            return true;
        }
        if (chain.length != levels) {
            throw new IllegalArgumentException("a slot of this feed has " + levels + " levels; was given " + chain.length);
        }
        int slot = take();
        if (slot < 0) {
            return false;
        }
        for (int l = 0; l < levels; l++) {
            System.arraycopy(chain[l], 0, chains[slot][l], 0, levelBytes(l));
        }
        handOver(slot, stamp);
        return true;
    }

    /**
     * Say what the feed's time is: {@code stamp} at {@code monoNanos} on the machine's clock ({@code System.nanoTime()}'s,
     * as {@link Frame#monoNanos}), running on with that clock from there, or, not {@code running}, held at it. Said again
     * whenever it changes: a start, a pause, a seek, a late frame waited for, or a correction from what keeps the real
     * time (a video's sound). Until it is first said, the newest slot handed over is the one due, as for a still. Wakes
     * whoever draws the feed, so the change is drawn.
     */
    public void time(long monoNanos, long stamp, boolean running) {
        time.set(new Timebase(monoNanos, stamp, running));
        Runnable w = wake.get();
        if (w != null) {
            w.run();
        }
    }

    /**
     * Every slot stamped below {@code stamp} is stale, made for a place the producer has since left (a seek): it is
     * never chosen again, and its slot comes free at the next frame, unless it is the one still on screen, which stays
     * until a newer one is due in its place. Wakes whoever draws the feed, so the slots come free.
     */
    public void stale(long stamp) {
        floor = stamp;
        Runnable w = wake.get();
        if (w != null) {
            w.run();
        }
    }

    // ------------------------------------------------------------------ the asked half's side, the GUI thread

    /**
     * The feed's time at {@code monoNanos} on the machine's clock, as its producer said it ({@link #time});
     * {@link Long#MAX_VALUE} before it has, so the newest slot is the one due.
     */
    public long now(long monoNanos) {
        Timebase t = time.get();
        if (t == null) {
            return Long.MAX_VALUE;
        }
        return t.running() ? t.stamp() + (monoNanos - t.monoNanos()) : t.stamp();
    }

    /** Whether the feed's time runs: said so by its producer, and not since held. */
    public boolean running() {
        Timebase t = time.get();
        return t != null && t.running();
    }

    /**
     * The slot due in {@code frame}, by the feed's time at the frame's moment: what an asked half shows
     * ({@link Drawn#show}). {@code -1} when none is due yet, and then whatever is shown stays. Allocates nothing.
     */
    public int due(Frame frame) {
        return due(now(frame.monoNanos()));
    }

    /**
     * When, on the tree's clock (as {@link Frame#presentNanos}), the slot after the one due in {@code frame} comes due:
     * what an asked half answers. {@link Frame#NEVER} while the feed's time is held, or when no later slot is handed
     * over yet, in which case the hand-over itself wakes the window. Allocates nothing.
     */
    public long next(Frame frame) {
        Timebase t = time.get();
        if (t == null || !t.running()) {
            return Frame.NEVER;
        }
        long s = nextAfter(now(frame.monoNanos()));
        if (s == Frame.NEVER) {
            return Frame.NEVER;
        }
        long atMono = t.monoNanos() + (s - t.stamp());
        return frame.presentNanos() + Math.max(0L, atMono - frame.monoNanos());
    }

    /**
     * The handed-over slot whose stamp is the latest at or before {@code stamp}, or {@code -1} when every one is later or
     * none is handed over: the frame a video owes at that moment. Allocates nothing. A {@linkplain #stale stale} slot is
     * never due.
     */
    public int due(long stamp) {
        int best = -1;
        long bestStamp = Long.MIN_VALUE;
        long fl = floor;
        for (int i = 0; i < slots; i++) {
            if (state.get(i) == HANDED && landed(i)) {
                long s = stamps.get(i);
                if (s >= fl && s <= stamp && (best < 0 || s > bestStamp)) {
                    best = i;
                    bestStamp = s;
                }
            }
        }
        return best;
    }

    /** The handed-over slot with the latest stamp, or {@code -1}: what is shown when no part chooses. Never a stale one. */
    public int newest() {
        int best = -1;
        long bestStamp = Long.MIN_VALUE;
        long fl = floor;
        for (int i = 0; i < slots; i++) {
            if (state.get(i) == HANDED && landed(i)) {
                long s = stamps.get(i);
                if (s >= fl && (best < 0 || s > bestStamp)) {
                    best = i;
                    bestStamp = s;
                }
            }
        }
        return best;
    }

    /** The earliest stamp handed over after {@code stamp}, or {@link Frame#NEVER}: when a video next needs asking. */
    public long nextAfter(long stamp) {
        long next = Frame.NEVER;
        long fl = floor;
        for (int i = 0; i < slots; i++) {
            if (state.get(i) == HANDED && landed(i)) {
                long s = stamps.get(i);
                if (s >= fl && s > stamp && s < next) {
                    next = s;
                }
            }
        }
        return next;
    }

    /** The stamp a slot was handed over with. */
    public long stamp(int slot) {
        return stamps.get(slot);
    }

    /** The slot shown, or {@code -1} before any is. */
    public int shown() {
        return shown;
    }

    // ------------------------------------------------------------------ the renderer's side, the GUI thread

    /**
     * An asked half's choice, through its {@code Drawn}: {@code slot} instead of the newest, and it stays chosen until
     * the next choice, as everything a {@code Drawn} sets does. Ignored unless it names a slot handed over. Whether it
     * changes what is shown.
     */
    boolean choose(int slot) {
        if (slot < 0 || slot >= slots || state.get(slot) != HANDED || !landed(slot)) {
            return false;
        }
        chosen = slot;
        return slot != shown;
    }

    /**
     * The renderer's: settle which slot this frame shows (the asked half's choice, or the newest handed over), and free
     * every handed-over slot older than it, which nothing will show again, and every stale one but the slot on screen.
     * The slot shown, or {@code -1}. Asked again in the same frame, by a second run or a second device, it answers the
     * same.
     */
    public int select() {
        long fl = floor;
        if (fl != Long.MIN_VALUE) {
            for (int i = 0; i < slots; i++) {
                if (i != shown && state.get(i) == HANDED && stamps.get(i) < fl) {
                    giveUp(i);
                }
            }
        }
        int pick = chosen >= 0 && state.get(chosen) == HANDED && landed(chosen) && stamps.get(chosen) >= fl
                ? chosen : newest();
        if (pick >= 0 && pick != shown) {
            long at = stamps.get(pick);
            int was = shown;
            shown = pick;
            for (int i = 0; i < slots; i++) {
                // A slot not landed yet is never given up for being older: its writes may still be in flight.
                if (i != pick && state.get(i) == HANDED && (i == was || (stamps.get(i) <= at && landed(i)))) {
                    giveUp(i);
                }
            }
        }
        return shown;
    }

    /**
     * A handed-over slot nothing will show again: free at once in the heap, or on the device once it was landed, after
     * the frames that may have sampled it ({@link Retirement}). One never landed was never sampled, and is free at once.
     */
    private void giveUp(int slot) {
        if (maker != null && landed[slot] == generations.get(slot)) {
            retireAt.set(slot, retirement.ask());
            state.compareAndSet(slot, HANDED, RETIRING);
        } else {
            state.compareAndSet(slot, HANDED, FREE);
        }
    }

    /** The renderer's: a device feed's slots, to land and bind; null for a feed in the heap. */
    public FeedSlots deviceSlots() {
        return device;
    }

    /** The renderer's: a device-written feed's buffers, to bind and wait on; null for every other feed. */
    public FeedBuffers deviceBuffers() {
        return buffers;
    }

    /**
     * Whether {@code slot}'s current writing may be shown: on a feed written on the device, or a slot handed over in a
     * decoder's image, once {@link #poll} has seen its value reached; always otherwise.
     */
    private boolean landed(int slot) {
        return (buffers == null && slotImage.get(slot) == null) || reached.get(slot) == generations.get(slot);
    }

    /**
     * The host's, on the thread that records frames, once per loop iteration and before any asked half runs: read the
     * timeline of a device-written feed, or of each decoder's image a slot was handed over in, which never waits, and
     * count every handed-over slot whose value is reached as landed, from now shown and chosen like any other. Whether
     * one landed, in which case the window that draws the feed is woken. Nothing on any other feed.
     */
    public boolean poll() {
        if (closed || (buffers == null && images.isEmpty())) {
            return false;
        }
        long counter = -1L;
        boolean landedOne = false;
        for (int i = 0; i < slots; i++) {
            if (state.get(i) == HANDED) {
                long g = generations.get(i);
                if (reached.get(i) != g) {
                    Decoded image = slotImage.get(i);
                    long now;
                    if (image != null) {
                        now = image.image.counter();
                    } else if (buffers != null) {
                        if (counter < 0L) {
                            counter = buffers.counter();
                        }
                        now = counter;
                    } else {
                        continue;   // in lent memory: landed as it was handed over
                    }
                    if (now >= signals.get(i)) {
                        reached.set(i, g);
                        landedOne = true;
                    }
                }
            }
        }
        if (landedOne) {
            Runnable w = wake.get();
            if (w != null) {
                w.run();
            }
        }
        return landedOne;
    }

    /**
     * The host's: whether a slot is handed over, written on the device or in a decoder's image, whose value is not
     * reached yet, so the loop must come round again to {@link #poll} it rather than park. False once closed.
     */
    public boolean waiting() {
        if (closed || (buffers == null && images.isEmpty())) {
            return false;
        }
        for (int i = 0; i < slots; i++) {
            if (state.get(i) == HANDED && !landed(i)) {
                return true;
            }
        }
        return false;
    }

    /** The renderer's: the value a device-written slot's current writing signals, which a frame reading it waits for. */
    public long signalled(int slot) {
        return signals.get(slot);
    }

    /** The host's: the last value a producer was given ({@link #signal}); the buffers are freed once it is reached. */
    public long lastSignal() {
        return lastSignal.get();
    }

    /**
     * The renderer's, for a device feed: whether {@code slot}'s current writing still has to be landed on the device,
     * and if so, it counts as landed from now, so it is landed once however many windows draw it. The caller records the
     * landing into the frame it is recording, before anything samples it.
     */
    public boolean landNow(int slot) {
        long g = generations.get(slot);
        if (landed[slot] == g) {
            return false;
        }
        landed[slot] = g;
        return true;
    }

    /** The renderer's: how many times {@code slot} has been handed over, so a device uploads a slot once per writing. */
    public long generation(int slot) {
        return generations.get(slot);
    }

    /**
     * The renderer's: the levels of a slot handed over, to upload. Read, never written, on the GUI thread. A device
     * feed drawn on a device not its own (a headless capture of its own) is uploaded this way too: its level 0 read out
     * of staging and its mips made here, which is slow and only for that case.
     */
    public byte[][] chain(int slot) {
        if (buffers != null) {
            throw new IllegalStateException("a device-written feed holds buffers on its own device, not pictures; " + this);
        }
        requireState(slot, HANDED, "upload");
        if (device != null) {
            if (slotImage.get(slot) != null) {
                throw new IllegalStateException("slot " + slot + " is a decoder's image on the feed's own device, which "
                        + "no other device reads; " + this);
            }
            PlaneLayout planes = device.lent() ? slotLayout[slot] : device.planes();
            byte[] level0 = planes == null
                    ? device.staging(slot).toArray(java.lang.foreign.ValueLayout.JAVA_BYTE)
                    : planes.toRgba(device.lent() ? packLent(slot, planes) : device.staging(slot), width, height);
            return picture ? MipChain.of(level0, width, height) : new byte[][] {level0};
        }
        return chains[slot];
    }

    /** A lent slot's planes read out of the chunk they are in and packed, as a slot's own staging holds them. */
    private MemorySegment packLent(int slot, PlaneLayout planes) {
        MemorySegment chunk = device.chunk(lentChunk[slot]);
        MemorySegment out = MemorySegment.ofArray(new byte[(int) planes.frameBytes(width, height)]);
        for (int p = 0; p < planes.planes(); p++) {
            int row = planes.rowBytes(p, width);
            long at = planes.planeOffset(p, width, height);
            for (int r = 0; r < planes.planeHeight(p, height); r++) {
                MemorySegment.copy(chunk, lentOffsets[slot][p] + (long) r * lentStrides[slot][p], out,
                        at + (long) r * row, row);
            }
        }
        return out;
    }

    /**
     * The renderer's: what a hand-over runs to get the slot drawn, a frame's request on the window that draws it. The
     * first renderer to draw the feed sets it, and a later one (a headless capture of the same tree) leaves it.
     */
    public void wake(Runnable wake) {
        this.wake.compareAndSet(null, wake);
    }

    // ------------------------------------------------------------------ letting go

    /** Done with: no slot is given out again, a node naming it draws nothing, and each renderer lets its texture go. */
    public void close() {
        closed = true;
        Runnable w = wake.get();
        if (w != null) {
            w.run();
        }
    }

    public boolean closed() {
        return closed;
    }

    private void requireState(int slot, int wanted, String what) {
        if (slot < 0 || slot >= slots) {
            throw new IllegalArgumentException("no slot " + slot + " in a feed of " + slots);
        }
        if (state.get(slot) != wanted) {
            throw new IllegalStateException("slot " + slot + " cannot be asked to " + what + " now: it is "
                    + switch (state.get(slot)) {
                        case FREE -> "free";
                        case TAKEN -> "taken";
                        case RETIRING -> "waiting for the frames that showed it";
                        default -> "handed over";
                    });
        }
    }

    @Override
    public String toString() {
        if (buffers != null) {
            return "Feed[" + slots + (slots == 1 ? " buffer" : " buffers") + " of " + buffers.bytes()
                    + " bytes, written on the device" + (closed ? ", closed" : "") + "]";
        }
        return "Feed[" + width + "x" + height + ", " + slots + (slots == 1 ? " slot" : " slots")
                + (picture ? ", picture" : "") + (maker != null ? ", on the device" : "")
                + (closed ? ", closed" : "") + "]";
    }
}
