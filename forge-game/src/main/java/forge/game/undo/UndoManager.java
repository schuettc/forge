package forge.game.undo;

import forge.game.Game;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.event.GameEventPlayerStatsChanged;
import forge.game.event.GameEventSnapshotRestored;
import forge.game.mulligan.MulliganService;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.util.MyRandom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class UndoManager {
    private final GameMemento.Recorder recorder = new GameMemento.Recorder();
    /** Safety cap on how many steps are kept (memory); effectively unlimited for normal play. */
    private static final int MAX = 100;
    /** Tunable: false = unlimited undos; true = limited to UNDOS_PER_PHASE each phase. */
    public static final boolean LIMITED = false;
    public static final int UNDOS_PER_PHASE = 2;
    /** OFF: nothing is recorded (no cost). SINGLE_STEP: one undo, then act again. FREE: chain back until a barrier. */
    public enum Mode { OFF, SINGLE_STEP, FREE }
    public static final boolean OWN_TURN_ONLY = false;
    /**
     * A saved point: a priority prompt, or one of the kept player's mulligan decisions, with where the mulligans stood
     * in {@code mulligan} (null otherwise). {@code random} is the random stream's state there, for the kept player's
     * points only (null otherwise): the same actions after going back get the same random results.
     */
    private record Entry(GameMemento memento, int logSize, int turn, PhaseType phase, boolean turnStart,
                         MulliganService.Point mulligan, byte[] random) {}

    private final Deque<Entry> stack = new ArrayDeque<>();   // newest first
    private long randomMark = MyRandom.callCount();
    private boolean justRestored;
    /** Set by a restore to a mulligan decision: the mulligan to ask again, taken by the game's start. */
    private MulliganService.Point mulliganToAsk;
    /** Steps the player asked to go back (0: no request), restored by the game thread. */
    private volatile int requested;
    private String barrierReason;
    /** See {@link #keepFor}. */
    private Player keptPlayer;
    /**
     * While a player is kept, the other seat's own short history: Forge's usual undo for whoever else holds priority,
     * dropped whenever the kept player is prompted. Its mementos sit on the same recorder chain, after the kept
     * player's newest one, so the kept player's restores walk through them.
     */
    private final Deque<Entry> otherStack = new ArrayDeque<>();   // newest first
    private Player otherOwner;
    private long otherRandomMark;
    private boolean otherJustRestored;
    private String otherBarrierReason;
    /** The other seat captured onto the chain since the kept player's newest memento was the recorder's latest. */
    private boolean otherCapturedSinceKept;
    /** Heap of the other seat's dropped mementos that still link the kept player's history to the recorder. */
    private long bridgeBytes;
    /** The last turn whose first priority of the kept player's was recorded as a turn's start (0: none). */
    private int markedTurn;
    /** Who was last shown a priority prompt: the history the player-less queries and undo(game, n) are about. */
    private Player lastPrompted;
    private Mode mode = Mode.FREE;
    /** The player whose priority prompts the stack was recorded for. Only they may undo. */
    private Player owner;
    private int undosLeft = UNDOS_PER_PHASE;
    private long budgetPhase = -1;
    /** Set when undo is switched off: the recorder is emptied by the game thread at the next checkpoint. */
    private boolean resetRecorder;
    /** Objects captured by the last snapshot, used only to budget standalone full rollback snapshots. */
    private long lastObjects;
    /** Decaying high-water estimate for standalone AI rollback snapshots. */
    private long lastStandaloneCaptureBytes;
    /** Consecutive denied checkpoints before releasing a stale baseline as well. */
    private int lowMemorySkips;
    /**
     * Heap the undo history may pin in total: the recorder's copy of the current state plus every reverse delta, as
     * counted by the memento classes. About a seventh of the maximum heap (at most 1 GB), so a phone never fills up
     * with undo history; the oldest steps are dropped first.
     */
    private static final long MAX_RETAINED_BYTES = Math.min(1L << 30, Runtime.getRuntime().maxMemory() / 7);

    private static final long MIN_INCREMENTAL_ESTIMATE = 256L << 10;
    private static final long MIN_HEAP_RESERVE = 512L << 10;
    private static final long MAX_HEAP_RESERVE = 2L << 20;
    private static final long HEAP_RESERVE_SCALE_DIVISOR = 4096L;
    private static final int MAX_BASELINE_REUSE_SKIPS = 3;

    static long heapReserve(long maxMemory) {
        return Math.max(MIN_HEAP_RESERVE,
                Math.min(MAX_HEAP_RESERVE,
                        maxMemory / HEAP_RESERVE_SCALE_DIVISOR));
    }

    /**
     * Keep a small heap-scaled reserve and budget the next allocation from recent capture estimates.
     * Standalone AI rollback snapshots are full-graph copies, unlike the incremental human-history checkpoints.
     */
    private boolean heapAllows(boolean standalone) {
        final Runtime rt = Runtime.getRuntime();
        final long headroom = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
        final long full = Math.max(recorder.lastFullCaptureBytes(), lastStandaloneCaptureBytes);
        final long estimate;
        if (standalone) {
            estimate = full > 0 ? full : Math.max(1L << 20, lastObjects * 220L);
        } else if (recorder.liveBytes() > 0) {
            if (recorder.needsBaseline()) {
                // A soft low-memory trim detached the chain. This capture refreshes the baseline
                // without recording a reverse delta, so use its separately tracked estimate.
                final long rebase = recorder.lastRebaseCaptureBytes();
                final long fallback = full > 0 ? Math.min(1L << 20, full / 64L) : MIN_INCREMENTAL_ESTIMATE;
                estimate = Math.max(MIN_INCREMENTAL_ESTIMATE, rebase > 0 ? rebase : fallback);
            } else {
                // Seed the first delta from a fraction of a known full capture, but never treat an
                // unknown incremental cost as zero. The floor still permits small edits on phones.
                final long firstDelta = full > 0 ? Math.min(1L << 20, full / 64L) : MIN_INCREMENTAL_ESTIMATE;
                estimate = Math.max(MIN_INCREMENTAL_ESTIMATE, Math.max(firstDelta, recorder.lastCaptureBytes()));
            }
        } else {
            // After a hard reset, retain the last known full-capture cost. On a first-ever capture
            // use a conservative floor; no estimate can guarantee safety for an unknown graph.
            estimate = full > 0 ? full : Math.max(1L << 20, lastObjects * 220L);
        }
        // These counters estimate retained structures and common temporary arrays, not exact JVM
        // peak allocation. Add a margin for overlapping old/new arrays and hash-table growth.
        final long peakEstimate = estimate + Math.max(128L << 10, estimate / 2L);
        // At 512 MiB this is 1 MiB, rather than the previous 8 MiB. This leaves room for modest
        // incremental checkpoints when a phone has only a few MiB of heap headroom.
        //final long reserve = Math.max(MIN_HEAP_RESERVE,
                //Math.min(MAX_HEAP_RESERVE, rt.maxMemory() / 512L));
        final long reserve = heapReserve(rt.maxMemory());
        return headroom > peakEstimate + reserve;
    }

    /** Run with -Dforge.undo.debug=true to see on stderr why the undo history was cleared. */
    private static final boolean DEBUG = Boolean.getBoolean("forge.undo.debug");

    private void debug(String msg) {
        if (DEBUG) { System.err.println("[undo] " + msg); }
    }

    /** Game thread. Frees the undo history and the recorder's registry. */
    private synchronized void dropHistory(String why) {
        debug("history dropped (" + stack.size() + " steps): " + why);
        stack.clear();
        barrierReason = why;
        justRestored = false;
        clearOther(why);
        recorder.reset();
        lowMemorySkips = 0;
    }

    /** Drops obsolete undo deltas but keeps the latest baseline for a cheaper refresh. */
    private synchronized void discardHistoryKeepingBaseline(String why) {
        stack.clear();
        barrierReason = why;
        justRestored = false;
        clearOther(why);
        recorder.detach();
        if (recorder.liveBytes() > 0) {
            if (++lowMemorySkips >= MAX_BASELINE_REUSE_SKIPS) {
                // A repeatedly stale baseline can pin objects that have since left the game.
                // Release it eventually rather than retaining an obsolete graph indefinitely.
                recorder.reset();
                lowMemorySkips = 0;
            }
        } else {
            lowMemorySkips = 0;
        }
    }

    /** Estimated heap pinned by the history: the recorder's current state plus the delta of every step. */
    private synchronized long retainedBytes() {
        long n = recorder.liveBytes();
        for (Entry e : stack) { n += e.memento().retainedBytes(); }
        for (Entry e : otherStack) { n += e.memento().retainedBytes(); }
        if (!stack.isEmpty()) { n += bridgeBytes; }
        return n;
    }

    public synchronized Mode mode() { return mode; }

    /** Game thread; safe to call every prompt. Turning undo off drops the history. */
    public synchronized void setMode(Mode m) {
        if (m == mode) { return; }
        mode = m;
        stack.clear();
        justRestored = false;
        barrierReason = m == Mode.OFF ? "Undo is off" : null;
        clearOther(barrierReason);
        if (m == Mode.OFF) { resetRecorder = true; }   // the game thread frees the registry at its next checkpoint
    }
    /**
     * Keeps {@code p}'s history for the whole game, for a table where the other seats are also prompted as humans
     * (timewalk's board): nothing ends it, not the other players' prompts or actions, a draw, a reveal, scry, a
     * shuffle or other randomness, a new step or turn, nor the 100-step cap; only the heap limit drops its oldest
     * steps. A restore puts back the whole game, libraries in order. The other seat keeps a short history of its own,
     * which every barrier still ends. Null (the default) is Forge's usual undo. Game thread.
     */
    public synchronized void keepFor(Player p) {
        keptPlayer = p;
        clearOther(null);
        otherOwner = null;
        if (p == null) { return; }
        if (owner != null && owner != p) {
            stack.clear();
            barrierReason = "Another player had priority";
            justRestored = false;
        }
        owner = p;      // fixed, so the other players' actions are never "the owner's" ("Opponent acted" still fires)
    }
    public synchronized Player keptPlayer() { return keptPlayer; }

    /** True if the history is kept for {@code p}. */
    public synchronized boolean isKeptPlayer(Player p) { return keptPlayer != null && keptPlayer == p; }

    /**
     * Where an entry was recorded: the turn number and the phase or step of its priority prompt, whether it is the
     * kept player's first priority of one of their own turns (where going back to that turn lands), and whether it is
     * one of the kept player's mulligan decisions instead (turn 0, no phase).
     */
    public record Step(int turn, PhaseType phase, boolean turnStart, boolean mulligan) {
        public Step(int turn, PhaseType phase, boolean turnStart) { this(turn, phase, turnStart, false); }
        public Step(int turn, PhaseType phase) { this(turn, phase, false); }
    }

    /**
     * The history, newest first: element 0 is the current prompt's own checkpoint and {@code undo(game, n)} restores
     * element n. Empty when there is nothing recorded.
     */
    public synchronized List<Step> entries() {
        final Deque<Entry> s = otherIsCurrent() ? otherStack : stack;
        final List<Step> out = new ArrayList<>(s.size());
        for (Entry e : s) { out.add(new Step(e.turn(), e.phase(), e.turnStart(), e.mulligan() != null)); }
        return out;
    }

    /**
     * Game thread, when the game is over. Without a kept player that ends the history: a game that is over can't be
     * restored. With one, the kept player's history stays, so a restore to one of its points puts the game back in
     * play (the caller then runs {@link forge.game.GameAction#playOn}); the other seat's ends.
     */
    public synchronized void gameEnded() {
        clearOther("The game is over");
        if (keptPlayer != null) {
            lastPrompted = keptPlayer;   // the player-less queries and undo(game, n) are about the kept history now
            return;
        }
        stack.clear();
        barrierReason = "The game is over";
        justRestored = false;
    }

    /** At the start of a phase or step: a barrier (see {@link #barrier}). */
    public void phaseBegin(PhaseType phase) {
        barrier("Phase Begin.");
    }

    /** {@link #barrier}, unless the cards concerned belong to the kept player (they see nothing they couldn't). */
    public void barrierUnlessKept(Player cardsOwner, String why) {
        if (isKeptPlayer(cardsOwner)) {
            synchronized (this) { clearOther(why); }   // the other seat did see something new
            return;
        }
        barrier(why);
    }

    /**
     * The kept player's shuffle of their own library used {@code draws} random draws: they put the library back on
     * undo, so they are not the kind of randomness that must end the history.
     */
    public synchronized void excuseRandomDraws(long draws) { randomMark += draws; }

    /** Ends the other seat's history. Its mementos stay on the chain while the kept player's history links through them. */
    private void clearOther(String why) {
        if (!stack.isEmpty()) {
            for (Entry e : otherStack) { bridgeBytes += e.memento().retainedBytes(); }
        }
        otherStack.clear();
        otherJustRestored = false;
        otherBarrierReason = why;
    }

    /**
     * After {@code p} chose an action at their priority prompt (cast, activate, play a land). Without a kept player
     * anyone but the owner acting ends the history. With one, nothing ends: the kept player's history goes back past
     * the other seat's action, and the other seat's own history may take it back.
     */
    public void actedBy(Player p) {
        synchronized (this) {
            if (keptPlayer != null) { return; }
        }
        if (!isOwner(p)) { barrier("Opponent acted"); }
    }

    /** True if the player-less queries are about the other seat's history (it was prompted last). */
    private boolean otherIsCurrent() {
        return keptPlayer != null && lastPrompted != null && lastPrompted != keptPlayer;
    }

    /**
     * Game thread: the other seat's prompt while a player is kept. Forge's usual undo on its own history, captured
     * onto the same recorder chain (never detaching it while the kept player's history needs it), so the kept player's
     * restores walk through the other seat's steps and the other seat's restores land after the kept player's newest.
     */
    private void otherCheckpoint(Game game, Player who) {
        synchronized (this) {
            if (otherOwner != who) {
                clearOther("Another player had priority");
                otherOwner = who;
            }
            if (otherJustRestored) { otherJustRestored = false; return; }
            final long r = MyRandom.callCount();
            if (r != otherRandomMark) {
                clearOther("randomness used (" + (r - otherRandomMark) + " draws)");
                otherRandomMark = r;
            }
            final int cap = mode == Mode.SINGLE_STEP ? 2 : MAX;
            while (otherStack.size() >= cap
                    || (otherStack.size() > 1 && retainedBytes() + recorder.lastDeltaBytes() > MAX_RETAINED_BYTES)) {
                final Entry dropped = otherStack.removeLast();
                if (!stack.isEmpty()) { bridgeBytes += dropped.memento().retainedBytes(); }   // still a link
            }
            if (!otherStack.isEmpty() && !recorder.isLatest(otherStack.peek().memento())) {
                clearOther("Undo history was reset");
            }
            if (otherStack.isEmpty()) {
                if (stack.isEmpty()) {
                    recorder.detach();
                } else if (!recorder.isLatest(stack.peek().memento()) && !otherCapturedSinceKept) {
                    // out of step: the kept history no longer leads to the recorder's state, so neither can attach
                    stack.clear();
                    barrierReason = "Undo history was reset";
                    recorder.detach();
                }
            }
        }
        if (!heapAllows(false)) {
            synchronized (this) { clearOther("Low memory"); }
            return;
        }
        final Entry entry;
        try {
            final GameMemento m = recorder.capture(game);
            lastObjects = m.objectCount();
            final var ph = game.getPhaseHandler();
            entry = new Entry(m, game.getGameLog().size(), ph.getTurn(), ph.getPhase(), false, null, null);
        } catch (final OutOfMemoryError ex) {
            dropHistory("Low memory");
            return;
        } catch (final RuntimeException ex) {
            System.err.println("Undo snapshot failed, history dropped: " + ex);
            if (DEBUG) { ex.printStackTrace(); }
            dropHistory("Undo snapshot failed: " + ex);
            return;
        }
        synchronized (this) {
            otherStack.push(entry);
            if (!stack.isEmpty()) { otherCapturedSinceKept = true; }
            if (otherStack.size() >= 2) { otherBarrierReason = null; }
        }
    }
    public synchronized int depth() { return Math.max(0, (otherIsCurrent() ? otherStack : stack).size() - 1); }

    /** True if {@code p} is the player whose actions are currently recorded (or nobody is recorded yet). */
    public synchronized boolean isOwner(Player p) {
        if (keptPlayer != null) { return keptPlayer == p; }
        return owner == null || owner == p;
    }

    /** Game thread, right before {@code who} (a human, local or remote) is shown a priority prompt. */
    public void checkpoint(Game game, Player who) {
        checkpoint(game, who, null);
    }

    /**
     * Game thread, right before the kept player is asked to keep or mulligan their hand, with where the mulligans
     * stand: a saved point which {@link #undo} goes back to by having the game ask that decision again (see
     * {@link #takeMulliganToAsk}). Does nothing unless {@code who} is the kept player.
     */
    public void mulliganCheckpoint(Game game, Player who, MulliganService.Point point) {
        if (!isKeptPlayer(who)) { return; }
        checkpoint(game, who, point);
    }

    private void checkpoint(Game game, Player who, MulliganService.Point mulligan) {
        synchronized (this) {
            requested = 0;
            if (resetRecorder) { resetRecorder = false; recorder.reset(); }
            if (mode == Mode.OFF) { return; }
            lastPrompted = who;
        }
        // Another player's prompt while one player's history is kept: it gets a history of its own and the kept
        // player's stack and randomness mark stay as they are, so the kept player's next capture still attaches.
        if (keptPlayer != null && who != keptPlayer) { otherCheckpoint(game, who); return; }
        synchronized (this) {
            if (keptPlayer != null) {
                clearOther("The other player had priority");
                otherOwner = null;
            }
            if (owner != null && owner != who) {      // another human is now acting: their history is not ours to rewind
                stack.clear();
                barrierReason = "Another player had priority";
                justRestored = false;
            }
            owner = who;
            if (justRestored) { justRestored = false; return; }
            long r = MyRandom.callCount();
            if (DEBUG) {
                final String sites = MyRandom.drainTrace(6);   // also clears the tally for the next interval
                if (r != randomMark) { debug("random draws since last prompt, by site:" + sites); }
            }
            if (r != randomMark) { barrier("randomness used (" + (r - randomMark) + " draws)"); randomMark = r; }
            var ph = game.getPhaseHandler();
            long phaseKey = ph.getTurn() * 100L + (ph.getPhase() == null ? 0 : ph.getPhase().ordinal());
            if (phaseKey > budgetPhase) { budgetPhase = phaseKey; undosLeft = UNDOS_PER_PHASE; }
            // the kept player's history is for the whole game: only the heap limit below drops its oldest steps
            final int cap = mode == Mode.SINGLE_STEP ? 2 : keptPlayer != null ? Integer.MAX_VALUE : MAX;
            while (stack.size() >= cap
                    || (stack.size() > 1 && retainedBytes() + recorder.lastDeltaBytes() > MAX_RETAINED_BYTES)) {
                stack.removeLast();
            }
            // The new memento must follow the newest one on the stack. If it does not (the history was cleared, or
            // something is out of step), start a fresh chain instead of attaching a delta to a memento nobody can use.
            // (While a player is kept, the other seat's mementos may follow theirs on the chain: still attached.)
            if (!stack.isEmpty() && !recorder.isLatest(stack.peek().memento())
                    && !(keptPlayer != null && otherCapturedSinceKept)) {
                stack.clear();
                barrierReason = "Undo history was reset";
            }
            if (stack.isEmpty()) { recorder.detach(); bridgeBytes = 0; }
        }

        if (!heapAllows(false)) {
            // Discard reverse history first but preserve the current baseline. Recheck with the
            // cheaper baseline-only estimate; if it fits, refresh the baseline now so the next
            // action can already be undoable.
            discardHistoryKeepingBaseline("Low memory");
            if (!heapAllows(false)) { return; }
        }
        final Entry entry;
        try {
            final GameMemento m = recorder.capture(game);   // slow part, no lock held
            lastObjects = m.objectCount();
            final var ph = game.getPhaseHandler();
            // the kept player's first priority of one of their turns: where going back to that turn lands
            final boolean turnStart = keptPlayer == who && ph.isPlayerTurn(who) && ph.getTurn() != markedTurn;
            entry = new Entry(m, game.getGameLog().size(), ph.getTurn(), ph.getPhase(), turnStart, mulligan,
                    keptPlayer == who ? MyRandom.saveState() : null);
            lowMemorySkips = 0;
        } catch (final OutOfMemoryError ex) {
            dropHistory("Low memory");
            return;
        } catch (final RuntimeException ex) {
            // not a memory problem: report it as what it is instead of hiding it behind "Low memory"
            System.err.println("Undo snapshot failed, history dropped: " + ex);
            if (DEBUG) { ex.printStackTrace(); }
            dropHistory("Undo snapshot failed: " + ex);
            return;
        }

        synchronized (this) {
            stack.push(entry);
            if (entry.turnStart()) { markedTurn = entry.turn(); }
            otherCapturedSinceKept = false;
            if (DEBUG) {
                debug("depth=" + stack.size() + " retained=" + (retainedBytes() >> 20) + "MB of "
                        + (MAX_RETAINED_BYTES >> 20) + "MB, objects=" + lastObjects);
            }
            //System.out.println("[undo] objects=" + entry.memento().objectCount() + " delta=" + recorder.lastDeltaEntries() + " retained=" + retainedBytes());
            if (stack.size() >= 2) barrierReason = null;
        }
    }

    /**
     * A snapshot taken just before an action of a player whose actions are not on the undo stack (the AI), so that the
     * action can be taken back if it turns out to be illegal. It is not part of the human undo history.
     */
    public record Mark(GameMemento memento, int logSize) {}

    /**
     * Game thread. Takes a snapshot to roll one action back to with {@link #rollbackTo}, or null when undo is off or
     * the snapshot could not be taken (the caller then has no safety net and must not count on one). The snapshot is
     * self-contained: it shares nothing with the human history and keeps nothing alive once the mark is dropped,
     * which matters on phones. Take it only for actions that can fail, it reads the whole game.
     */
    public Mark markForRollback(final Game game) {
        if (mode() == Mode.OFF) {
            return null;
        }
        if (!heapAllows(true)) {
            dropHistory("Low memory");   // the human history is the big freeable chunk
            return null;
        }
        try {
            final GameMemento m = GameMemento.capture(game);
            lastObjects = m.objectCount();
            final long decayed = lastStandaloneCaptureBytes - lastStandaloneCaptureBytes / 8L;
            lastStandaloneCaptureBytes = Math.max(m.captureBytes(), decayed);
            return new Mark(m, game.getGameLog().size());
        } catch (final RuntimeException | OutOfMemoryError ex) {
            dropHistory("Low memory");
            System.err.println("Could not take a rollback snapshot: " + ex);
            return null;
        }
    }

    /**
     * Game thread. Puts the game back as it was at {@code mark}. Returns false when nothing was restored or the
     * restore reported problems (the game may then be only partly restored).
     */
    public boolean rollbackTo(final Game game, final Mark mark) {
        if (mark == null) {
            return false;
        }
        boolean clean;
        try {
            game.fireEvent(new GameEventSnapshotRestored(true));
            final boolean restored = mark.memento().restore();
            game.getGameLog().truncateTo(mark.logSize());
            clean = restored && mark.memento().problems.isEmpty();
            if (!clean) {
                System.err.println("Rollback problems: " + mark.memento().problems);
            }
            refreshViews(game);
            game.fireEvent(new GameEventSnapshotRestored(false));
        } catch (final RuntimeException ex) {
            System.err.println("Rollback failed: " + ex);
            return false;
        }
        synchronized (this) {
            randomMark = MyRandom.callCount();
            stack.clear();                       // whatever a human could undo to is older than this now
            barrierReason = "An action was taken back";
            clearOther(barrierReason);
        }
        return clean;
    }

    /**
     * Anything that reveals hidden info or makes the opponent act. It ends the other seat's short history, and Forge's
     * usual history; the kept player's history (see {@link #keepFor}) goes on.
     */
    public synchronized void barrier(String why) {
        if (keptPlayer != null) { clearOther(why); return; }
        if (!stack.isEmpty()) { debug("barrier '" + why + "' cleared " + stack.size() + " steps"); }
        clearOther(why);
        stack.clear();
        barrierReason = why;
    }

    public synchronized boolean canUndo(Player who) { return canUndo(who, 1); }
    public synchronized boolean canUndo() { return canUndo(1); }
    /** True if {@code who} may go {@code n} steps back. */
    public synchronized boolean canUndo(Player who, int n) {
        if (keptPlayer != null && who != keptPlayer) { return who == otherOwner && canUndo(otherStack, n); }
        return isOwner(who) && canUndo(stack, n);
    }
    private boolean canUndo(int n) { return canUndo(otherIsCurrent() ? otherStack : stack, n); }
    private boolean canUndo(Deque<Entry> s, int n) {
        return mode != Mode.OFF && n >= 1 && s.size() >= n + 1 && (!LIMITED || undosLeft >= n);
    }
    public synchronized int undosLeft() { return LIMITED ? undosLeft : 0; }   // 0 = no count shown on the button
    public synchronized String whyNot() { return whyNot(otherIsCurrent() ? lastPrompted : keptPlayer); }
    /** Why {@code who} can't undo now, or null if they can; with no kept player, the one history's reason. */
    public synchronized String whyNot(Player who) {
        final boolean other = keptPlayer != null && who != keptPlayer;
        final Deque<Entry> s = other ? otherStack : stack;
        if (mode != Mode.OFF && s.size() >= 2 && (!LIMITED || undosLeft > 0)) return null;
        if (mode == Mode.OFF) return "Undo is off";
        if (s.size() >= 2) return "No undos left this phase";
        if (other && who != otherOwner) return "Another player had priority";
        return other ? otherBarrierReason : barrierReason;
    }
    /**
     * True after a restore to a mulligan decision, until the game's start takes it: the game is back before the
     * first turn, so the priority loop must stop and the mulligan be asked again.
     */
    public synchronized boolean asksMulliganAgain() { return mulliganToAsk != null; }

    /** Game thread: the mulligan a restore went back to, to ask again (null: none), clearing it. */
    public synchronized MulliganService.Point takeMulliganToAsk() {
        final MulliganService.Point p = mulliganToAsk;
        mulliganToAsk = null;
        return p;
    }

    public void    requestUndo()  { requestUndo(1); }
    /** Any thread: asks the game thread to go {@code n} steps back at the prompt being shown. */
    public void    requestUndo(int n) { requested = n; }
    public boolean consumeRequest(){ return consumeRequestedSteps() > 0; }
    /** Game thread: the steps asked for since the prompt was shown (0: none), clearing the request. */
    public int     consumeRequestedSteps() { int r = requested; requested = 0; return r; }

    /** Game thread. Drops the current prompt's checkpoint, restores the previous one. */
    public boolean undo(Game game) { return undo(game, 1); }

    /**
     * Game thread. Drops the current prompt's checkpoint and the {@code n - 1} before it, restores the one before those.
     * While a player is kept, it is the history of whoever was prompted last: the kept player's or the other seat's.
     */
    public boolean undo(Game game, int n) {
        Entry target;
        final boolean other;
        final boolean wasOver = game.isGameOver();
        synchronized (this) {
            if (wasOver && (keptPlayer == null || otherIsCurrent())) return false;
            if (!canUndo(n)) return false;
            other = otherIsCurrent();
            final Deque<Entry> s = other ? otherStack : stack;
            for (int i = 0; i < n; i++) { s.pop(); }
            if (LIMITED) undosLeft -= n;
            target = s.peek();
            if (mode == Mode.SINGLE_STEP) {          // forget everything older than the state we are restoring
                s.clear();
                s.push(target);
            }
        }
        game.fireEvent(new GameEventSnapshotRestored(true));
        if (!target.memento().restore()) {            // refused, nothing was written: the history is unusable
            synchronized (this) {
                stack.clear();
                barrierReason = "Undo history was lost";
                justRestored = false;
                clearOther(barrierReason);
            }
            recorder.reset();
            game.fireEvent(new GameEventSnapshotRestored(false));
            return false;
        }
        game.getGameLog().truncateTo(target.logSize());   // drop log lines written after the checkpoint
        if (!target.memento().problems.isEmpty()) System.err.println("Undo problems: " + target.memento().problems);
        if (wasOver && !game.isGameOver()) { game.endTakenBack(); }
        refreshViews(game);
        game.fireEvent(new GameEventSnapshotRestored(false));
        synchronized (this) {
            if (other) {
                // the kept player's mark stays: randomness used since their prompt still counts for them
                otherRandomMark = MyRandom.callCount();
                otherJustRestored = true;
            } else {
                MyRandom.restoreState(target.random());
                randomMark = MyRandom.callCount();
                justRestored = true;
                otherCapturedSinceKept = false;   // the restored memento is the recorder's latest again
                markedTurn = target.turn();       // that turn's start, if it is one of theirs, is on the stack or gone
                mulliganToAsk = target.mulligan();
            }
        }
        return true;
    }

    private static void refreshViews(Game g) {
        g.getTriggerHandler().resetActiveTriggers();
        for (Player p : g.getPlayers()) { p.updateAllZonesForView(); p.updateManaForView(); }
        g.updateStackForView(); g.updatePhaseForView(); g.updatePlayerTurnForView();
        g.updateTurnForView(); g.updateCombatForView();
        g.fireEvent(new GameEventCardStatsChanged(g.getCardsInGame()));
        g.fireEvent(new GameEventPlayerStatsChanged(g.getPlayers()));
    }
}
