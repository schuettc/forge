package forge.game.combat;

import com.google.common.collect.Table;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.card.Card;
import forge.game.card.CardCopyService;
import forge.game.card.CardDamageTable;
import forge.game.cost.Cost;
import forge.game.player.Player;
import forge.game.spellability.Ability;
import forge.game.zone.ZoneType;
import forge.card.mana.ManaCost;

import java.util.HashMap;
import java.util.Map;

/**
 * Combat damage on the stack (rules before Magic 2010): the combat damage step's assignment, held on the stack and
 * dealt when it resolves. A source that has left the battlefield still deals its damage, as it last existed there; a
 * creature or planeswalker that has left is dealt none.
 */
public class CombatDamageAbility extends Ability implements Cloneable {
    private final CardDamageTable assigned;
    private final Map<Card, Card> sourceLKI = new HashMap<>();

    public CombatDamageAbility(Game game, Player attacker, CardDamageTable assigned) {
        super(host(game, attacker), new Cost(ManaCost.ZERO, true));
        this.assigned = assigned;
        for (Card source : assigned.rowKeySet()) {
            sourceLKI.put(source, CardCopyService.getLKICopy(source));
        }
        setActivatingPlayer(attacker);
        setStackDescription(describe());
    }

    private static Card host(Game game, Player attacker) {
        Card c = new Card(game.nextCardId(), game);
        c.setName("Combat damage");
        c.setOwner(attacker);
        c.setController(attacker, 0);
        return c;
    }

    private String describe() {
        StringBuilder sb = new StringBuilder("Combat damage: ");
        boolean first = true;
        for (Table.Cell<Card, GameEntity, Integer> cell : assigned.cellSet()) {
            if (!first) {
                sb.append("; ");
            }
            first = false;
            sb.append(cell.getRowKey().getName()).append(" deals ").append(cell.getValue()).append(" to ")
                    .append(cell.getColumnKey() instanceof Card c ? c.getName() : cell.getColumnKey().toString());
        }
        return sb.toString();
    }

    /** The damage assigned, as it was put on the stack. */
    public CardDamageTable getAssigned() {
        return assigned;
    }

    @Override
    public boolean canPlay() {
        return false;
    }

    @Override
    public void resolve() {
        final Game game = getHostCard().getGame();
        CardDamageTable dealt = new CardDamageTable();
        for (Table.Cell<Card, GameEntity, Integer> cell : assigned.cellSet()) {
            GameEntity target = cell.getColumnKey();
            if (target instanceof Card c) {
                Card now = game.getCardState(c, null);
                if (now == null || !now.isInZone(ZoneType.Battlefield) || !now.equalsWithGameTimestamp(c)) {
                    continue; // a permanent that left is dealt no damage
                }
                target = now;
            }
            dealt.put(source(game, cell.getRowKey()), target, cell.getValue());
        }
        game.copyLastState();
        game.getAction().dealDamage(true, dealt, new CardDamageTable(),
                new forge.game.GameEntityCounterTable(), null);
        game.copyLastState();
    }

    /** The source as it is now, or as it last existed on the battlefield if it has left. */
    private Card source(Game game, Card source) {
        Card now = game.getCardState(source, null);
        if (now != null && now.isInZone(ZoneType.Battlefield) && now.equalsWithGameTimestamp(source)) {
            return now;
        }
        Card lki = game.getChangeZoneLKIInfo(source);
        return lki != source ? lki : sourceLKI.get(source);
    }
}
