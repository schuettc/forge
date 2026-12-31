package forge.player;

import com.google.common.collect.Lists;
import forge.CardStorageReader;
import forge.LobbyPlayer;
import forge.StaticData;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardFactory;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.undo.UndoManager;
import forge.game.zone.ZoneType;
import forge.gui.interfaces.FakeGuiGame;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.util.Lang;
import forge.util.Localizer;
import forge.util.MyRandom;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Going back to the mulligan with {@link UndoManager#keepFor}: a real game is started with
 * {@link forge.game.GameAction#startGame}, its seats answer the mulligan and priority prompts from a script, and the
 * kept player restores one of their mulligan decisions from a priority prompt as {@link PlayerControllerHuman} does.
 * The restore must leave the game thread asking that mulligan decision again, then start the game as usual.
 */
public class UndoMulliganShould {

    /** Ends the game the test is done with: thrown from a prompt, caught around startGame. */
    private static final class Stop extends RuntimeException {
        Stop() { super(null, null, false, false); }
    }

    /** What a seat answers. */
    private interface Script {
        /** The {@code n}th mulligan decision (from 1), with the hand shown: true keeps it. */
        boolean keep(int n, List<Card> hand);

        /** At a priority prompt, after its checkpoint: steps to go back (0 passes). */
        int undoSteps(Game game);
    }

    private static final Script KEEPS_AND_PASSES = new Script() {
        @Override public boolean keep(final int n, final List<Card> hand) { return true; }
        @Override public int undoSteps(final Game game) { return 0; }
    };

    @BeforeClass
    public static void staticData() throws Exception {
        // the mulligan rule is read from StaticData; an empty one (no cards) is enough
        Localizer.getInstance().initialize("en-US", "res/languages/");
        Lang.createInstance("en-US");
        if (StaticData.instance() == null) {
            final File dir = Files.createTempDirectory("undo-mulligan").toFile();
            dir.deleteOnExit();
            final String path = dir.getAbsolutePath();
            new StaticData(new CardStorageReader(path, null, false), null, path, path, path,
                    "LATEST_ART_ALL_EDITIONS", false);
        }
    }

    private static final class Table {
        final Game game;
        final Player human;
        final Player opponent;

        Table(final Script humanScript, final boolean keep) {
            this(humanScript, KEEPS_AND_PASSES, 0, keep);
        }

        /** {@code first}: the index of who plays first (0 the human, 1 the opponent), with no coin toss. */
        Table(final Script humanScript, final Script opponentScript, final int first, final boolean keep) {
            final List<RegisteredPlayer> players = Lists.newArrayList(
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Human", humanScript)),
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Opponent", opponentScript)));
            final GameRules rules = new GameRules(GameType.Constructed);
            rules.setStartingPlayer(first);
            game = new Game(players, rules, new Match(rules, players, "Test"));
            human = game.getPlayers().get(0);
            opponent = game.getPlayers().get(1);
            for (final Player p : game.getPlayers()) {
                final PlayerControllerHuman c = (PlayerControllerHuman) p.getController();
                c.setGui(new FakeGuiGame().asGui());
                c.getYieldController().setPref(FPref.YIELD_INTERRUPT_ON_REVEAL, "false");
                for (int i = 0; i < 30; i++) {
                    p.getZone(ZoneType.Library).add(card(game, p, "Land " + p.getName() + " " + i));
                }
            }
            if (keep) { game.getUndoManager().keepFor(human); }
        }

        /** Plays until a prompt throws {@link Stop}. */
        void play() {
            try {
                game.getAction().startGame(null);
            } catch (final Stop done) {
                return;
            }
            throw new AssertionError("the game ended before the test was done");
        }
    }

    private static Card card(final Game game, final Player owner, final String name) {
        final List<String> script = Lists.newArrayList("Name:" + name, "ManaCost:no cost", "Types:Land");
        final PaperCard paperCard = new PaperCard(CardRules.fromScript(script), "", CardRarity.Common);
        return CardFactory.getCard(paperCard, owner, game);
    }

    /** Steps back to the {@code which}th mulligan point in {@link UndoManager#entries()} (0: newest), or -1. */
    private static int stepsToMulligan(final Game game, final int which) {
        final List<UndoManager.Step> entries = game.getUndoManager().entries();
        int seen = 0;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).mulligan() && seen++ == which) { return i; }
        }
        return -1;
    }

    private static int oldestMulligan(final Game game) {
        final List<UndoManager.Step> entries = game.getUndoManager().entries();
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).mulligan()) { return i; }
        }
        return -1;
    }

    @Test
    public void afterKeepingAndTwoTurnsRestoringTheMulliganAsksTheSame7AgainAndStartsTheGame() {
        final List<List<Card>> shown = new ArrayList<>();
        final List<List<Card>> libraries = new ArrayList<>();
        final int[] turnsAfterRestore = {-1};
        final boolean[] restored = {false};
        final Script script = new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) { return true; }
            @Override public int undoSteps(final Game game) {
                if (restored[0]) {
                    turnsAfterRestore[0] = game.getPhaseHandler().getTurn();
                    throw new Stop();
                }
                if (game.getPhaseHandler().getTurn() < 3) { return 0; }   // the human's turn 1, then the opponent's
                restored[0] = true;
                final int steps = stepsToMulligan(game, 0);
                assertThat(steps).as("a mulligan point in " + game.getUndoManager().entries()).isPositive();
                return steps;
            }
        };
        final Table t = new Table(new RecordingScript(script, shown, libraries), true);

        t.play();

        assertThat(shown).hasSize(2);
        assertThat(shown.get(1)).containsExactlyElementsOf(shown.get(0));
        assertThat(libraries.get(1)).containsExactlyElementsOf(libraries.get(0));
        assertThat(turnsAfterRestore[0]).isEqualTo(1);   // the game started again after the mulligan
    }

    @Test
    public void restoringTheFirstDecisionAfterAMulliganShowsTheFirst7() {
        final List<List<Card>> shown = new ArrayList<>();
        final boolean[] restored = {false};
        final Script script = new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) {
                if (restored[0]) { throw new Stop(); }
                return n > 1;   // mulligan once, then keep
            }
            @Override public int undoSteps(final Game game) {
                restored[0] = true;
                return oldestMulligan(game);
            }
        };
        final Table t = new Table(new RecordingScript(script, shown, new ArrayList<>()), true);

        t.play();

        assertThat(shown).hasSize(3);
        assertThat(shown.get(1)).isNotEqualTo(shown.get(0));
        assertThat(shown.get(2)).containsExactlyElementsOf(shown.get(0));
    }

    @Test
    public void aMulliganTakenAgainAfterTheRestoreDealsTheSameCards() {
        final List<List<Card>> shown = new ArrayList<>();
        final int[] restores = {0};
        final Script script = new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) {
                if (n == 4) { throw new Stop(); }
                return n == 2;   // mulligan, keep; after the restore mulligan again
            }
            @Override public int undoSteps(final Game game) {
                restores[0]++;
                return oldestMulligan(game);
            }
        };
        final Table t = new Table(new RecordingScript(script, shown, new ArrayList<>()), true);

        final Random before = MyRandom.getRandom();
        MyRandom.setRandom(new Random(20261230L));
        try {
            t.play();
        } finally {
            MyRandom.setRandom(before);
        }

        assertThat(restores[0]).isEqualTo(1);
        assertThat(shown).hasSize(4);
        assertThat(shown.get(2)).containsExactlyElementsOf(shown.get(0));
        assertThat(shown.get(1)).isNotEqualTo(shown.get(0));
        assertThat(shown.get(3)).containsExactlyElementsOf(shown.get(1));
    }

    /**
     * As live games run: the other seat plays first, both seats mulligan once (the other seat first), and after a turn
     * or two the kept player goes back to their first mulligan decision.
     */
    @Test
    public void withTheOtherSeatFirstAndBothMulliganingTheFirstDecisionIsAskedAgainAsItWas() {
        final boolean[] restored = {false};
        final int[] restoredAtTurn = {0};
        final Player[] turnOnePlayer = {null};
        final RecordingScript opponent = new RecordingScript(new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) { return n > 1; }   // mulligan once
            @Override public int undoSteps(final Game game) { return 0; }
        });
        final RecordingScript human = new RecordingScript(new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) { return n > 1; }   // mulligan once
            @Override public int undoSteps(final Game game) {
                if (restored[0]) {
                    assertThat(game.getPhaseHandler().getTurn()).isEqualTo(1);
                    turnOnePlayer[0] = game.getPhaseHandler().getPlayerTurn();
                    throw new Stop();
                }
                if (game.getPhaseHandler().getTurn() < 2) { return 0; }   // the opponent's turn 1, then into turn 2
                restored[0] = true;
                restoredAtTurn[0] = game.getPhaseHandler().getTurn();
                return oldestMulligan(game);
            }
        });
        final Table t = new Table(human, opponent, 1, true);

        t.play();

        assertThat(restoredAtTurn[0]).isEqualTo(2);
        // the human: mulligan (their first decision), keep, then the first decision again with the same 7
        assertThat(human.shown()).hasSize(3);
        assertThat(human.shown().get(2)).containsExactlyElementsOf(human.shown().get(0));
        assertThat(human.counts.get(2)).isZero();
        // the other seat's mulligan came before that point: its hand and count are as they were there
        assertThat(human.otherCounts.get(0)).isEqualTo(1);
        assertThat(human.otherCounts.get(2)).isEqualTo(1);
        assertThat(human.otherHands.get(2)).containsExactlyElementsOf(human.otherHands.get(0));
        // the other seat's keep came after it: asked again, with the same hand
        assertThat(opponent.shown()).hasSize(3);
        assertThat(opponent.shown().get(2)).containsExactlyElementsOf(opponent.shown().get(1));
        // who plays first is unchanged, and the game started at turn 1
        assertThat(t.game.getStartingPlayer()).isSameAs(t.opponent);
        assertThat(turnOnePlayer[0]).isSameAs(t.opponent);
    }

    /** The kept player first: going back to their mulligan takes back the other seat's later mulligan and asks it again. */
    @Test
    public void restoringTheKeptPlayersMulliganTakesBackTheOtherSeatsLaterMulligan() {
        final boolean[] restored = {false};
        final Player[] turnOnePlayer = {null};
        final RecordingScript opponent = new RecordingScript(new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) { return n != 1; }   // mulligan once
            @Override public int undoSteps(final Game game) { return 0; }
        });
        final RecordingScript human = new RecordingScript(new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) { return true; }
            @Override public int undoSteps(final Game game) {
                if (restored[0]) {
                    assertThat(game.getPhaseHandler().getTurn()).isEqualTo(1);
                    turnOnePlayer[0] = game.getPhaseHandler().getPlayerTurn();
                    throw new Stop();
                }
                if (game.getPhaseHandler().getTurn() < 2) { return 0; }
                restored[0] = true;
                return oldestMulligan(game);
            }
        });
        final Table t = new Table(human, opponent, 0, true);

        t.play();

        assertThat(human.shown()).hasSize(2);
        assertThat(human.shown().get(1)).containsExactlyElementsOf(human.shown().get(0));
        // the other seat: mulligan, keep, then its first decision again with its first 7 and no mulligan counted
        assertThat(opponent.shown()).hasSize(3);
        assertThat(opponent.counts).containsExactly(0, 1, 0);
        assertThat(opponent.shown().get(2)).containsExactlyElementsOf(opponent.shown().get(0));
        assertThat(opponent.shown().get(1)).isNotEqualTo(opponent.shown().get(0));
        assertThat(t.game.getStartingPlayer()).isSameAs(t.human);
        assertThat(turnOnePlayer[0]).isSameAs(t.human);
    }

    @Test
    public void withoutTheSwitchNothingIsSavedAtTheMulligan() {
        final List<List<UndoManager.Step>> atPriority = new ArrayList<>();
        final Script script = new Script() {
            @Override public boolean keep(final int n, final List<Card> hand) { return true; }
            @Override public int undoSteps(final Game game) {
                atPriority.add(game.getUndoManager().entries());
                throw new Stop();
            }
        };
        final Table t = new Table(script, false);

        t.play();

        assertThat(atPriority).hasSize(1);
        assertThat(atPriority.get(0)).noneMatch(UndoManager.Step::mulligan);
    }

    /**
     * Records the hand shown at each mulligan decision and the library under it, and at the same moment the other
     * player's hand and mulligan count.
     */
    private static final class RecordingScript implements Script {
        private final Script inner;
        private final List<List<Card>> shown;
        private final List<List<Card>> libraries;
        final List<Integer> counts = new ArrayList<>();
        final List<List<Card>> otherHands = new ArrayList<>();
        final List<Integer> otherCounts = new ArrayList<>();
        Player player;

        RecordingScript(final Script inner) {
            this(inner, new ArrayList<>(), new ArrayList<>());
        }

        List<List<Card>> shown() { return shown; }

        RecordingScript(final Script inner, final List<List<Card>> shown, final List<List<Card>> libraries) {
            this.inner = inner;
            this.shown = shown;
            this.libraries = libraries;
        }

        @Override public boolean keep(final int n, final List<Card> hand) {
            shown.add(hand);
            libraries.add(new ArrayList<>(player.getCardsIn(ZoneType.Library)));
            counts.add(player.getStats().getMulliganCount());
            final Player other = player.getSingleOpponent();
            otherHands.add(new ArrayList<>(other.getCardsIn(ZoneType.Hand)));
            otherCounts.add(other.getStats().getMulliganCount());
            return inner.keep(n, hand);
        }

        @Override public int undoSteps(final Game game) { return inner.undoSteps(game); }
    }

    /**
     * A seat driven by {@link PlayerControllerHuman} whose prompts are answered by {@code script}. Its priority prompt
     * records and restores as the real one does: checkpoint first, then the undo on the game thread.
     */
    private static LobbyPlayer seat(final String name, final Script script) {
        return new LobbyPlayerHuman(name) {
            @Override
            public Player createIngamePlayer(final Game game, final int id) {
                final Player player = new Player(getName(), game, id);
                if (script instanceof RecordingScript r) { r.player = player; }
                player.setFirstController(new PlayerControllerHuman(game, player, this) {
                    private int decisions;

                    @Override
                    public boolean isOrderedZone() {
                        return false;
                    }

                    @Override
                    public boolean mayAutoPass() {
                        return false;
                    }

                    @Override
                    public boolean mulliganKeepHand(final Player firstPlayer, final int cardsToReturn) {
                        return script.keep(++decisions, new ArrayList<>(player.getCardsIn(ZoneType.Hand)));
                    }

                    @Override
                    public CardCollectionView tuckCardsViaMulligan(final CardCollectionView hand, final int n) {
                        return new CardCollection(hand.subList(0, n));
                    }

                    @Override
                    public CardCollectionView chooseCardsToDiscardToMaximumHandSize(final int n) {
                        return new CardCollection(player.getCardsIn(ZoneType.Hand).subList(0, n));
                    }

                    @Override
                    public List<SpellAbility> chooseSpellAbilityToPlay() {
                        final UndoManager undo = game.getUndoManager();
                        undo.checkpoint(game, player);
                        final int steps = script.undoSteps(game);
                        if (steps > 0) {
                            assertThat(undo.undo(game, steps)).isTrue();
                            return Collections.emptyList();
                        }
                        return null;
                    }
                });
                return player;
            }
        };
    }
}
