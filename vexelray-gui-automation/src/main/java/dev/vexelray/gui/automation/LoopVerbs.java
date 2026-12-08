package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.app.LoopCounters;
import dev.vexelray.gui.recorder.MeterReading;
import dev.vexelray.gui.recorder.Replies;
import dev.vexelray.gui.recorder.WakeTrials;
import dev.vexelray.os.NativePlatform;
import dev.vexelray.os.ProcessCpu;
import dev.vexelray.runtime.automation.Capability;
import sibarum.probe.LogConfig;
import sibarum.probe.Logging;
import sibarum.probe.Probe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The verbs over the frame loop's own counters: {@code meter}, {@code wake} and {@code focus loop}
 * (docs/plans/meter.md §2, folded into flight-recorder.md §5). They read {@link LoopCounters}, which is always on, so
 * none of them needs the probe or a window; the CPU comes from {@link ProcessCpu}, by native thread.
 *
 * <p><b>One per connection.</b> A meter window is a snapshot this connection took, and every reading is a difference
 * against it; nothing is reset, so two connections meter at once without disturbing each other or the loop. A focus
 * override this connection set is put back to {@code os} when it disconnects ({@link #ended}), so a crashed script
 * cannot leave an application that never idles at the floor.
 */
final class LoopVerbs {

    static final String HELP = String.join("\n",
            "meter start|read|stop    a window over the frame loop: passes, draws, gaps, parks by kind, wakes, CPU",
            "meter <ms>               start, wait ms (at most 600000) on the driver's thread, stop",
            "wake [n]                 n (10, at most 100) bare wakes, each while the loop is parked: what each",
            "                         earned in the 100 ms after it, and its latency to the pass it began",
            "focus loop [on|off|os]   read, or simulate, what the loop believes about focus (the idle floor only)");

    /** The longest {@code meter <ms>}. */
    static final long MAX_METER_MS = 600_000;

    /** The most wakes one {@code wake} posts. */
    static final int MAX_WAKES = 100;

    /** How long a wake waits for the loop to park before refusing the trial. */
    static final long PARK_WAIT_MS = 1_000;

    private static final String NO_COUNTERS = "err the host handed the automation server no LoopCounters";

    private static final LoopCounters.Park[] PARKS = LoopCounters.Park.values();

    private final LoopCounters counters;
    private Snapshot open;
    private boolean overrode;

    LoopVerbs(LoopCounters counters) {
        this.counters = counters;
    }

    /** Whether {@code verb rest} is one of these. */
    static boolean owns(String verb, String rest) {
        return verb.equals("meter") || verb.equals("wake")
                || verb.equals("focus") && rest.toLowerCase(Locale.ROOT).startsWith("loop");
    }

    /** {@code focus loop} changes what the loop believes, so it needs control; the readings are diagnostics. */
    static Capability needs(String verb) {
        return verb.equals("focus") ? Capability.CONTROL : Capability.DIAGNOSTICS;
    }

    String answer(String verb, String rest) {
        if (counters == null) {
            return NO_COUNTERS;
        }
        String arg = rest.trim().toLowerCase(Locale.ROOT);
        try {
            return switch (verb) {
                case "meter" -> meter(arg);
                case "wake" -> wake(arg);
                default -> focus(arg.substring("loop".length()).trim());
            };
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err interrupted";
        }
    }

    /** The connection is gone: an override it left in force lapses. */
    void ended() {
        if (overrode && counters != null && counters.focusOverride() != LoopCounters.Focus.OS) {
            counters.focusOverride(LoopCounters.Focus.OS);
            counters.postWake();
        }
        open = null;
    }

    /** {@code size}'s field: what the loop believed at its last park, and whether that was simulated. */
    String focusField() {
        return counters == null ? "" : " focus=" + (counters.focused() ? "on" : "off") + simulated();
    }

    /** {@code hello}'s word for these: present with or without CPU. */
    String describe() {
        return " meter=" + (counters == null ? "no" : cpu().cpu == null ? "yes(cpu=-)" : "yes(cpu=cycles)");
    }

    // --- meter ------------------------------------------------------------

    private String meter(String arg) throws InterruptedException {
        switch (arg) {
            case "start" -> {
                if (open != null) {
                    return "err a meter is already open; meter read or meter stop";
                }
                open = Snapshot.take(counters, cpu().cpu);
                return "ok meter=open focus=" + (counters.focused() ? "on" : "off") + simulated()
                        + " probe=" + (Probe.ON ? "on" : "off") + " log=" + logLevel();
            }
            case "read", "stop" -> {
                if (open == null) {
                    return "err no meter is open; meter start opens one";
                }
                MeterReading m = reading(open, Snapshot.take(counters, cpu().cpu), arg.equals("read"));
                if (arg.equals("stop")) {
                    open = null;
                }
                return Replies.text(m);
            }
            default -> {
                if (arg.isEmpty() || !arg.chars().allMatch(Character::isDigit)) {
                    return "err meter takes start, read, stop or a duration in ms";
                }
                long ms = Long.parseLong(arg);
                if (ms < 1 || ms > MAX_METER_MS) {
                    return "err meter takes 1 to " + MAX_METER_MS + " ms, not " + ms;
                }
                if (open != null) {
                    return "err a meter is already open; meter read or meter stop";
                }
                Snapshot start = Snapshot.take(counters, cpu().cpu);
                Thread.sleep(ms);
                return Replies.text(reading(start, Snapshot.take(counters, cpu().cpu), false));
            }
        }
    }

    private MeterReading reading(Snapshot a, Snapshot b, boolean stillOpen) {
        long parksTotal = 0;
        Map<String, Long> parks = new LinkedHashMap<>();
        for (int i = 0; i < PARKS.length; i++) {
            long n = b.parks[i] - a.parks[i];
            parksTotal += n;
            if (n > 0) {
                parks.put(PARKS[i].name().toLowerCase(Locale.ROOT), n);
            }
        }
        long focusedParks = b.parksFocused - a.parksFocused;
        String focus = parksTotal == 0 ? (counters.focused() ? "on" : "off")
                : focusedParks == parksTotal ? "on" : focusedParks == 0 ? "off" : "mixed";
        boolean simulated = a.override != LoopCounters.Focus.OS || b.override != LoopCounters.Focus.OS;
        Cpus cpus = cpu();
        MeterReading.Cpu cpu = cpus.cpu == null ? null : cpuOf(a, b, cpus.cpu.nominalHz());
        return new MeterReading((b.nanos - a.nanos) / 1_000_000L, stillOpen, focus + (simulated ? "(simulated)" : ""),
                Probe.ON, logLevel(), b.frame - a.frame, b.drawn - a.drawn, b.presented - a.presented,
                gaps(a.presented, b.presented), b.wakes - a.wakes, b.coalesced - a.coalesced, parks, cpu,
                cpus.missing, layout(b.layout.minus(a.layout)));
    }

    private static MeterReading.Layout layout(dev.vexelray.gui.core.layout.LayoutCount d) {
        return new MeterReading.Layout(d.passes(), d.laidOut(), d.measured(), d.measureHits(), d.textHits(),
                d.shifted());
    }

    private MeterReading.Gaps gaps(long fromPresented, long toPresented) {
        List<Long> gaps = new ArrayList<>();
        boolean partial = false;
        long previous = -1;
        for (long n = Math.max(fromPresented + 1, toPresented - LoopCounters.STARTS + 1); n <= toPresented; n++) {
            long start = counters.presentedStart(n);
            if (start < 0) {
                partial = true;
                previous = -1;
                continue;
            }
            if (previous >= 0) {
                gaps.add((start - previous) / 1_000L);
            }
            previous = start;
        }
        if (toPresented - fromPresented > LoopCounters.STARTS) {
            partial = true;
        }
        if (gaps.size() < 1) {
            return null;
        }
        gaps.sort(null);
        return new MeterReading.Gaps(gaps.size(), Replies.quantile(gaps, 0.5), Replies.quantile(gaps, 0.99),
                gaps.get(gaps.size() - 1), partial);
    }

    private static MeterReading.Cpu cpuOf(Snapshot a, Snapshot b, long hz) {
        long process = b.processCycles - a.processCycles;
        List<MeterReading.ThreadSpend> spent = new ArrayList<>();
        long owned = 0;
        for (ProcessCpu.ThreadCycles t : b.threads) {
            long c = t.cycles() - a.threadCycles.getOrDefault(t.id(), 0L);
            if (c > 0) {
                spent.add(new MeterReading.ThreadSpend(t.id(), c, t.name()));
                owned += c;
            }
        }
        spent.sort((x, y) -> Long.compare(y.cycles(), x.cycles()));
        int more = Math.max(0, spent.size() - MeterReading.Cpu.THREADS);
        return new MeterReading.Cpu(process, hz, spent.subList(0, spent.size() - more), more,
                Math.max(0, process - owned));
    }

    // --- wake -------------------------------------------------------------

    private String wake(String arg) throws InterruptedException {
        int n = 10;
        if (!arg.isEmpty()) {
            if (!arg.chars().allMatch(Character::isDigit) || arg.length() > 4) {
                return "err wake takes a count, 1 to " + MAX_WAKES;
            }
            n = Integer.parseInt(arg);
        }
        if (n < 1 || n > MAX_WAKES) {
            return "err wake takes a count, 1 to " + MAX_WAKES + ", not " + n;
        }
        List<WakeTrials.Trial> trials = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (!awaitPark()) {
                return "err the loop did not park within " + PARK_WAIT_MS + "ms (trial " + (i + 1) + " of " + n
                        + "; something keeps it awake: meter shows what bounded its parks)";
            }
            long frame = counters.frame();
            long drawn = counters.drawn();
            long posted = System.nanoTime();
            counters.postWake();
            long watchEnd = posted + WakeTrials.WATCH_MS * 1_000_000L;
            long began = -1;
            while (System.nanoTime() < watchEnd) {
                if (counters.frame() != frame) {
                    began = System.nanoTime();
                    break;
                }
                Thread.onSpinWait();
            }
            long left = watchEnd - System.nanoTime();
            if (left > 0) {
                Thread.sleep(left / 1_000_000L, (int) (left % 1_000_000L));
            }
            trials.add(new WakeTrials.Trial(counters.frame() - frame, counters.drawn() - drawn,
                    began < 0 ? -1 : (began - posted) / 1_000L));
        }
        return Replies.text(new WakeTrials(trials));
    }

    /**
     * Wait until the loop is parked, then a random phase into the park: a wake lands at some point of a park, not at
     * its start, and always landing at the start would measure only that. False after {@link #PARK_WAIT_MS}.
     */
    private boolean awaitPark() throws InterruptedException {
        long deadline = System.nanoTime() + PARK_WAIT_MS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (counters.parked()) {
                long frame = counters.frame();
                Thread.sleep(ThreadLocalRandom.current().nextInt(0, 20));
                if (counters.parked() && counters.frame() == frame) {
                    return true;
                }
            } else {
                Thread.sleep(1);
            }
        }
        return false;
    }

    // --- focus loop -------------------------------------------------------

    private String focus(String arg) {
        if (!arg.isEmpty()) {
            LoopCounters.Focus f = switch (arg) {
                case "on" -> LoopCounters.Focus.ON;
                case "off" -> LoopCounters.Focus.OFF;
                case "os" -> LoopCounters.Focus.OS;
                default -> null;
            };
            if (f == null) {
                return "err focus loop takes on, off or os";
            }
            counters.focusOverride(f);
            overrode = f != LoopCounters.Focus.OS;
            // A parked loop reads focus only at its next park, and an unfocused one may be parked forever: wake it, so
            // the override is the policy from now on rather than from whenever something next happens.
            counters.postWake();
            if (f == LoopCounters.Focus.OS) {
                return "ok focus=os: the loop asks the windows again";
            }
        }
        LoopCounters.Focus f = counters.focusOverride();
        if (f == LoopCounters.Focus.OS) {
            return "ok focus=" + (counters.focused() ? "on" : "off") + " override=os";
        }
        return "ok focus=" + (f == LoopCounters.Focus.ON ? "on" : "off") + "(simulated): the loop parks as if "
                + (f == LoopCounters.Focus.ON ? "a window had" : "no window had") + " focus; the windows themselves"
                + " are unchanged";
    }

    private String simulated() {
        return counters.focusOverride() != LoopCounters.Focus.OS ? "(simulated)" : "";
    }

    private static String logLevel() {
        LogConfig c = Logging.config();
        return String.valueOf(c.fileEnabled() ? c.file() : c.console());
    }

    // --- the process's CPU -------------------------------------------------

    record Cpus(ProcessCpu cpu, String missing) {
    }

    private static volatile Cpus cpus;

    /** Looked up once: the platform's cycle counters, or why there are none. */
    static Cpus cpu() {
        Cpus c = cpus;
        if (c == null) {
            try {
                c = NativePlatform.current().processCpu().map(p -> new Cpus(p, null))
                        .orElseGet(() -> new Cpus(null, "this platform has no cycle counters yet (meter.md 4)"));
            } catch (RuntimeException | LinkageError e) {
                c = new Cpus(null, "no vexelray-os platform on the classpath");
            }
            cpus = c;
        }
        return c;
    }

    /** Every counter at one moment, and every thread's cycles. */
    private record Snapshot(long nanos, long frame, long drawn, long presented, long[] parks, long parksFocused,
                            long wakes, long coalesced, LoopCounters.Focus override, long processCycles,
                            List<ProcessCpu.ThreadCycles> threads, Map<Long, Long> threadCycles,
                            dev.vexelray.gui.core.layout.LayoutCount layout) {

        static Snapshot take(LoopCounters c, ProcessCpu cpu) {
            long[] parks = new long[PARKS.length];
            for (int i = 0; i < PARKS.length; i++) {
                parks[i] = c.parks(PARKS[i]);
            }
            List<ProcessCpu.ThreadCycles> threads = cpu == null ? List.of() : cpu.threads();
            Map<Long, Long> byId = new HashMap<>();
            threads.forEach(t -> byId.put(t.id(), t.cycles()));
            return new Snapshot(System.nanoTime(), c.frame(), c.drawn(), c.presented(), parks, c.parksFocused(),
                    c.wakes(), c.wakesCoalesced(), c.focusOverride(), cpu == null ? 0 : cpu.processCycles(), threads,
                    byId, c.layout());
        }
    }
}
