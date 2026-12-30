package forge.game.mulligan;

import java.util.List;

import com.google.common.collect.Lists;

import forge.MulliganDefs;
import forge.StaticData;
import forge.game.Game;
import forge.game.GameType;
import forge.game.player.Player;
import forge.game.undo.UndoManager;

public class MulliganService {
    Player firstPlayer;
    Game game;
    List<AbstractMulligan> mulligans = Lists.newArrayList();
    /** Where {@link #perform} starts: a {@link Point} to ask again, or null for the first decision of all. */
    private final Point from;

    /**
     * Where the mulligans stood right before one of the undo history's kept player's decisions: who went first, the
     * decision next in the round ({@code next}), whether everyone asked so far this round kept, and each player's
     * mulligans so far, in the service's order. {@link #resume} asks that decision again from here.
     */
    public record Point(Player firstPlayer, int next, boolean allKept, int[] timesMulliganed, boolean[] kept) {}

    public MulliganService(Player player) {
        this(player, null);
    }

    private MulliganService(Player player, Point from) {
        firstPlayer = player;
        game = firstPlayer.getGame();
        this.from = from;
    }

    /**
     * The mulligans from {@code point} on, after the game was restored to how it was there (hands, libraries and the
     * players' mulligan counts are game state; the service's own counts come from the point).
     */
    public static MulliganService resume(Point point) {
        return new MulliganService(point.firstPlayer(), point);
    }

    public void perform() {
        initializeMulligans();
        runPlayerMulligans();
        runPostMulligans();
    }

    private void initializeMulligans() {
        List<Player> whoCanMulligan = Lists.newArrayList(game.getPlayers());
        int offset = whoCanMulligan.indexOf(firstPlayer);

        for (int i = 0; i < offset; i++) {
            whoCanMulligan.add(whoCanMulligan.remove(0));
        }

        boolean firstMullFree = game.getPlayers().size() > 2
                || game.getRules().hasAppliedVariant(GameType.Brawl)
                || game.getRules().getGameType() == GameType.RogueCommander;

        for (Player player : whoCanMulligan) {
            MulliganDefs.MulliganRule rule = StaticData.instance().getMulliganRule();
            AbstractMulligan mulligan;
            switch (rule) {
                case Original:
                    mulligan = new OriginalMulligan(player, firstMullFree);
                    break;
                case Paris:
                    mulligan = new ParisMulligan(player, firstMullFree);
                    break;
                case Vancouver:
                    mulligan = new VancouverMulligan(player, firstMullFree);
                    break;
                case London:
                    mulligan = new LondonMulligan(player, firstMullFree);
                    break;
                case Houston:
                    mulligan = new HoustonMulligan(player, firstMullFree);
                    break;
                default:
                    mulligan = new VancouverMulligan(player, firstMullFree);
                    break;
            }

            mulligans.add(mulligan);
            if (from == null) {
                mulligan.beforeFirstMulligan();
            } else {   // its effects are part of the restored game
                mulligan.timesMulliganed = from.timesMulliganed()[mulligans.size() - 1];
                mulligan.kept = from.kept()[mulligans.size() - 1];
            }
        }
    }

    private Point here(int next, boolean allKept) {
        final int[] times = new int[mulligans.size()];
        final boolean[] kept = new boolean[mulligans.size()];
        for (int i = 0; i < mulligans.size(); i++) {
            times[i] = mulligans.get(i).timesMulliganed;
            kept[i] = mulligans.get(i).kept;
        }
        return new Point(firstPlayer, next, allKept, times, kept);
    }

    private void runPlayerMulligans() {
        final UndoManager undo = game.getUndoManager();
        boolean allKept = from == null || from.allKept();
        int start = from == null ? 0 : from.next();
        while (true) {
            for (int i = start; i < mulligans.size(); i++) {
                final AbstractMulligan mulligan = mulligans.get(i);
                if (mulligan.hasKept()) {
                    continue;
                }

                Player p = mulligan.getPlayer();
                if (mulligan.canMulligan() && undo.isKeptPlayer(p)) {
                    undo.mulliganCheckpoint(game, p, here(i, allKept));   // so the kept player can come back to it
                }

                boolean keep = !mulligan.canMulligan() ||
                        p.getController().mulliganKeepHand(
                                firstPlayer,
                                mulligan.cardsToBottomIfKept()
                        );

                if (game.isGameOver()) {
                    // conceded during mulligan prompt
                    return;
                }

                if (keep) {
                    mulligan.keep();
                    continue;
                }

                allKept = false;
                mulligan.mulligan();
            }
            if (allKept) {
                break;
            }
            allKept = true;
            start = 0;
        }
    }

    private void runPostMulligans() {
        for (AbstractMulligan mulligan : mulligans) {
            mulligan.afterMulligan();
        }
    }
}