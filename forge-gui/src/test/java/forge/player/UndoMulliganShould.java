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
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
                    "LATEST_ART_ALL_EDITIONS", false, false);
        }
    }

    private static final class Table {
        final Game game;
        final Player human;
        final Player opponent;

        Table(final Script humanScript, final boolean keep) {
            final List<RegisteredPlayer> players = Lists.newArrayList(
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Human", humanScript)),
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Opponent", KEEPS_AND_PASSES)));
            final GameRules rules = new GameRules(GameType.Constructed);
            rules.setStartingPlayer(0);   // the human plays first, with no coin toss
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
    public void aMulliganTakenAfterTheRestoreDealsAfresh() {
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

        t.play();

        assertThat(restores[0]).isEqualTo(1);
        assertThat(shown).hasSize(4);
        assertThat(shown.get(2)).containsExactlyElementsOf(shown.get(0));
        assertThat(sorted(shown.get(3))).isNotEqualTo(sorted(shown.get(1)));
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

    private static List<Integer> sorted(final List<Card> cards) {
        final List<Integer> ids = new ArrayList<>();
        for (final Card c : cards) { ids.add(c.getId()); }
        Collections.sort(ids);
        return ids;
    }

    /** Records the hand shown at each mulligan decision, and the library under it. */
    private static final class RecordingScript implements Script {
        private final Script inner;
        private final List<List<Card>> shown;
        private final List<List<Card>> libraries;
        Player player;

        RecordingScript(final Script inner, final List<List<Card>> shown, final List<List<Card>> libraries) {
            this.inner = inner;
            this.shown = shown;
            this.libraries = libraries;
        }

        @Override public boolean keep(final int n, final List<Card> hand) {
            shown.add(hand);
            libraries.add(new ArrayList<>(player.getCardsIn(ZoneType.Library)));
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
