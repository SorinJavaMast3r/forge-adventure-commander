package forge.adventure.util;

import com.badlogic.gdx.utils.Array;
import forge.adventure.data.EnemyData;
import forge.adventure.data.ItemData;
import forge.item.PaperCard;
import org.testng.Assert;
import org.testng.annotations.Test;

public class GroupBattleTest {
    private static EnemyData enemy(String name, String colors, String... tags) {
        EnemyData data = new EnemyData();
        data.name = name;
        data.colors = colors;
        data.questTags = tags;
        return data;
    }

    @Test
    public void largerGroupsAreMoreLikely() {
        int[] count = new int[4];
        for (int i = 0; i < 1000; i++)
            count[GroupBattle.groupSize(i / 1000f)]++;
        Assert.assertEquals(count[0], 0);
        Assert.assertTrue(count[1] > 0);
        Assert.assertTrue(count[3] > count[2] && count[2] > count[1]);
    }

    @Test
    public void similarEnemiesShareColorsAndKind() {
        EnemyData boss = enemy("Lich", "UB", "Undead", "Boss", "Humanoid");
        int match = GroupBattle.similarity(boss, enemy("Ghoul", "ub", "Undead"));
        int sameColors = GroupBattle.similarity(boss, enemy("Thief", "UB", "Human"));
        int unrelated = GroupBattle.similarity(boss, enemy("Elf", "G", "Humanoid"));
        Assert.assertTrue(match > sameColors && sameColors > unrelated);
    }

    @Test
    public void villainsAreNoAdventurers() {
        Assert.assertTrue(GroupBattle.isAdventurer(enemy("Holy Paladin", "W", "Human", "Holy")));
        Assert.assertFalse(GroupBattle.isAdventurer(enemy("Cultist", "B", "Human", "Evil")));
        Assert.assertFalse(GroupBattle.isAdventurer(enemy("Corrupted Cleric", null, "Human")));
        Assert.assertFalse(GroupBattle.isAdventurer(enemy("Bear", "G", "Animal")));
        Assert.assertFalse(GroupBattle.isAdventurer(enemy("Nameless", "G", (String) null)));
    }

    @Test
    public void partOfTheLootIsHalfAndNothingUnique() {
        Array<Reward> loot = new Array<>();
        loot.add(new Reward((PaperCard) null), new Reward((PaperCard) null), new Reward((PaperCard) null));
        loot.add(new Reward(101), new Reward(Reward.Type.Shards, 1), new Reward(Reward.Type.Life, 2), new Reward(new ItemData()));
        Array<Reward> part = GroupBattle.partOf(loot);
        Assert.assertEquals(part.size, 3);
        Assert.assertEquals(part.get(0).getType(), Reward.Type.Card);
        Assert.assertEquals(part.get(1).getType(), Reward.Type.Card);
        Assert.assertEquals(part.get(2).getType(), Reward.Type.Gold);
        Assert.assertEquals(part.get(2).getCount(), 50);
    }
}
