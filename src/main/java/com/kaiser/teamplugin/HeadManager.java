package com.kaiser.teamplugin;

import com.destroystokyo.paper.profile.PlayerProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Skull;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

public class HeadManager {
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public record EnemyHeadInfo(
            UUID victimUuid,
            String victimName,
            String victimTeamName,
            TeamColor victimTeamColor,
            String killerName,
            String killerTeamName,
            TeamColor killerTeamColor,
            String timeStr
    ) {}

    private final NamespacedKey keyVictimUuid;
    private final NamespacedKey keyVictimName;
    private final NamespacedKey keyVictimTeamName;
    private final NamespacedKey keyVictimTeamColor;
    private final NamespacedKey keyKillerName;
    private final NamespacedKey keyKillerTeamName;
    private final NamespacedKey keyKillerTeamColor;
    private final NamespacedKey keyTime;

    public HeadManager(TeamPlugin plugin) {
        this.keyVictimUuid = new NamespacedKey(plugin, "enemy_head_victim_uuid");
        this.keyVictimName = new NamespacedKey(plugin, "enemy_head_victim_name");
        this.keyVictimTeamName = new NamespacedKey(plugin, "enemy_head_victim_team_name");
        this.keyVictimTeamColor = new NamespacedKey(plugin, "enemy_head_victim_team_color");
        this.keyKillerName = new NamespacedKey(plugin, "enemy_head_killer_name");
        this.keyKillerTeamName = new NamespacedKey(plugin, "enemy_head_killer_team_name");
        this.keyKillerTeamColor = new NamespacedKey(plugin, "enemy_head_killer_team_color");
        this.keyTime = new NamespacedKey(plugin, "enemy_head_time");
    }

    public ItemStack createEnemyHead(Player victim, TeamData victimTeam, Player killer, TeamData killerTeam) {
        String timeStr = LocalDateTime.now().format(TIME_FMT);
        EnemyHeadInfo info = new EnemyHeadInfo(
                victim.getUniqueId(),
                victim.getName(),
                victimTeam.getName(),
                victimTeam.getColor(),
                killer.getName(),
                killerTeam.getName(),
                killerTeam.getColor(),
                timeStr
        );
        return buildEnemyHeadItem(info, victim.getPlayerProfile());
    }

    public ItemStack buildEnemyHeadItem(EnemyHeadInfo info, PlayerProfile profile) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD, 1);
        if (head.getItemMeta() instanceof SkullMeta meta) {
            if (profile != null) {
                meta.setPlayerProfile(profile);
            } else {
                Player online = Bukkit.getPlayer(info.victimUuid());
                if (online != null) {
                    meta.setPlayerProfile(online.getPlayerProfile());
                } else {
                    meta.setPlayerProfile(Bukkit.createProfile(info.victimUuid(), info.victimName()));
                }
            }

            TeamColor vColor = info.victimTeamColor() != null ? info.victimTeamColor() : TeamColor.RED;
            TeamColor kColor = info.killerTeamColor() != null ? info.killerTeamColor() : TeamColor.WHITE;

            meta.displayName(
                    Component.text("[" + info.victimTeamName() + "] ", vColor.getColor())
                            .append(Component.text(info.victimName() + "의 머리", NamedTextColor.WHITE))
                            .decoration(TextDecoration.ITALIC, false)
            );
            meta.lore(List.of(
                    Component.text("• 소속 팀: ", NamedTextColor.GRAY)
                            .append(Component.text("[" + info.victimTeamName() + "]", vColor.getColor()))
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("• 처치자: ", NamedTextColor.GRAY)
                            .append(Component.text("[" + info.killerTeamName() + "] ", kColor.getColor()))
                            .append(Component.text(info.killerName(), NamedTextColor.WHITE))
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("• 처치 일시: " + info.timeStr(), NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("• 허공에 Shift+우클릭: 머리 소비 → 20초 만회 나침반 + 임시 ESP", NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false)
            ));

            writeInfoToPdc(meta.getPersistentDataContainer(), info);
            head.setItemMeta(meta);
        }
        return head;
    }

    public boolean isEnemyHead(ItemStack item) {
        if (item == null || item.getType() != Material.PLAYER_HEAD) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return false;
        return meta.getPersistentDataContainer().has(keyVictimUuid, PersistentDataType.STRING);
    }

    public EnemyHeadInfo readFromItem(ItemStack item) {
        if (!isEnemyHead(item)) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        return readInfoFromPdc(meta.getPersistentDataContainer());
    }

    public void copyItemToPlacedSkull(ItemStack item, BlockState placedState) {
        if (!(placedState instanceof Skull skull)) return;
        EnemyHeadInfo info = readFromItem(item);
        if (info == null) return;

        writeInfoToPdc(skull.getPersistentDataContainer(), info);
        if (item.getItemMeta() instanceof SkullMeta meta && meta.getPlayerProfile() != null) {
            skull.setPlayerProfile(meta.getPlayerProfile());
        }
        skull.update(true, false);
    }

    public boolean isEnemySkullBlock(BlockState state) {
        if (!(state instanceof Skull skull)) return false;
        return skull.getPersistentDataContainer().has(keyVictimUuid, PersistentDataType.STRING);
    }

    public ItemStack rebuildFromSkullBlock(BlockState state) {
        if (!(state instanceof Skull skull)) return null;
        EnemyHeadInfo info = readInfoFromPdc(skull.getPersistentDataContainer());
        if (info == null) return null;
        return buildEnemyHeadItem(info, skull.getPlayerProfile());
    }

    private void writeInfoToPdc(PersistentDataContainer pdc, EnemyHeadInfo info) {
        pdc.set(keyVictimUuid, PersistentDataType.STRING, info.victimUuid().toString());
        pdc.set(keyVictimName, PersistentDataType.STRING, info.victimName());
        pdc.set(keyVictimTeamName, PersistentDataType.STRING, info.victimTeamName());
        pdc.set(keyVictimTeamColor, PersistentDataType.STRING, info.victimTeamColor().name());
        pdc.set(keyKillerName, PersistentDataType.STRING, info.killerName());
        pdc.set(keyKillerTeamName, PersistentDataType.STRING, info.killerTeamName());
        pdc.set(keyKillerTeamColor, PersistentDataType.STRING, info.killerTeamColor().name());
        pdc.set(keyTime, PersistentDataType.STRING, info.timeStr());
    }

    private EnemyHeadInfo readInfoFromPdc(PersistentDataContainer pdc) {
        String uuidStr = pdc.get(keyVictimUuid, PersistentDataType.STRING);
        if (uuidStr == null) return null;
        UUID victimUuid;
        try {
            victimUuid = UUID.fromString(uuidStr);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        String victimName = pdc.getOrDefault(keyVictimName, PersistentDataType.STRING, "알수없음");
        String victimTeamName = pdc.getOrDefault(keyVictimTeamName, PersistentDataType.STRING, "적팀");
        TeamColor victimTeamColor = TeamColor.parse(pdc.get(keyVictimTeamColor, PersistentDataType.STRING));
        if (victimTeamColor == null) victimTeamColor = TeamColor.RED;

        String killerName = pdc.getOrDefault(keyKillerName, PersistentDataType.STRING, "알수없음");
        String killerTeamName = pdc.getOrDefault(keyKillerTeamName, PersistentDataType.STRING, "팀");
        TeamColor killerTeamColor = TeamColor.parse(pdc.get(keyKillerTeamColor, PersistentDataType.STRING));
        if (killerTeamColor == null) killerTeamColor = TeamColor.AQUA;

        String timeStr = pdc.getOrDefault(keyTime, PersistentDataType.STRING, "");
        return new EnemyHeadInfo(
                victimUuid, victimName, victimTeamName, victimTeamColor,
                killerName, killerTeamName, killerTeamColor, timeStr
        );
    }
}
