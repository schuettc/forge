package forge.player;

import com.google.common.collect.Lists;
import forge.CardStorageReader;
import forge.LobbyPlayer;
import forge.StaticData;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameOutcome;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardFactory;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Restoring a game Forge has already declared over, with {@link UndoManager#keepFor}: a real game is played with
 * {@link forge.game.GameAction#startGame} until the kept player dies to combat damage, then one of their saved points
 * is restored from outside the game, as timewalk's game-over panel does, and {@link forge.game.GameAction#playOn}
 * runs the game again from there. Without the switch the restore is refused.
 */
public class UndoAfterGameOverShould {

    /** Ends the game the test is done with: thrown from a prompt, caught around playOn. */
    private static final class Stop extends RuntimeException {
        Stop() { super(null, null, false, false); }
    }

    /** The human's priority prompt, after its checkpoint: true asks it again (as after a mana ability), false passes. */
    private interface Priority {
        boolean at(Game game);
    }

    @BeforeClass
    public static void staticData() throws Exception {
        Localizer.getInstance().initialize("en-US", "res/languages/");
        Lang.createInstance("en-US");
        if (StaticData.instance() == null) {
            final File dir = Files.createTempDirectory("undo-after-game-over").toFile();
            dir.deleteOnExit();
            final String path = dir.getAbsolutePath();
            new StaticData(new CardStorageReader(path, null, false), null, path, path, path,
                    "LATEST_ART_ALL_EDITIONS", false, false);
        }
    }

    /**
     * The human plays first at 3 life with nothing to do; the opponent has a 3/3 on the battlefield and attacks with
     * it on its turn {@code attackOnTurn}, so the human dies to combat damage then.
     */
    private static final class Table {
        final Game game;
        final Player human;
        final Player opponent;
        final Card bear;
        /** A second controller for the opponent, put on it as a control override (as a Mindslaver would). */
        final PlayerControllerHuman standIn;
        Priority priority = g -> false;
        int attackOnTurn;

        Table(final boolean keep, final int attackOnTurn) {
            this.attackOnTurn = attackOnTurn;
            final List<RegisteredPlayer> players = Lists.newArrayList(
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Human", this, true)),
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Opponent", this, false)));
            final GameRules rules = new GameRules(GameType.Constructed);
            rules.setStartingPlayer(0);
            game = new Game(players, rules, new Match(rules, players, "Test"));
            human = game.getPlayers().get(0);
            opponent = game.getPlayers().get(1);
            for (final Player p : game.getPlayers()) {
                final PlayerControllerHuman c = (PlayerControllerHuman) p.getController();
                c.setGui(new FakeGuiGame().asGui());
                c.getYieldController().setPref(FPref.YIELD_INTERRUPT_ON_REVEAL, "false");
                for (int i = 0; i < 30; i++) {
                    p.getZone(ZoneType.Library).add(card(game, p, "Land " + p.getName() + " " + i, "Types:Land"));
                }
            }
            standIn = controller(game, opponent, (LobbyPlayerHuman) opponent.getLobbyPlayer(), this, false);
            standIn.setGui(new FakeGuiGame().asGui());
            standIn.getYieldController().setPref(FPref.YIELD_INTERRUPT_ON_REVEAL, "false");
            bear = card(game, opponent, "Bear", "Types:Creature Bear", "PT:3/3");
            opponent.getZone(ZoneType.Battlefield).add(bear);
            human.setLife(3, null);
            if (keep) { game.getUndoManager().keepFor(human); }
        }

        /** Plays the game from its start until it is over. */
        void playToTheEnd() {
            game.getAction().startGame(null);
            assertThat(game.isGameOver()).as("the game is over").isTrue();
        }

        Match match() { return game.getMatch(); }
    }

    private static Card card(final Game game, final Player owner, final String name, final String... lines) {
        final List<String> script = Lists.newArrayList("Name:" + name, "ManaCost:no cost");
        script.addAll(List.of(lines));
        final PaperCard paperCard = new PaperCard(CardRules.fromScript(script), "", CardRarity.Common);
        return CardFactory.getCard(paperCard, owner, game);
    }

    /** The newest point of the kept player's history matching {@code turn} before the opponent's attack. */
    private static int stepsTo(final Game game, final int turn, final boolean turnStart) {
        final List<UndoManager.Step> entries = game.getUndoManager().entries();
        for (int i = 0; i < entries.size(); i++) {
            final UndoManager.Step s = entries.get(i);
            if (s.turn() == turn && !s.mulligan() && s.phase() != null
                    && s.phase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)
                    && (!turnStart || s.turnStart())) {
                return i;
            }
        }
        return -1;
    }

    @Test
    public void restoringThePriorityBeforeTheLethalAttackPutsTheGameBackInPlayAndFilesOnlyTheNewEnd() {
        final Table t = new Table(true, 2);
        t.priority = g -> {
            if (g.getPhaseHandler().getTurn() == 1 && t.opponent.getController() != t.standIn) {
                t.opponent.addController(g.getNextTimestamp(), t.opponent, t.standIn, false);
            }
            return false;
        };
        t.playToTheEnd();
        assertThat(t.human.hasLost()).isTrue();
        assertThat(t.match().getOutcomes()).hasSize(1);

        final int steps = stepsTo(t.game, 2, false);
        assertThat(steps).as("a point before the attack in " + t.game.getUndoManager().entries()).isPositive();
        final boolean[] promptedAgain = {false};
        t.attackOnTurn = 0;   // this time the opponent doesn't attack
        t.priority = g -> {
            if (!promptedAgain[0]) {
                promptedAgain[0] = true;
                assertThat(g.getPhaseHandler().getTurn()).isEqualTo(2);
                assertThat(g.getPhaseHandler().getPriorityPlayer()).isSameAs(t.human);
                t.opponent.setLife(0, null);   // and the game ends the other way
            }
            return false;
        };

        assertThat(t.game.getUndoManager().undo(t.game, steps)).isTrue();

        assertThat(t.game.isGameOver()).isFalse();
        assertThat(t.game.getAge()).isEqualTo(GameStage.Play);
        assertThat(t.game.getOutcome()).isNull();
        for (final Player p : List.of(t.human, t.opponent)) {
            assertThat(p.hasLost()).as(p + " lost").isFalse();
            assertThat(p.getOutcome()).as(p + "'s outcome").isNull();
            assertThat(p.getController()).isInstanceOf(PlayerControllerHuman.class);
            assertThat(p.getView().getHasLost()).isFalse();
        }
        assertThat(t.opponent.getController()).as("the control override is back").isSameAs(t.standIn);
        assertThat(t.human.getLife()).isEqualTo(3);
        assertThat(t.bear.getZone().is(ZoneType.Battlefield)).isTrue();
        assertThat(t.match().getOutcomes()).isEmpty();
        assertThat(t.match().getLastOutcome()).isNull();

        t.game.getAction().playOn();

        assertThat(promptedAgain[0]).isTrue();
        assertThat(t.game.isGameOver()).isTrue();
        assertThat(t.opponent.hasLost()).isTrue();
        assertThat(t.human.hasLost()).isFalse();
        assertThat(t.match().getOutcomes()).hasSize(1);
        final GameOutcome outcome = t.match().getOutcomes().iterator().next();
        assertThat(outcome).isSameAs(t.game.getOutcome()).isSameAs(t.match().getLastOutcome());
        assertThat(outcome.getWinningLobbyPlayer()).isSameAs(t.human.getLobbyPlayer());
    }

    @Test
    public void restoringAnEarlierTurnsStartAfterTheEndPutsTheLibrariesBackInOrder() {
        final Table t = new Table(true, 4);
        final Map<Integer, List<List<Card>>> librariesAtTurnStart = new HashMap<>();
        t.priority = g -> {
            final UndoManager.Step newest = g.getUndoManager().entries().get(0);
            if (newest.turnStart() && !librariesAtTurnStart.containsKey(newest.turn())) {
                librariesAtTurnStart.put(newest.turn(), libraries(t));
            }
            return false;
        };
        t.playToTheEnd();
        assertThat(t.game.getPhaseHandler().getTurn()).isEqualTo(4);
        assertThat(librariesAtTurnStart).containsKey(3);

        final int steps = stepsTo(t.game, 3, true);
        assertThat(steps).as("turn 3's start in " + t.game.getUndoManager().entries()).isPositive();
        final List<List<Card>> seen = new ArrayList<>();
        final int[] turn = {0};
        t.priority = g -> {
            turn[0] = g.getPhaseHandler().getTurn();
            seen.addAll(libraries(t));
            throw new Stop();
        };

        assertThat(t.game.getUndoManager().undo(t.game, steps)).isTrue();
        try {
            t.game.getAction().playOn();
        } catch (final Stop done) {
            // the game is back at turn 3's start
        }

        assertThat(turn[0]).isEqualTo(3);
        assertThat(seen).hasSize(2);
        assertThat(seen.get(0)).containsExactlyElementsOf(librariesAtTurnStart.get(3).get(0));
        assertThat(seen.get(1)).containsExactlyElementsOf(librariesAtTurnStart.get(3).get(1));
        assertThat(t.match().getOutcomes()).isEmpty();
    }

    @Test
    public void aRestartAfterTheRestoreStartsTheGameAgain() {
        final Table t = new Table(true, 2);
        t.playToTheEnd();
        final int steps = stepsTo(t.game, 2, false);
        assertThat(steps).isPositive();
        t.attackOnTurn = 0;
        final int[] prompts = {0};
        final int[] turnAfterRestart = {0};
        final GameStage[] ageAfterRestart = {null};
        final Player[] turnPlayerAfterRestart = {null};
        t.priority = g -> {
            if (++prompts[0] == 1) {
                // as Karn Liberated's restart leaves it, the rest done by the phase handler
                g.setAge(GameStage.RestartedByKarn);
                g.getPhaseHandler().setPlayerTurn(t.human);
                return false;
            }
            turnAfterRestart[0] = g.getPhaseHandler().getTurn();
            ageAfterRestart[0] = g.getAge();
            turnPlayerAfterRestart[0] = g.getPhaseHandler().getPlayerTurn();
            throw new Stop();
        };

        assertThat(t.game.getUndoManager().undo(t.game, steps)).isTrue();
        try {
            t.game.getAction().playOn();
        } catch (final Stop done) {
            // the restarted game's first prompt
        }

        assertThat(prompts[0]).as("the restarted game prompted the human").isEqualTo(2);
        assertThat(ageAfterRestart[0]).isEqualTo(GameStage.Play);
        assertThat(turnPlayerAfterRestart[0]).isSameAs(t.human);
        assertThat(turnAfterRestart[0]).as("Forge's turn count goes on across a restart").isEqualTo(3);
    }

    @Test
    public void withoutTheSwitchARestoreAfterTheEndIsRefused() {
        final Table t = new Table(false, 2);
        // two prompts of the human's in a row, which Forge's usual undo could go between, then the human dies
        final int[] prompts = {0};
        t.priority = g -> {
            if (++prompts[0] == 1) { return true; }
            if (prompts[0] == 2) { t.human.setLife(0, null); }
            return false;
        };
        t.playToTheEnd();
        assertThat(prompts[0]).isEqualTo(2);
        assertThat(t.game.getPhaseHandler().getTurn()).isEqualTo(1);
        final GameOutcome outcome = t.game.getOutcome();

        for (int n = 1; n <= 3; n++) {
            assertThat(t.game.getUndoManager().canUndo(t.human, n)).as("can undo " + n).isFalse();
            assertThat(t.game.getUndoManager().undo(t.game, n)).as("undo " + n).isFalse();
        }

        assertThat(t.game.isGameOver()).isTrue();
        assertThat(t.human.hasLost()).isTrue();
        assertThat(t.match().getOutcomes()).containsExactly(outcome);
    }

    private static List<List<Card>> libraries(final Table t) {
        return List.of(new ArrayList<>(t.human.getCardsIn(ZoneType.Library)),
                new ArrayList<>(t.opponent.getCardsIn(ZoneType.Library)));
    }

    /**
     * A seat driven by {@link PlayerControllerHuman} whose prompts are answered here: it keeps its hand, the opponent
     * attacks with everything on its attack turn, the human never blocks, and the human's priority prompt records as
     * the real one does before {@link Table#priority} runs. Every priority prompt passes.
     */
    private static LobbyPlayer seat(final String name, final Table table, final boolean isHuman) {
        return new LobbyPlayerHuman(name) {
            @Override
            public Player createIngamePlayer(final Game game, final int id) {
                final Player player = new Player(getName(), game, id);
                player.setFirstController(controller(game, player, this, table, isHuman));
                return player;
            }
        };
    }

    /** The controller of {@link #seat}; a second one for the same player stands in for it as a control override. */
    private static PlayerControllerHuman controller(final Game game, final Player player, final LobbyPlayerHuman lobby,
                                                    final Table table, final boolean isHuman) {
        return new PlayerControllerHuman(game, player, lobby) {
            @Override public boolean isOrderedZone() { return false; }

            @Override public boolean mayAutoPass() { return false; }

            @Override
            public boolean mulliganKeepHand(final Player firstPlayer, final int cardsToReturn) {
                return true;
            }

            @Override
            public CardCollectionView chooseCardsToDiscardToMaximumHandSize(final int n) {
                return new CardCollection(player.getCardsIn(ZoneType.Hand).subList(0, n));
            }

            @Override
            public void declareAttackers(final Player attacker, final Combat combat) {
                if (game.getPhaseHandler().getTurn() != table.attackOnTurn) { return; }
                for (final Card c : player.getCreaturesInPlay()) {
                    combat.addAttacker(c, player.getSingleOpponent());
                }
            }

            @Override
            public void declareBlockers(final Player defender, final Combat combat) { }

            @Override
            public List<SpellAbility> chooseSpellAbilityToPlay() {
                game.getUndoManager().checkpoint(game, player);
                if (isHuman && table.priority.at(game)) { return Collections.emptyList(); }
                return null;
            }
        };
    }
}
