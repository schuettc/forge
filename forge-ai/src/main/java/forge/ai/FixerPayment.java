package forge.ai;

import forge.card.MagicColor;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.cost.CostExile;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostPayLife;
import forge.game.cost.CostPayment;
import forge.game.cost.CostRemoveCounter;
import forge.game.cost.CostSacrifice;
import forge.game.cost.CostTap;
import forge.game.mana.Mana;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.mana.ManaPool;
import forge.game.player.Player;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.SpellAbility;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * A person's payment with a source that costs mana itself (Chromatic Star): what the test payment used, and the same
 * abilities activated for real. The test only adds a filter's cost to the rest, so it doesn't say which mana pays the filter;
 * a payment that chose that on its own could tap another land than the plan's (Ancient Tomb at 1 life) or use up the filter
 * and then miss a mana. Here the plain sources float their mana first, and a plan counts only when there is an order in which
 * whatever the pool gives for a filter still leaves enough for the rest.
 */
final class FixerPayment {
    private static final int MAX_SOURCES = 8;
    private static final int MAX_FILTERS = 3;
    /** Orders looked at before a plan is given up. */
    private static final int MAX_TRIES = 5000;

    /** One activation: the choices the test made for it, the mana it makes, and the mana it costs (null for a plain source). */
    private record Use(SpellAbility ability, AbilityManaPart part, String choice, Integer x, ManaCostShard shard, List<Mana> mana,
                       ManaCost activation, int lifeCost, int damage) { }

    /** What to do next: float these sources, then activate that filter. */
    private record Move(List<Use> sources, Use filter) { }

    private final Player player;
    private final SpellAbility paidFor;
    /** The cost before anything was paid; what floats in the pool pays its part in the end. */
    private final ManaCostBeingPaid cost;
    private final List<Use> sources = new ArrayList<>();
    private final List<Use> filters = new ArrayList<>();
    private final List<ManaCostShard> symbolsForLife = new ArrayList<>();
    private boolean followable = true;
    private boolean lifeIsTight;
    private int tries;

    FixerPayment(final Player player, final SpellAbility paidFor, final ManaCostBeingPaid cost) {
        this.player = player;
        this.paidFor = paidFor;
        this.cost = new ManaCostBeingPaid(cost);
    }

    /** A symbol the test paid with 2 life. */
    void addSymbolForLife(final ManaCostShard symbol) {
        symbolsForLife.add(symbol);
    }

    /** An ability the test used, right after it chose the color and X for it. */
    void add(final SpellAbility ability, final AbilityManaPart part, final ManaCostShard shard, final String produced,
            final ManaCost activation, final int lifeCost, final int damage) {
        final List<Mana> mana = new ArrayList<>();
        for (final String type : produced.trim().split("\\s+")) {
            final byte color = "C".equals(type) ? (byte) ManaAtom.COLORLESS : MagicColor.fromName(type);
            if (color == 0) {
                followable = false; // no single known mana
            } else {
                mana.add(new Mana(color, ability.getHostCard(), part, player));
            }
        }
        followable &= takesOnlyItself(ability);
        (activation == null ? sources : filters).add(
                new Use(ability, part, part.getExpressChoice(), ability.getXManaCostPaid(), shard, mana, activation, lifeCost, damage));
    }

    // another permanent an ability taps or sacrifices could be one the plan still needs
    private static boolean takesOnlyItself(final SpellAbility ability) {
        for (final CostPart part : ability.getPayCosts().getCostParts()) {
            final boolean own = part instanceof CostTap || part instanceof CostPartMana || part instanceof CostPayLife
                    || (part instanceof CostSacrifice || part instanceof CostExile || part instanceof CostRemoveCounter) && part.payCostFromSource();
            if (!own) {
                return false;
            }
        }
        return true;
    }

    // whether using up a filter can change what the source makes (Tolarian Academy, Mox Opal)
    private static boolean dependsOnTheBoard(final Use use) {
        return use.part != use.ability.getManaPart() || use.ability.getMapParams().entrySet().stream().anyMatch(param ->
                param.getKey().equals("Amount") && !param.getValue().chars().allMatch(Character::isDigit)
                        || param.getKey().startsWith("Activation") || param.getKey().startsWith("IsPresent")
                        || param.getKey().startsWith("CheckSVar") || param.getKey().startsWith("Condition"));
    }

    List<SpellAbility> abilities() {
        final List<SpellAbility> all = new ArrayList<>();
        sources.forEach(use -> all.add(use.ability));
        filters.forEach(use -> all.add(use.ability));
        return all;
    }

    /** Whether the payment can be made as planned, whichever mana the pool gives for each filter. */
    boolean canBeFollowed() {
        if (!followable || sources.size() > MAX_SOURCES || filters.size() > MAX_FILTERS) {
            return false;
        }
        final int owed = player.getLifeOwed() + 2 * symbolsForLife.size();
        final int lifeCosts = sources.stream().mapToInt(Use::lifeCost).sum() + filters.stream().mapToInt(Use::lifeCost).sum();
        final int damage = sources.stream().mapToInt(Use::damage).sum() + filters.stream().mapToInt(Use::damage).sum();
        // every life cost has to be paid before the damage leaves too little for it, and owed life survives the damage
        lifeIsTight = player.getLife() < owed + lifeCosts + damage;
        if (lifeIsTight && (owed > 0 || player.getLife() < lifeCosts || filters.stream().anyMatch(use -> use.lifeCost > 0))) {
            return false;
        }
        tries = 0;
        return works(pool(), sources, filters);
    }

    private List<Mana> pool() {
        final List<Mana> pool = new ArrayList<>();
        player.getManaPool().forEach(pool::add);
        return pool;
    }

    private boolean works(final List<Mana> pool, final List<Use> sourcesLeft, final List<Use> filtersLeft) {
        if (filtersLeft.isEmpty()) {
            final List<Mana> all = new ArrayList<>(pool);
            sourcesLeft.forEach(use -> all.addAll(use.mana));
            return paysTheCost(all);
        }
        return nextMove(pool, sourcesLeft, filtersLeft) != null;
    }

    private Move nextMove(final List<Mana> pool, final List<Use> sourcesLeft, final List<Use> filtersLeft) {
        final int all = (1 << sourcesLeft.size()) - 1;
        // everything at once if that works, else as few sources as it takes
        final List<Integer> choices = new ArrayList<>(List.of(all));
        if (!lifeIsTight) {
            for (int choice = 0; choice < all; choice++) {
                choices.add(choice);
            }
            choices.subList(1, choices.size()).sort(Comparator.comparingInt(Integer::bitCount));
        }
        for (final int choice : choices) {
            final List<Mana> floating = new ArrayList<>(pool);
            final List<Use> now = new ArrayList<>();
            final List<Use> later = new ArrayList<>();
            for (int i = 0; i < sourcesLeft.size(); i++) {
                final Use use = sourcesLeft.get(i);
                if ((choice & 1 << i) != 0) {
                    now.add(use);
                    floating.addAll(use.mana);
                } else {
                    later.add(use);
                }
            }
            if (later.stream().anyMatch(FixerPayment::dependsOnTheBoard)) {
                continue;
            }
            for (final Use filter : filtersLeft) {
                if (++tries > MAX_TRIES) {
                    return null;
                }
                final List<Use> otherFilters = new ArrayList<>(filtersLeft);
                otherFilters.remove(filter);
                if (alwaysPays(new ManaCostBeingPaid(filter.activation), filter.ability, floating, left -> {
                    final List<Mana> next = new ArrayList<>(left);
                    next.addAll(filter.mana);
                    return works(next, later, otherFilters);
                })) {
                    return new Move(now, filter);
                }
            }
        }
        return null;
    }

    /** Whether the filter's cost is paid and the rest works, whichever fitting mana goes to it. */
    private boolean alwaysPays(final ManaCostBeingPaid activation, final SpellAbility filter, final List<Mana> floating,
            final Predicate<List<Mana>> rest) {
        if (activation.isPaid()) {
            return rest.test(floating);
        }
        final ManaPool rules = player.getManaPool();
        final Set<String> seen = new HashSet<>();
        for (final Mana mana : floating) {
            if (!mana.meetsManaRestrictions(filter) || !activation.isNeeded(mana, rules)
                    || !seen.add(mana.getColor() + " " + mana.isSnow() + (mana.isRestricted() ? mana.getSourceCard().getId() : ""))) {
                continue;
            }
            final ManaCostBeingPaid restOfActivation = new ManaCostBeingPaid(activation);
            restOfActivation.payMana(mana, rules);
            final List<Mana> left = new ArrayList<>(floating);
            left.removeIf(other -> other == mana);
            if (!alwaysPays(restOfActivation, filter, left, rest)) {
                return false;
            }
        }
        return !seen.isEmpty();
    }

    // takes the mana in the order payTheCost does
    private boolean paysTheCost(final List<Mana> floating) {
        final ManaCostBeingPaid toPay = new ManaCostBeingPaid(cost);
        symbolsForLife.forEach(symbol -> toPay.decreaseShard(symbol, 1));
        final ManaPool rules = player.getManaPool();
        final List<Mana> left = new ArrayList<>(floating);
        boolean paid = true;
        while (paid && !toPay.isPaid()) {
            paid = false;
            for (final byte color : ManaAtom.MANATYPES) {
                final Mana mana = left.stream().filter(m -> m.getColor() == color && m.meetsManaRestrictions(paidFor)
                        && paidFor.allowsPayingWithShard(m.getSourceCard(), color)).findFirst().orElse(null);
                if (mana != null && toPay.isNeeded(mana, rules)) {
                    toPay.payMana(mana, rules);
                    left.removeIf(other -> other == mana);
                    paid = true;
                    break;
                }
            }
        }
        return toPay.isPaid();
    }

    /** Activates the planned abilities and pays {@code toPay}. The life for symbols is owed, for the caller to settle. */
    boolean pay(final ManaCostBeingPaid toPay, final boolean effect, final List<ManaCostShard> owedSymbols) {
        for (final ManaCostShard symbol : symbolsForLife) {
            toPay.decreaseShard(symbol, 1);
            owedSymbols.add(symbol);
            player.addLifeOwed(2);
        }
        // a filter's own payment leaves these alone
        abilities().forEach(ability -> AiCardMemory.rememberCard(player, ability.getHostCard(), AiCardMemory.MemorySet.PAYS_TAP_COST));
        List<Use> sourcesLeft = new ArrayList<>(sources);
        final List<Use> filtersLeft = new ArrayList<>(filters);
        while (!filtersLeft.isEmpty()) {
            // looked for again after each filter, since the pool chose what it gave for it
            tries = 0;
            final Move move = nextMove(pool(), sourcesLeft, filtersLeft);
            if (move == null || !activateAll(move.sources, effect) || !activate(move.filter, effect)) {
                return false;
            }
            sourcesLeft = new ArrayList<>(sourcesLeft);
            sourcesLeft.removeAll(move.sources);
            filtersLeft.remove(move.filter);
        }
        return activateAll(sourcesLeft, effect) && payTheCost(toPay);
    }

    private boolean activateAll(final List<Use> uses, final boolean effect) {
        final List<Use> ordered = new ArrayList<>(uses);
        ordered.sort(Comparator.comparingInt(use -> use.lifeCost > 0 ? 0 : 1));
        for (final Use use : ordered) {
            if (!activate(use, effect)) {
                return false;
            }
        }
        return true;
    }

    private boolean activate(final Use use, final boolean effect) {
        final SpellAbility ability = use.ability;
        ability.setActivatingPlayer(player);
        use.part.setExpressChoice(use.choice);
        ability.setXManaCostPaid(use.x);
        if (!new CostPayment(ability.getPayCosts(), ability).payComputerCosts(new AiCostDecision(player, ability, effect, true))) {
            return false;
        }
        final Runnable resolve = () -> player.getGame().getStack().addAndUnfreeze(ability);
        if (player.getController() instanceof PlayerControllerAi payer) {
            payer.runPayingShard(use.shard, resolve);
        } else {
            resolve.run();
        }
        return true;
    }

    private boolean payTheCost(final ManaCostBeingPaid toPay) {
        final ManaPool pool = player.getManaPool();
        boolean paid = true;
        while (paid && !toPay.isPaid()) {
            paid = false;
            for (final byte color : ManaAtom.MANATYPES) {
                if (pool.tryPayCostWithColor(color, paidFor, toPay, paidFor.getPayingMana())) {
                    paid = true;
                    break;
                }
            }
        }
        return toPay.isPaid();
    }
}
