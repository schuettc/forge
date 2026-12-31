package forge.player;

import com.google.common.collect.Lists;
import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.RegisteredPlayer;
import forge.gui.interfaces.FakeGuiGame;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.util.Lang;
import forge.util.Localizer;
import forge.util.MyRandom;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.game.card.CardFactory;
import forge.item.PaperCard;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.combat.Combat;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.undo.UndoManager;
import forge.game.zone.ZoneType;
import org.testng.annotations.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link UndoManager#keepFor}: one player's undo history is kept for the whole game. Nothing ends it: not the other
 * player's passes or actions, a new step or turn, a drawn card, the other player's hidden cards, scry or a shuffle.
 * Without the switch each of those still ends Forge's usual history.
 * <p>
 * Here and not in forge-game: a {@link Game} needs player controllers, and forge-game has none to build one with,
 * while the reveal, scry and surveil barriers live in {@link PlayerControllerHuman}. The undo stack is driven by
 * calling {@link UndoManager#checkpoint} where {@code chooseSpellAbilityToPlay} would, since a real priority prompt
 * waits for input.
 */
public class UndoKeepForShould {

    /**
     * Two seats driven by {@link PlayerControllerHuman}, as on timewalk's board. Like {@link HumanControlledGame}, but
     * its controllers read no preferences (which would need FModel) when a library changes or a card is revealed.
     */
    private static final class Table {
        final Game game;
        final Player human;
        final Player opponent;
        final PlayerControllerHuman controller;

        Table(final boolean opponentActsOnce) {
            Localizer.getInstance().initialize("en-US", "res/languages/");
            Lang.createInstance("en-US");
            final List<RegisteredPlayer> players = Lists.newArrayList(
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Human", false)),
                    new RegisteredPlayer(new Deck()).setPlayer(seat("Opponent", opponentActsOnce)));
            final GameRules rules = new GameRules(GameType.Constructed);
            game = new Game(players, rules, new Match(rules, players, "Test"));
            human = game.getPlayers().get(0);
            opponent = game.getPlayers().get(1);
            controller = (PlayerControllerHuman) human.getController();
            for (final Player p : game.getPlayers()) {
                final PlayerControllerHuman c = (PlayerControllerHuman) p.getController();
                c.setGui(new FakeGuiGame().asGui());
                c.getYieldController().setPref(FPref.YIELD_INTERRUPT_ON_REVEAL, "false");
            }
        }

        Card card(final Player owner, final String name, final String... scriptLines) {
            return makeCard(game, owner, name, scriptLines);
        }
    }

    private static Card makeCard(final Game game, final Player owner, final String name, final String... scriptLines) {
        final List<String> script = Lists.newArrayList("Name:" + name, "ManaCost:1");
        script.addAll(List.of(scriptLines));
        final PaperCard paperCard = new PaperCard(CardRules.fromScript(script), "", CardRarity.Common);
        return CardFactory.getCard(paperCard, owner, game);
    }

    private static UndoManager undo(final Table g) {
        return g.game.getUndoManager();
    }

    /** A game whose undo history is kept for the human, at the human's first main phase of turn 3. */
    private static Table keptGame() {
        return keptGame(false);
    }

    private static Table keptGame(final boolean opponentActsOnce) {
        final Table g = new Table(opponentActsOnce);
        g.game.getPhaseHandler().devModeSet(PhaseType.MAIN1, g.human, 3);
        undo(g).keepFor(g.human);
        return g;
    }

    private static void life(final Player p, final int n) {
        p.setLife(n, null);
    }

    private static void phaseBegins(final Game game, final PhaseType phase) throws Exception {
        final PhaseHandler ph = game.getPhaseHandler();
        ph.devModeSet(phase, ph.getPlayerTurn(), false, ph.getTurn());
        call(ph, "onPhaseBegin");
    }

    private static void call(final PhaseHandler ph, final String name) throws Exception {
        final Method m = PhaseHandler.class.getDeclaredMethod(name);
        m.setAccessible(true);
        m.invoke(ph);
    }

    private static List<Card> library(final Table g, final Player owner, final int n) {
        final List<Card> cards = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            final Card c = g.card(owner, "Land " + owner.getName() + " " + i, "Types:Land");
            owner.getZone(ZoneType.Library).add(c);
            cards.add(c);
        }
        return cards;
    }

    private static Card creature(final Table g, final Player owner) {
        final Card c = g.card(owner, "Bear " + owner.getName(), "Types:Creature Bear", "PT:2/2");
        owner.getZone(ZoneType.Battlefield).add(c);
        return c;
    }

    /** The opponent's combat on turn 4, at this step of it, with nothing attacking yet. */
    private static Combat opponentsCombat(final Table g, final PhaseType step) {
        final PhaseHandler ph = g.game.getPhaseHandler();
        ph.devModeSet(step, g.opponent, false, 4);
        ph.setCombat(new Combat(g.opponent));
        return ph.getCombat();
    }

    @Test
    public void withoutTheSwitchAnotherPlayersPromptEndsTheHistory() {
        final Table g = new Table(false);
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);
        um.checkpoint(g.game, g.human);
        assertThat(um.canUndo(g.human)).isTrue();

        um.checkpoint(g.game, g.opponent);

        assertThat(um.canUndo(g.human)).isFalse();
        assertThat(um.keptPlayer()).isNull();
    }

    @Test
    public void historySurvivesTheOtherPlayersPass() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);
        um.checkpoint(g.game, g.opponent);       // the other seat is asked, and passes
        life(g.human, 17);                        // e.g. the human's spell resolves
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human)).isTrue();
        assertThat(um.depth()).isEqualTo(1);       // the other player's prompt recorded no step of its own
        assertThat(um.canUndo(g.opponent)).isFalse();
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(20);
    }

    @Test
    public void historySurvivesANewStepWithinTheTurnAndEntriesKnowTheirPhase() throws Exception {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);
        phaseBegins(g.game, PhaseType.MAIN2);
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human)).isTrue();
        assertThat(um.entries()).containsExactly(
                new UndoManager.Step(3, PhaseType.MAIN2, false),
                new UndoManager.Step(3, PhaseType.MAIN1, true));   // their first priority of the turn
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(20);
        assertThat(g.game.getPhaseHandler().getPhase()).isEqualTo(PhaseType.MAIN1);
    }

    @Test
    public void historySurvivesASearchAndShuffleOfTheirOwnLibrary() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        final List<Card> lib = library(g, g.human, 5);
        um.checkpoint(g.game, g.human);

        // a fetch: look through the library, take a land, shuffle
        g.controller.reveal(new CardCollection(lib), ZoneType.Library, g.human, "", false);
        g.game.getAction().moveToHand(lib.get(2), null);
        g.human.shuffle(null);
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human)).as(String.valueOf(um.whyNot())).isTrue();
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.human.getCardsIn(ZoneType.Library)).containsExactlyElementsOf(lib);
        assertThat(g.human.getCardsIn(ZoneType.Hand)).isEmpty();
    }

    @Test
    public void aShuffleAndDrawRepeatedAfterAnUndoGivesTheSameCards() {
        final Random before = MyRandom.getRandom();
        MyRandom.setRandom(new Random(20261230L));
        try {
            final Table g = keptGame();
            final UndoManager um = undo(g);
            library(g, g.human, 40);
            um.checkpoint(g.game, g.human);

            g.human.shuffle(null);
            g.human.drawCards(7);
            final List<Card> first = new ArrayList<>(g.human.getCardsIn(ZoneType.Hand));
            um.checkpoint(g.game, g.human);
            assertThat(um.undo(g.game)).isTrue();
            um.checkpoint(g.game, g.human);   // the restored prompt, asked again

            g.human.shuffle(null);
            g.human.drawCards(7);

            assertThat(first).hasSize(7);
            assertThat(g.human.getCardsIn(ZoneType.Hand)).containsExactlyElementsOf(first);
        } finally {
            MyRandom.setRandom(before);
        }
    }

    @Test
    public void undoSeveralStepsRestoresThatFarBackInOneGo() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        for (int life = 19; life >= 17; life--) {
            life(g.human, life);
            um.checkpoint(g.game, g.human);
        }
        assertThat(um.canUndo(g.human, 3)).isTrue();
        assertThat(um.canUndo(g.human, 4)).isFalse();

        assertThat(um.undo(g.game, 3)).isTrue();

        assertThat(g.human.getLife()).isEqualTo(20);
        assertThat(um.depth()).isZero();
    }

    @Test
    public void historySurvivesTheOtherPlayerCastingASpell() throws Exception {
        final Table g = keptGame(true);
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);
        um.checkpoint(g.game, g.human);

        final PhaseHandler ph = g.game.getPhaseHandler();
        final Field give = PhaseHandler.class.getDeclaredField("givePriorityToPlayer");
        give.setAccessible(true);
        give.setBoolean(ph, true);               // as after the step began with priority given
        ph.setPriority(g.opponent);
        ph.mainLoopStep();                        // the other seat casts something, then passes
        life(g.opponent, 15);
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human, 2)).as(String.valueOf(um.whyNot())).isTrue();
        assertThat(um.undo(g.game, 2)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(20);
        assertThat(g.opponent.getLife()).isEqualTo(20);
    }

    @Test
    public void historySurvivesACardDrawnAndPutsItBackOnTop() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        final List<Card> lib = library(g, g.human, 3);
        um.checkpoint(g.game, g.human);

        g.human.drawCard();
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human)).as(String.valueOf(um.whyNot())).isTrue();
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.human.getCardsIn(ZoneType.Library)).containsExactlyElementsOf(lib);
        assertThat(g.human.getCardsIn(ZoneType.Hand)).isEmpty();
    }

    @Test
    public void withoutTheSwitchACardDrawnEndsTheHistory() {
        final Table g = new Table(false);
        final UndoManager um = undo(g);
        library(g, g.human, 2);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);
        um.checkpoint(g.game, g.human);

        g.human.drawCard();

        assertThat(um.canUndo(g.human)).isFalse();
        assertThat(um.whyNot()).isEqualTo("Card drawn");
    }

    @Test
    public void historySurvivesARevealOfTheOtherPlayersCards() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        final List<Card> theirs = library(g, g.opponent, 2);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);

        g.controller.reveal(new CardCollection(theirs), ZoneType.Library, g.opponent, "", false);
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human)).as(String.valueOf(um.whyNot())).isTrue();
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(20);
    }

    @Test
    public void historySurvivesTheOtherPlayersScryAndShuffle() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        final List<Card> theirs = library(g, g.opponent, 6);
        um.checkpoint(g.game, g.human);

        um.barrierUnlessKept(g.opponent, "Scry");   // what the other seat's arrangeForScry does first
        g.opponent.shuffle(null);                    // randomness the kept player did not cause
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human)).as(String.valueOf(um.whyNot())).isTrue();
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.opponent.getCardsIn(ZoneType.Library)).containsExactlyElementsOf(theirs);
    }

    @Test
    public void historySurvivesThreeTurnsAndAnEarlierTurnsStartGivesBackTheLibrariesInOrder() throws Exception {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        final List<Card> mine = library(g, g.human, 6);
        final List<Card> theirs = library(g, g.opponent, 6);
        final PhaseHandler ph = g.game.getPhaseHandler();
        um.checkpoint(g.game, g.human);              // turn 3, the human's first priority
        g.human.drawCard();
        life(g.human, 18);
        um.checkpoint(g.game, g.human);
        g.opponent.shuffle(null);

        for (int turn = 4; turn <= 6; turn++) {
            ph.devModeSet(PhaseType.CLEANUP, ph.getPlayerTurn(), false, turn - 1);
            call(ph, "onPhaseEnd");                   // "Turn Ended."
            final Player active = turn % 2 == 0 ? g.opponent : g.human;
            ph.devModeSet(PhaseType.UNTAP, active, false, turn);
            call(ph, "onPhaseBegin");
            ph.devModeSet(PhaseType.MAIN1, active, false, turn);
            active.drawCard();
            um.checkpoint(g.game, active);
            if (active == g.opponent) { um.actedBy(g.opponent); life(g.opponent, 20 - turn); um.checkpoint(g.game, g.human); }
        }

        final List<UndoManager.Step> entries = um.entries();
        assertThat(entries).filteredOn(UndoManager.Step::turnStart)
                .extracting(UndoManager.Step::turn).containsExactly(5, 3);
        final int turn3 = entries.size() - 1;
        assertThat(entries.get(turn3)).isEqualTo(new UndoManager.Step(3, PhaseType.MAIN1, true));

        assertThat(um.undo(g.game, turn3)).isTrue();

        assertThat(g.human.getCardsIn(ZoneType.Library)).containsExactlyElementsOf(mine);
        assertThat(g.opponent.getCardsIn(ZoneType.Library)).containsExactlyElementsOf(theirs);
        assertThat(g.human.getCardsIn(ZoneType.Hand)).isEmpty();
        assertThat(g.human.getLife()).isEqualTo(20);
        assertThat(g.opponent.getLife()).isEqualTo(20);
        assertThat(ph.getTurn()).isEqualTo(3);
    }

    @Test
    public void undoPastTheEndOfCombatBringsTheAttackBack() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        final PhaseHandler ph = g.game.getPhaseHandler();
        final Card attacker = creature(g, g.opponent);
        final Card blocker = creature(g, g.human);
        final Combat combat = opponentsCombat(g, PhaseType.COMBAT_DECLARE_BLOCKERS);
        combat.addAttacker(attacker, g.human);
        combat.addBlocker(attacker, blocker);
        um.checkpoint(g.game, g.human);

        ph.endCombat();
        ph.devModeSet(PhaseType.MAIN2, g.opponent, false, 4);
        um.checkpoint(g.game, g.human);

        assertThat(um.undo(g.game)).isTrue();
        assertThat(ph.getCombat()).isNotNull();
        assertThat(ph.getCombat().getAttackersOf(g.human)).containsExactly(attacker);
        assertThat(ph.getCombat().getBlockers(attacker)).containsExactly(blocker);
    }

    @Test
    public void undoToBeforeTheAttackTakesItBack() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        final Card attacker = creature(g, g.opponent);
        creature(g, g.human);
        final Combat combat = opponentsCombat(g, PhaseType.COMBAT_DECLARE_ATTACKERS);
        um.checkpoint(g.game, g.human);

        combat.addAttacker(attacker, g.human);
        um.checkpoint(g.game, g.human);

        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.game.getPhaseHandler().getCombat().getAttackers()).isEmpty();
    }

    @Test
    public void theKeptPlayersHistoryIsNotCappedAtAHundredSteps() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        for (int i = 0; i < 150; i++) {
            life(g.human, 1000 - i);
            um.checkpoint(g.game, g.human);
        }

        assertThat(um.canUndo(g.human, 149)).isTrue();
        assertThat(um.undo(g.game, 149)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(1000);
    }

    // ---- the other seat keeps Forge's usual short history of its own (DCSN3)

    @Test
    public void theOtherSeatUndoesItsOwnActionWithinItsRunOfPrompts() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        um.checkpoint(g.game, g.opponent);
        um.actedBy(g.opponent);                   // the other seat casts something...
        life(g.opponent, 15);
        um.checkpoint(g.game, g.opponent);        // ...and holds priority

        assertThat(um.canUndo(g.opponent)).isTrue();
        assertThat(um.canUndo(g.human)).isFalse();   // one step of theirs: nothing to go back to
        assertThat(um.undo(g.game)).isTrue();     // at the other seat's prompt, its own history
        assertThat(g.opponent.getLife()).isEqualTo(20);
    }

    @Test
    public void theOtherSeatsHistoryEndsWhenTheKeptPlayerIsPrompted() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.opponent);
        life(g.opponent, 15);
        um.checkpoint(g.game, g.opponent);
        assertThat(um.canUndo(g.opponent)).isTrue();

        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.opponent)).isFalse();
    }

    @Test
    public void theKeptPlayerRestoresPastTheOtherSeatsOwnCheckpoints() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);
        um.checkpoint(g.game, g.opponent);
        life(g.human, 17);
        um.checkpoint(g.game, g.opponent);
        life(g.opponent, 16);
        um.checkpoint(g.game, g.opponent);
        um.checkpoint(g.game, g.human);

        assertThat(um.depth()).isEqualTo(1);
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(20);
        assertThat(g.opponent.getLife()).isEqualTo(20);
    }

    @Test
    public void anUndoByTheOtherSeatLeavesTheKeptPlayerAbleToRecordAndUndo() {
        final Table g = keptGame();
        final UndoManager um = undo(g);
        um.checkpoint(g.game, g.human);
        life(g.human, 18);
        um.checkpoint(g.game, g.human);
        um.checkpoint(g.game, g.opponent);
        life(g.opponent, 15);
        um.checkpoint(g.game, g.opponent);
        assertThat(um.undo(g.game)).isTrue();     // the other seat takes its step back
        assertThat(g.opponent.getLife()).isEqualTo(20);
        um.checkpoint(g.game, g.opponent);        // asked again after its undo
        um.checkpoint(g.game, g.human);

        assertThat(um.canUndo(g.human, 2)).as(String.valueOf(um.whyNot(g.human))).isTrue();
        assertThat(um.undo(g.game, 2)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(20);
        um.checkpoint(g.game, g.human);           // asked again after the undo

        life(g.human, 19);
        um.checkpoint(g.game, g.human);
        assertThat(um.undo(g.game)).isTrue();
        assertThat(g.human.getLife()).isEqualTo(20);
    }

    /**
     * A seat whose controller orders no zone (no preferences read); with {@code actsOnce}, asked for priority it
     * casts one spell (which does nothing) and then passes.
     */
    private static LobbyPlayer seat(final String name, final boolean actsOnce) {
        return new LobbyPlayerHuman(name) {
            @Override
            public Player createIngamePlayer(final Game game, final int id) {
                final Player player = new Player(getName(), game, id);
                player.setFirstController(new PlayerControllerHuman(game, player, this) {
                    private boolean acted;

                    @Override
                    public boolean isOrderedZone() {
                        return false;
                    }

                    @Override
                    public List<SpellAbility> chooseSpellAbilityToPlay() {
                        if (!actsOnce || acted) {
                            return null;
                        }
                        acted = true;
                        final Card c = makeCard(game, player, "Bolt", "Types:Instant", "A:SP$ Pump | SpellDescription$ No effect.");
                        return List.of(c.getFirstSpellAbility());
                    }

                    @Override
                    public boolean playChosenSpellAbility(final SpellAbility sa) {
                        return false;
                    }
                });
                return player;
            }
        };
    }
}
