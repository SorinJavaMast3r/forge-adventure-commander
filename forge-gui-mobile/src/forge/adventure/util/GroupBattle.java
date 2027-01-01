package forge.adventure.util;

import com.badlogic.gdx.utils.Array;
import forge.Forge;
import forge.adventure.character.EnemySprite;
import forge.adventure.data.BiomeData;
import forge.adventure.data.EnemyData;
import forge.adventure.data.WorldData;
import forge.util.Aggregates;
import forge.util.MyRandom;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Multiplayer battles for Adventure's Commander modes (fork feature, kept in one place so upstream merges stay easy).
 * Regular fights are free-for-all against up to three enemies. Boss fights are two against two: the player and a hero
 * against the boss and a minion.
 */
public final class GroupBattle {
    public static final int MAX_OPPONENTS = 3;
    /** Chance of a group of one and of two; the rest are groups of three. */
    private static final float CHANCE_ONE = 0.15f;
    private static final float CHANCE_TWO = 0.35f;
    /** Chance that a dungeon enemy is joined by two rivals instead of one. */
    private static final float CHANCE_TWO_RIVALS = 0.65f;
    /** A helper is drawn at random among this many best matches, so bosses do not always bring the same one. */
    private static final int BEST_MATCHES = 8;

    /** Weaker characters, such as farmers and apprentices, are no help against a boss. */
    private static final int HERO_MIN_LIFE = 18;

    private static final Set<String> HERO_TAGS = Set.of("Human", "Holy", "Knight", "Soldier", "Angel");
    private static final Set<String> VILLAIN_TAGS = Set.of("Evil", "Undead", "Demon", "Unholy", "Boss", "Phyrexian",
            "Vampire", "Zombie", "Devil", "Criminal", "Bandit", "Cultist", "Monster");
    /** Tags too common to tell that two enemies belong together. */
    private static final Set<String> GENERIC_TAGS = Set.of("Boss", "Humanoid", "Intelligent", "Leader");

    public enum Role { PRIMARY, RIVAL, MINION, HERO }

    /** Somebody who joins the fight next to the enemy the player ran into. */
    public record Helper(EnemySprite sprite, Role role) { }

    /** One AI seat of the match. Index is the position in the sprite's nextEnemy chain. */
    public record Seat(EnemySprite sprite, EnemyData data, int index, Role role, int team) {
        public boolean isHero() { return role == Role.HERO; }
        public boolean isPrimary() { return role == Role.PRIMARY; }
    }

    private GroupBattle() { }

    /** What a player gets for a beaten rival after losing the battle: half the cards, gold and shards, and nothing unique. */
    public static Array<Reward> partOf(Array<Reward> loot) {
        Array<Reward> cards = new Array<>();
        Array<Reward> part = new Array<>();
        for (int i = 0; i < loot.size; i++) {
            Reward reward = loot.get(i);
            int half = reward.getCount() / 2;
            if (reward.getType() == Reward.Type.Card)
                cards.add(reward);
            else if (half > 0 && (reward.getType() == Reward.Type.Gold || reward.getType() == Reward.Type.Shards))
                part.add(new Reward(reward.getType(), half));
        }
        cards.shuffle();
        cards.truncate((cards.size + 1) / 2);
        cards.addAll(part);
        return cards;
    }

    public static boolean isEnabled() {
        return Current.player().isCommanderMode();
    }

    public static int rollGroupSize() {
        return groupSize(MyRandom.getRandom().nextFloat());
    }

    static int groupSize(float roll) {
        if (roll < CHANCE_ONE)
            return 1;
        return roll < CHANCE_ONE + CHANCE_TWO ? 2 : MAX_OPPONENTS;
    }

    /**
     * The AI seats of a match: the enemy, its helpers and then its own nextEnemy chain.
     * @param freeForAll splits up enemies that the data puts on one team, so nobody has to fight three against one.
     *                   Without it and without helpers, the chain is played exactly as upstream does.
     */
    public static List<Seat> seats(EnemySprite enemy, List<Helper> helpers, boolean freeForAll) {
        List<Seat> seats = new ArrayList<>();
        boolean grouped = freeForAll || !helpers.isEmpty();
        boolean teams = helpers.stream().anyMatch(h -> h.role() == Role.HERO);
        seats.add(new Seat(enemy, enemy.getData(), 0, Role.PRIMARY, grouped ? 1 : enemy.getData().teamNumber));
        for (Helper helper : helpers) {
            int team = helper.role() == Role.HERO ? 0 : teams ? 1 : seats.size() + 1; // the player is team 0
            seats.add(new Seat(helper.sprite(), helper.sprite().getData(), 0, helper.role(), team));
        }
        int limit = grouped ? MAX_OPPONENTS : 8;
        int index = 1;
        for (EnemyData next = enemy.getData().nextEnemy; next != null && seats.size() < limit; next = next.nextEnemy) {
            int team = !grouped ? next.teamNumber : teams ? 1 : seats.size() + 1;
            seats.add(new Seat(enemy, next, index++, Role.PRIMARY, team));
        }
        return seats;
    }

    /** The helpers of a fight on the world map: the nearest enemies in sight, or a hero and a minion against a boss. */
    public static List<Helper> forWorld(EnemySprite enemy, List<EnemySprite> inSight) {
        if (!isEnabled())
            return Collections.emptyList();
        if (enemy.getData().boss)
            return forBoss(enemy);
        List<Helper> helpers = new ArrayList<>();
        inSight.stream()
                .filter(other -> other != enemy && !other.getData().boss)
                .sorted(Comparator.comparingDouble(other -> other.pos().dst2(enemy.pos())))
                .limit(MAX_OPPONENTS - 1)
                .forEach(other -> helpers.add(new Helper(other, Role.RIVAL)));
        return helpers;
    }

    /** The helpers of a fight inside a map, where enemies are placed by hand, so the rivals are newcomers. */
    public static List<Helper> forMap(EnemySprite enemy, BiomeData biome) {
        if (!isEnabled())
            return Collections.emptyList();
        if (enemy.getData().boss)
            return forBoss(enemy);
        int count = MyRandom.getRandom().nextFloat() < CHANCE_TWO_RIVALS ? 2 : 1;
        List<Helper> helpers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            EnemyData rival = localRival(biome);
            if (rival == null)
                rival = similarTo(enemy.getData());
            if (rival != null)
                helpers.add(new Helper(new EnemySprite(rival), Role.RIVAL));
        }
        return helpers;
    }

    private static List<Helper> forBoss(EnemySprite boss) {
        List<Helper> helpers = new ArrayList<>();
        EnemyData hero = pickHero();
        EnemyData minion = similarTo(boss.getData());
        if (hero == null || minion == null)
            return helpers; // never leave the player alone against two
        EnemySprite heroSprite = new EnemySprite(hero);
        heroSprite.nameOverride = hero.getDisplayName() + " ("
                + Forge.getLocalizer().getMessageorUseDefault("lblAdventureAlly", "Aliado") + ")";
        helpers.add(new Helper(heroSprite, Role.HERO));
        helpers.add(new Helper(new EnemySprite(minion), Role.MINION));
        return helpers;
    }

    private static EnemyData localRival(BiomeData biome) {
        if (biome == null || biome.getEnemyList().isEmpty())
            return null;
        for (int i = 0; i < 10; i++) {
            EnemyData data = biome.getEnemy(1.0f);
            if (canJoin(data))
                return data;
        }
        return null;
    }

    private static EnemyData pickHero() {
        List<EnemyData> heroes = candidates(data -> data.life >= HERO_MIN_LIFE && isHeroic(data));
        return heroes.isEmpty() ? null : Aggregates.random(heroes);
    }

    static boolean isHeroic(EnemyData data) {
        List<String> tags = tags(data);
        return tags.stream().anyMatch(HERO_TAGS::contains) && tags.stream().noneMatch(VILLAIN_TAGS::contains)
                && !data.getName().startsWith("Corrupted") && !data.getName().startsWith("Fallen");
    }

    private static EnemyData similarTo(EnemyData leader) {
        List<EnemyData> others = candidates(data -> !data.getName().equals(leader.getName()));
        others.sort(Comparator.comparingInt((EnemyData data) -> similarity(leader, data)).reversed());
        return others.isEmpty() ? null : Aggregates.random(others.subList(0, Math.min(BEST_MATCHES, others.size())));
    }

    /** Shared colors count double, because they are what makes two decks alike; colors the leader lacks count against. */
    static int similarity(EnemyData leader, EnemyData other) {
        Set<Character> leaderColors = colors(leader);
        int score = 0;
        for (char color : colors(other))
            score += leaderColors.contains(color) ? 2 : -1;
        Set<String> shared = new HashSet<>(tags(leader));
        shared.retainAll(tags(other));
        shared.removeAll(GENERIC_TAGS);
        return score + shared.size();
    }

    private static List<EnemyData> candidates(Predicate<EnemyData> filter) {
        List<EnemyData> result = new ArrayList<>();
        for (EnemyData data : new Array.ArrayIterator<>(WorldData.getAllEnemies())) {
            if (canJoin(data) && filter.test(data))
                result.add(data);
        }
        return result;
    }

    private static boolean canJoin(EnemyData data) {
        return data != null && !data.boss && !data.copyPlayerDeck && data.nextEnemy == null
                && data.deck != null && data.deck.length > 0;
    }

    private static List<String> tags(EnemyData data) {
        //some enemies have null entries in their data
        return data.questTags == null ? Collections.emptyList() : Arrays.stream(data.questTags).filter(Objects::nonNull).collect(Collectors.toList());
    }

    private static Set<Character> colors(EnemyData data) {
        Set<Character> colors = new HashSet<>();
        if (data.colors != null) {
            for (char color : data.colors.toUpperCase(Locale.ROOT).toCharArray())
                colors.add(color);
        }
        return colors;
    }
}
