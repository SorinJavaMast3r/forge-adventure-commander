package forge.adventure.util;

import com.google.common.collect.Iterables;
import forge.StaticData;
import forge.adventure.data.EnemyData;
import forge.card.CardAiHints;
import forge.card.CardEdition;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.CardType;
import forge.card.ColorSet;
import forge.card.DeckHints;
import forge.card.MagicColor;
import forge.card.mana.ManaCostShard;
import forge.deck.CardPool;
import forge.deck.CommanderBracketCalculator;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.item.PaperCard;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * Turns the deck of an Adventure enemy into a legal Commander deck (fork feature, see {@link GroupBattle}).
 * The deck keeps its theme: one of each of its cards, a commander that suits them, and cards alike up to one hundred,
 * with the original's mana curve, kinds of cards and rarities. How much mana, removal and card draw it gets, and how
 * strong it may be, depends on the {@link Tier} of the enemy, so Adventure's difficulty curve stays.
 * The same enemy with the same deck always gets the same result.
 */
public final class RivalCommanderDeck {
    private static final DeckFormat FORMAT = DeckFormat.Commander;
    private static final int LANDS = 37;
    /** A creature type is a theme of the deck from this share of its creatures on. */
    private static final float THEME_SHARE = 0.2f;
    private static final int TOP_MANA_VALUE = 6;

    /** How strong an enemy is: the quality of its commander and of the cards that complete its deck. */
    public enum Tier {
        NOVICE(2, 3, 2, 62, 6, 2, -0.15f),
        REGULAR(4, 6, 4, 13, 10, 2, 0.1f),
        VETERAN(6, 10, 5, 9, 13, 3, 0.45f),
        BOSS(8, 14, 6, 7, 16, 4, 0.8f);

        private final int ramp, removal, draw, expensive, duals, maxBracket;
        /** How much the quality of a card counts: being a staple, with many printings, and a creature worth its mana. */
        private final float quality;

        Tier(int ramp, int removal, int draw, int expensive, int duals, int maxBracket, float quality) {
            this.ramp = ramp;
            this.removal = removal;
            this.draw = draw;
            this.expensive = expensive;
            this.duals = duals;
            this.maxBracket = maxBracket;
            this.quality = quality;
        }

        /** Adventure's own measures: when an enemy starts to appear, its life and whether it is a boss. */
        public static Tier of(EnemyData enemy) {
            if (enemy.boss || enemy.life >= 40)
                return BOSS;
            if (enemy.life >= 25 || enemy.difficulty >= 2)
                return VETERAN;
            return enemy.life >= 15 || enemy.difficulty >= 1 ? REGULAR : NOVICE;
        }
    }

    private final Deck original;
    private final EnemyData enemy;
    private final Tier tier;
    private final long seed;
    private final Iterable<PaperCard> pool;
    /** The original's cards other than lands that can be played in Commander, with their copies. */
    private final Map<PaperCard, Integer> spells = new LinkedHashMap<>();
    private final Map<PaperCard, Integer> lands = new LinkedHashMap<>();
    private final Map<String, PaperCard> basics = new HashMap<>();
    private final Set<String> themes = new HashSet<>();

    private PaperCard commander;
    private ColorSet identity;
    private final Map<PaperCard, Integer> chosen = new LinkedHashMap<>();
    private final Set<String> usedNames = new HashSet<>();

    private RivalCommanderDeck(Deck original, EnemyData enemy, Iterable<PaperCard> pool) {
        this.original = original;
        this.enemy = enemy;
        this.tier = Tier.of(enemy);
        this.pool = pool;
        long seed = enemy.getName().hashCode();
        for (Map.Entry<PaperCard, Integer> entry : original.getMain())
            seed += (long) entry.getKey().getName().hashCode() * entry.getValue(); // the order does not matter
        this.seed = seed;
    }

    /** From 0 to 1, and always the same for a card in this deck, whatever the order in which the cards are looked at. */
    private float luck(PaperCard card) {
        return new Random(seed * 31 + card.getName().hashCode()).nextFloat();
    }

    /**
     * @param pool the cards that may complete the deck, all of them playable by the AI
     * @return the original if it is already legal or if no legal deck can be made out of it
     */
    public static Deck of(Deck original, EnemyData enemy, Iterable<PaperCard> pool) {
        if (original == null || FORMAT.getDeckConformanceProblem(original) == null)
            return original;
        try {
            Deck deck = new RivalCommanderDeck(original, enemy, pool).build();
            String problem = deck == null ? "no commander fits" : FORMAT.getDeckConformanceProblem(deck);
            if (problem == null)
                return deck;
            System.err.println("No Commander deck for " + enemy.getName() + ": " + problem);
        } catch (RuntimeException e) { // a fight with the original deck is better than no fight
            e.printStackTrace();
        }
        return original;
    }

    private Deck build() {
        readOriginal();
        commander = chooseCommander();
        if (commander == null)
            return null;
        identity = commander.getRules().getColorIdentity();
        usedNames.add(commander.getName());

        int wanted = FORMAT.getMainRange().getMinimum() - LANDS;
        addOriginalSpells(wanted);
        addSimilarSpells(wanted);
        Deck deck = new Deck(original.getName());
        deck.getOrCreate(DeckSection.Commander).add(commander);
        addLands();
        chosen.forEach(deck.getMain()::add);
        return deck;
    }

    private void readOriginal() {
        Map<String, Integer> types = new HashMap<>();
        int creatures = 0;
        CardPool cards = new CardPool(original.getMain());
        if (original.has(DeckSection.Commander))
            cards.addAll(original.get(DeckSection.Commander));
        for (Map.Entry<PaperCard, Integer> entry : cards) {
            PaperCard card = entry.getKey();
            CardType type = card.getRules().getType();
            if (type.isBasicLand())
                basics.putIfAbsent(card.getName(), card);
            if (type.isBasicLand() || card.getRules().isCustom() || !isLegal(card))
                continue;
            (type.isLand() ? lands : spells).merge(card, entry.getValue(), Integer::sum);
            if (type.isCreature()) {
                creatures += entry.getValue();
                for (String creatureType : type.getCreatureTypes())
                    types.merge(creatureType, entry.getValue(), Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> type : types.entrySet()) {
            if (type.getValue() >= Math.max(3, creatures * THEME_SHARE))
                themes.add(type.getKey());
        }
    }

    /** Legal in Commander, and in a deck of paper cards: neither digital only nor the digital version of a card. */
    private static boolean isLegal(PaperCard card) {
        return FORMAT.isLegalCard(card) && !card.getName().startsWith("A-") && !card.isRebalanced()
                && (!isDigitalPrint(card) || !StaticData.instance().getCommonCards().getAllCards(card).stream()
                .allMatch(RivalCommanderDeck::isDigitalPrint));
    }

    private static boolean isDigitalPrint(PaperCard card) {
        CardEdition edition = StaticData.instance().getCardEdition(card.getEdition());
        return edition != null && edition.getType() == CardEdition.Type.ONLINE;
    }

    private static boolean fits(PaperCard card, ColorSet identity) {
        return card.getRules().getColorIdentity().hasNoColorsExcept(identity);
    }

    private PaperCard chooseCommander() {
        int total = 0;
        byte originalColors = 0;
        Map<Byte, Integer> copiesByIdentity = new HashMap<>();
        for (Map.Entry<PaperCard, Integer> spell : spells.entrySet()) {
            byte colors = spell.getKey().getRules().getColorIdentity().getColor();
            copiesByIdentity.merge(colors, spell.getValue(), Integer::sum);
            originalColors |= colors;
            total += spell.getValue();
        }
        for (PaperCard basic : basics.values())
            originalColors |= basic.getRules().getColorIdentity().getColor();

        Set<PaperCard> legends = new LinkedHashSet<>();
        for (PaperCard card : Iterables.concat(spells.keySet(), pool)) {
            CardType type = card.getRules().getType();
            if (type.isLegendary() && type.isCreature())
                legends.add(card);
        }
        Map<PaperCard, Float> scores = new HashMap<>();
        for (PaperCard card : legends) {
            CardRules rules = card.getRules();
            if (!FORMAT.isLegalCommander(rules)
                    || CardAiHints.isRemovedFromAiDecks(rules) || !isLegal(card))
                continue;
            byte colors = rules.getColorIdentity().getColor();
            int playable = 0;
            for (Map.Entry<Byte, Integer> copies : copiesByIdentity.entrySet()) {
                if ((copies.getKey() & ~colors) == 0)
                    playable += copies.getValue();
            }
            float score = 30f * playable / Math.max(1, total);
            score -= 4 * Integer.bitCount(colors & ~originalColors & 0xFF);
            scores.put(card, score + commanderScore(card));
        }
        return scores.keySet().stream().sorted(Comparator.comparing(card -> -scores.get(card)))
                .filter(this::isWithinBracket).findFirst().orElse(null);
    }

    private float commanderScore(PaperCard card) {
        CardRules rules = card.getRules();
        float score = 1.5f * luck(card);
        Integer copies = spells.get(card);
        if (copies != null)
            score += 3 + copies;
        if (isNamedAfter(card, enemy))
            score += 12;
        else if (copies == null && isFromAnotherUniverse(card))
            score -= 8;
        if (rules.getType().getCreatureTypes().stream().anyMatch(themes::contains))
            score += 3;
        if (mentionsTheme(rules))
            score += 2;
        if (rules.getAiHints().getRemRandomDecks())
            score -= 2;
        boolean rare = isRare(card);
        switch (tier) {
            case NOVICE -> score -= card.getRarity() == CardRarity.MythicRare ? 6 : rare ? 4 : 0;
            case REGULAR -> score -= card.getRarity() == CardRarity.MythicRare ? 3 : rare ? 1 : 0;
            case VETERAN -> score += rare ? 1 : 0;
            case BOSS -> score += card.getRarity() == CardRarity.MythicRare ? 3 : rare ? 2 : 0;
        }
        //a commander that costs too much hardly ever shows up in the early game
        score -= Math.max(0, rules.getManaCost().getCMC() - (tier == Tier.BOSS ? 7 : 5));
        return score;
    }

    private static boolean isNamedAfter(PaperCard card, EnemyData enemy) {
        String name = card.getName();
        return name.equals(enemy.getName()) || name.startsWith(enemy.getName() + " ") || name.startsWith(enemy.getName() + ",");
    }

    /** Captain America leading the knights of Shandalar looks odd, so cards of Magic's own worlds go first. */
    private static boolean isFromAnotherUniverse(PaperCard card) {
        return hasForeignPrint(card) && StaticData.instance().getCommonCards().getAllCards(card).stream()
                .allMatch(RivalCommanderDeck::hasForeignPrint);
    }

    private static boolean hasForeignPrint(PaperCard card) {
        CardEdition edition = StaticData.instance().getCardEdition(card.getEdition());
        return edition != null && edition.hasTag("UniversesBeyond", card.getCollectorNumber());
    }

    private static boolean isRare(PaperCard card) {
        return card.getRarity() == CardRarity.Rare || card.getRarity() == CardRarity.MythicRare
                || card.getRarity() == CardRarity.Special;
    }

    private boolean mentionsTheme(CardRules rules) {
        String text = rules.getOracleText();
        return text != null && themes.stream().anyMatch(text::contains);
    }

    private void addOriginalSpells(int wanted) {
        List<PaperCard> cards = new ArrayList<>(spells.keySet());
        cards.removeIf(card -> !fits(card, identity));
        cards.sort(Comparator.comparing((PaperCard card) -> -spells.get(card)).thenComparing(this::luck));
        int left = wanted;
        for (PaperCard card : cards) {
            if (left <= 0)
                return;
            int copies = Math.min(left, Math.min(FORMAT.getMaxCardCopies(card), spells.get(card)));
            left -= choose(card, copies) ? copies : 0;
        }
    }

    /** Adds a card, unless it is already in the deck or makes it too strong for the enemy. */
    private boolean choose(PaperCard card, int copies) {
        if (isExpensive(card) && chosen.entrySet().stream().filter(other -> isExpensive(other.getKey()))
                .mapToInt(Map.Entry::getValue).sum() + copies > tier.expensive)
            return false;
        if (!usedNames.add(card.getName()))
            return false;
        chosen.put(card, copies);
        if (isWithinBracket(commander))
            return true;
        chosen.remove(card);
        return false;
    }

    private static boolean isExpensive(PaperCard card) {
        return card.getRules().getManaCost().getCMC() >= TOP_MANA_VALUE;
    }

    private int countChosen() {
        return chosen.values().stream().mapToInt(Integer::intValue).sum();
    }

    private boolean isWithinBracket(PaperCard commander) {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        names.addAll(CommanderBracketCalculator.getCardNames(commander));
        for (PaperCard card : chosen.keySet())
            names.addAll(CommanderBracketCalculator.getCardNames(card));
        return CommanderBracketCalculator.calculate(names).bracket() <= tier.maxBracket;
    }

    /** What the deck needs and has of a kind of card. */
    private enum Role { RAMP, REMOVAL, DRAW }

    private static Role role(CardRules rules) {
        String text = rules.getOracleText();
        if (text == null)
            return null;
        text = text.toLowerCase(Locale.ROOT);
        if (rules.getManaCost().getCMC() <= 4 && (text.contains("{t}: add ")
                || text.contains("search your library") && text.contains("land") && text.contains("onto the battlefield")))
            return Role.RAMP;
        if (text.contains("destroy target") || text.contains("exile target") || text.contains("destroy all")
                || text.contains("damage to any target") || text.contains("damage to target creature")
                || text.contains("target creature gets -") || text.contains("counter target spell"))
            return Role.REMOVAL;
        if (text.contains("draw a card") || text.contains("draw two cards") || text.contains("draw three cards"))
            return Role.DRAW;
        return null;
    }

    /** The kind of a card for the shape of the deck: creature or not, and its mana value. */
    private static int kind(CardRules rules) {
        int manaValue = Math.max(1, Math.min(TOP_MANA_VALUE, rules.getManaCost().getCMC()));
        return manaValue + (rules.getType().isCreature() ? 0 : TOP_MANA_VALUE);
    }

    private static final class Candidate {
        private final PaperCard card;
        private final Role role;
        private final int kind;
        private final boolean rare;
        private final float score;

        private Candidate(PaperCard card, Role role, float score) {
            this.card = card;
            this.role = role;
            this.kind = kind(card.getRules());
            this.rare = isRare(card);
            this.score = score;
        }
    }

    private void addSimilarSpells(int wanted) {
        int left = wanted - countChosen();
        if (left <= 0)
            return;
        //the shape of the original, scaled to the size of the new deck
        float[] shape = new float[TOP_MANA_VALUE * 2 + 1];
        float rares = 0;
        int total = 0;
        for (Map.Entry<PaperCard, Integer> spell : spells.entrySet()) {
            int copies = spell.getValue();
            shape[kind(spell.getKey().getRules())] += copies;
            rares += isRare(spell.getKey()) ? copies : 0;
            total += copies;
        }
        for (int i = 0; i < shape.length; i++)
            shape[i] *= (float) wanted / Math.max(1, total);
        rares *= (float) wanted / Math.max(1, total);
        Map<Role, Integer> roles = new HashMap<>();
        roles.put(Role.RAMP, tier.ramp);
        roles.put(Role.REMOVAL, tier.removal);
        roles.put(Role.DRAW, tier.draw);
        for (Map.Entry<PaperCard, Integer> card : chosen.entrySet()) {
            CardRules rules = card.getKey().getRules();
            shape[kind(rules)] -= card.getValue();
            rares -= isRare(card.getKey()) ? card.getValue() : 0;
            Role role = role(rules);
            if (role != null)
                roles.merge(role, -card.getValue(), Integer::sum);
        }

        List<Candidate> candidates = candidates();
        while (left > 0 && !candidates.isEmpty()) {
            Candidate best = null;
            float bestScore = Float.NEGATIVE_INFINITY;
            float rareShare = rares / left;
            for (Candidate candidate : candidates) {
                float score = candidate.score + Math.max(-2, Math.min(3, shape[candidate.kind]));
                score += 3 * (candidate.rare ? rareShare - 0.5f : 0.5f - rareShare);
                if (candidate.role != null && roles.get(candidate.role) > 0)
                    score += 5;
                if (score > bestScore) {
                    best = candidate;
                    bestScore = score;
                }
            }
            candidates.remove(best);
            if (!choose(best.card, 1))
                continue;
            left--;
            shape[best.kind]--;
            rares -= best.rare ? 1 : 0;
            if (best.role != null)
                roles.merge(best.role, -1, Integer::sum);
        }
    }

    private List<Candidate> candidates() {
        List<PaperCard> base = new ArrayList<>(chosen.keySet());
        List<Candidate> result = new ArrayList<>();
        for (PaperCard card : pool) {
            CardRules rules = card.getRules();
            CardType type = rules.getType();
            if (!fits(card, identity) || type.isLand() || rules.isVariant() || usedNames.contains(card.getName())
                    || rules.getManaCost().isNoCost() || CardAiHints.isRemovedFromRandomDecks(rules) || !isLegal(card))
                continue;
            float score = 2f * luck(card);
            if (type.isCreature()) {
                if (type.getCreatureTypes().stream().anyMatch(themes::contains))
                    score += 3;
                else if (type.hasSubtype("Wall"))
                    score -= 2;
            }
            if (mentionsTheme(rules))
                score += 1.5f;
            if (caresAboutOtherTypes(rules))
                score -= 4;
            if (isFromAnotherUniverse(card))
                score -= 3;
            score += hintScore(rules.getAiHints().getDeckNeeds(), base, -6);
            score += hintScore(rules.getAiHints().getDeckHints(), base, -1);
            Role role = role(rules);
            score += tier.quality * quality(card);
            if (rules.getColorIdentity().isColorless() && !identity.isColorless() && role != Role.RAMP)
                score -= 2.5f; // otherwise the artifacts that fit in any deck end up in all of them
            result.add(new Candidate(card, role, score));
        }
        return result;
    }

    private static float quality(PaperCard card) {
        CardRules rules = card.getRules();
        float quality = Math.min(8, StaticData.instance().getCommonCards().getAllCards(card).size());
        if (rules.getType().isCreature()) {
            float body = (rules.getIntPower() + rules.getIntToughness()) / 2f - rules.getManaCost().getCMC();
            quality += 3 * Math.max(-2, Math.min(2, body));
        }
        return quality;
    }

    /** Such as a lord of Merfolk in a deck of Wizards. */
    private boolean caresAboutOtherTypes(CardRules rules) {
        String text = rules.getOracleText();
        if (text == null || themes.stream().anyMatch(text::contains))
            return false;
        for (String type : rules.getType().getCreatureTypes()) {
            if (text.contains(type + "s ") || text.contains("another " + type) || text.contains("other " + type))
                return true;
        }
        return false;
    }

    private static float hintScore(DeckHints hints, List<PaperCard> base, float missing) {
        if (hints == null || !hints.isValid())
            return 0;
        int matches = 0;
        for (PaperCard ignored : hints.filter(base))
            matches++;
        return matches >= 4 ? 2 : matches >= 2 ? 0 : missing;
    }

    private void addLands() {
        int colors = identity.countColors();
        List<PaperCard> nonbasic = new ArrayList<>(lands.keySet());
        nonbasic.removeIf(card -> !fits(card, identity));
        nonbasic.sort(Comparator.comparing((PaperCard card) -> -lands.get(card)).thenComparing(this::luck));
        int left = FORMAT.getMainRange().getMinimum() - countChosen();
        int duals = colors < 2 ? 0 : tier.duals + 3 * (colors - 2);
        int most = Math.min(left, colors < 2 ? 10 : Math.max(12, duals + 4));
        int added = 0;
        for (PaperCard card : nonbasic) {
            if (added >= most)
                break;
            if (!choose(card, 1))
                continue;
            added++;
            duals -= isDual(card) ? 1 : 0;
        }
        if (duals > 0) {
            List<PaperCard> others = new ArrayList<>();
            for (PaperCard card : pool) {
                if (isDual(card) && fits(card, identity) && !usedNames.contains(card.getName())
                        && !CardAiHints.isRemovedFromRandomDecks(card.getRules()) && isLegal(card))
                    others.add(card);
            }
            //with more than two colors, lands for three of them go first; the strong also avoid those that enter tapped
            others.sort(Comparator.comparing((PaperCard card) -> isStrong() && entersTapped(card))
                    .thenComparing(card -> -card.getRules().getColorIdentity().countColors()).thenComparing(this::luck));
            for (PaperCard card : others) {
                if (duals <= 0 || added >= most)
                    break;
                if (!choose(card, 1))
                    continue;
                added++;
                duals--;
            }
        }
        addBasics(left - added);
    }

    private boolean isStrong() {
        return tier.compareTo(Tier.VETERAN) >= 0;
    }

    private static boolean entersTapped(PaperCard card) {
        String text = card.getRules().getOracleText();
        return text != null && (text.contains("enters tapped.") || text.contains("enters the battlefield tapped."));
    }

    private static boolean isDual(PaperCard card) {
        CardRules rules = card.getRules();
        return rules.getType().isLand() && !rules.getType().isBasicLand() && rules.getColorIdentity().countColors() > 1;
    }

    private void addBasics(int count) {
        if (identity.isColorless()) {
            chosen.put(basic("Wastes"), count);
            return;
        }
        int[] symbols = new int[MagicColor.WUBRG.length];
        int total = 0;
        for (int i = 0; i < symbols.length; i++) {
            byte color = MagicColor.WUBRG[i];
            if (!identity.hasAnyColor(color))
                continue;
            symbols[i] = 3; // the commander needs every color, even those its deck hardly uses
            for (Map.Entry<PaperCard, Integer> card : chosen.entrySet())
                symbols[i] += card.getValue() * card.getKey().getRules().getManaCost().getShardCount(ManaCostShard.valueOf(color));
            total += symbols[i];
        }
        int left = count;
        Map<PaperCard, Integer> basicLands = new LinkedHashMap<>();
        for (int i = 0; i < symbols.length && total > 0; i++) {
            int share = Math.round((float) left * symbols[i] / total); // of what is left, so that the sum is exact
            if (share > 0)
                basicLands.put(basic(MagicColor.Constant.BASIC_LANDS.get(i)), share);
            left -= share;
            total -= symbols[i];
        }
        chosen.putAll(basicLands);
    }

    private PaperCard basic(String name) {
        PaperCard same = basics.get(name);
        if (same == null)
            same = basics.get("Snow-Covered " + name);
        return same != null ? same : StaticData.instance().getCommonCards().getCard(name);
    }
}
