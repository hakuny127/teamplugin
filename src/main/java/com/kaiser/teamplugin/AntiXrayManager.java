package com.kaiser.teamplugin;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class AntiXrayManager {
    private static final String PAPER_BYPASS_PERM = "paper.antixray.bypass";
    private static final String OREBFUSCATOR_BYPASS_PERM = "orebfuscator.bypass";

    private static final Set<Material> REVEAL_MATERIALS = EnumSet.of(
            Material.DIAMOND_ORE,
            Material.DEEPSLATE_DIAMOND_ORE,
            Material.ANCIENT_DEBRIS,
            Material.EMERALD_ORE,
            Material.DEEPSLATE_EMERALD_ORE,
            Material.GOLD_ORE,
            Material.DEEPSLATE_GOLD_ORE,
            Material.NETHER_GOLD_ORE,
            Material.IRON_ORE,
            Material.DEEPSLATE_IRON_ORE,
            Material.LAPIS_ORE,
            Material.DEEPSLATE_LAPIS_ORE,
            Material.REDSTONE_ORE,
            Material.DEEPSLATE_REDSTONE_ORE,
            Material.COAL_ORE,
            Material.DEEPSLATE_COAL_ORE,
            Material.COPPER_ORE,
            Material.DEEPSLATE_COPPER_ORE,
            Material.NETHER_QUARTZ_ORE,
            Material.SPAWNER,
            Material.CHEST,
            Material.TRAPPED_CHEST,
            Material.BARREL
    );

    public record PaperAntiXrayStatus(
            boolean configExists,
            boolean enabled,
            boolean usePermission,
            int engineMode
    ) {}

    private final TeamPlugin plugin;
    private final Set<UUID> bypassEnabledOps = ConcurrentHashMap.newKeySet();
    private final Map<UUID, PermissionAttachment> attachments = new ConcurrentHashMap<>();

    private File dataFile;
    private FileConfiguration dataConfig;

    public AntiXrayManager(TeamPlugin plugin) {
        this.plugin = plugin;
        load();
        for (Player p : Bukkit.getOnlinePlayers()) {
            syncPlayerPermission(p);
        }
    }

    public void load() {
        dataFile = new File(plugin.getDataFolder(), "antixray_op.yml");
        if (!dataFile.exists()) {
            try {
                plugin.getDataFolder().mkdirs();
                dataFile.createNewFile();
            } catch (IOException e) {
                plugin.getLogger().warning("antixray_op.yml 생성 실패: " + e.getMessage());
            }
        }
        dataConfig = YamlConfiguration.loadConfiguration(dataFile);
        bypassEnabledOps.clear();
        for (String uuidStr : dataConfig.getStringList("bypass-ops")) {
            try {
                bypassEnabledOps.add(UUID.fromString(uuidStr));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    public void save() {
        if (dataConfig == null || dataFile == null) return;
        List<String> list = new ArrayList<>();
        for (UUID uuid : bypassEnabledOps) {
            list.add(uuid.toString());
        }
        dataConfig.set("bypass-ops", list);
        try {
            dataConfig.save(dataFile);
        } catch (IOException e) {
            plugin.getLogger().warning("antixray_op.yml 저장 실패: " + e.getMessage());
        }
    }

    public boolean isBypassEnabled(Player player) {
        return player != null && player.isOp() && bypassEnabledOps.contains(player.getUniqueId());
    }

    /**
     * OP 전용 Anti-Xray 해제 토글 (일반 유저에게는 절대 적용되지 않음)
     */
    public boolean toggleBypass(Player player) {
        if (player == null || !player.isOp()) return false;

        boolean nowEnabled;
        if (bypassEnabledOps.contains(player.getUniqueId())) {
            bypassEnabledOps.remove(player.getUniqueId());
            nowEnabled = false;
        } else {
            bypassEnabledOps.add(player.getUniqueId());
            nowEnabled = true;
        }

        save();
        syncPlayerPermission(player);
        refreshViewForOp(player);
        return nowEnabled;
    }

    /**
     * 플레이어 권한 첨부 동기화:
     * - OP + 해제 ON  -> paper.antixray.bypass = true (Paper/Purpur 네이티브 Anti-Xray 완전 우회)
     * - OP + 해제 OFF -> paper.antixray.bypass = false (OP도 일반 유저와 동일하게 Anti-Xray 적용)
     * - 일반 유저     -> 절대 부여하지 않으며, 혹시 목록에 남아있으면 즉시 제거
     */
    public void syncPlayerPermission(Player player) {
        if (player == null || !player.isOnline()) return;

        if (!player.isOp()) {
            if (bypassEnabledOps.remove(player.getUniqueId())) {
                save();
            }
            cleanupAttachment(player);
            return;
        }

        boolean enabled = bypassEnabledOps.contains(player.getUniqueId());
        PermissionAttachment att = attachments.computeIfAbsent(
                player.getUniqueId(),
                id -> player.addAttachment(plugin)
        );
        att.setPermission(PAPER_BYPASS_PERM, enabled);
        att.setPermission(OREBFUSCATOR_BYPASS_PERM, enabled);
        player.recalculatePermissions();
    }

    public void cleanupAttachment(Player player) {
        if (player == null) return;
        PermissionAttachment att = attachments.remove(player.getUniqueId());
        if (att != null) {
            try {
                player.removeAttachment(att);
                player.recalculatePermissions();
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    /**
     * 주기적 감사: 온라인 상태에서 /deop 된 유저가 Anti-Xray 우회 권한을 유지하지 못하도록 즉시 회수
     */
    public void auditOnlinePlayers() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean hasAtt = attachments.containsKey(p.getUniqueId());
            if (!p.isOp() && (hasAtt || bypassEnabledOps.contains(p.getUniqueId()))) {
                syncPlayerPermission(p);
                refreshChunksOnly(p);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void refreshChunksOnly(Player player) {
        if (player == null || !player.isOnline()) return;
        World world = player.getWorld();
        Chunk center = player.getLocation().getChunk();
        int cx = center.getX();
        int cz = center.getZ();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (world.isChunkLoaded(cx + dx, cz + dz)) {
                    world.refreshChunk(cx + dx, cz + dz);
                }
            }
        }
    }

    public void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            cleanupAttachment(p);
        }
        attachments.clear();
        save();
    }

    /**
     * OP 시야 주변 청크 갱신:
     * 1) 주변 청크 리프레시로 Paper 네이티브 Anti-Xray(use-permission: true) 즉시 반영
     * 2) use-permission이 아직 false인 상태여도 OP 해제 ON 시 주변 실제 광물을 OP 본인에게만 즉시 표시
     */
    @SuppressWarnings("deprecation")
    public void refreshViewForOp(Player op) {
        if (op == null || !op.isOnline() || !op.isOp()) return;

        World world = op.getWorld();
        Chunk center = op.getLocation().getChunk();
        int cx = center.getX();
        int cz = center.getZ();

        int refreshRadius = 4;
        for (int dx = -refreshRadius; dx <= refreshRadius; dx++) {
            for (int dz = -refreshRadius; dz <= refreshRadius; dz++) {
                if (world.isChunkLoaded(cx + dx, cz + dz)) {
                    world.refreshChunk(cx + dx, cz + dz);
                }
            }
        }

        // Paper config의 use-permission이 아직 false이더라도 OP 해제 ON일 때 주변 실제 광물 즉시 표시
        if (isBypassEnabled(op)) {
            PaperAntiXrayStatus status = readPaperConfigStatus();
            if (!status.usePermission()) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (op.isOnline() && isBypassEnabled(op)) {
                        revealNearbyRealOresAsync(op, 2);
                    }
                }, 2L);
            }
        }
    }

    /**
     * 비동기 ChunkSnapshot 스캔 후 OP 본인에게만 실제 광물 BlockState 패킷 전송 (일반 유저 노출 0%)
     */
    public void onOpWorldChange(Player op) {
        if (op == null || !op.isOnline() || !isBypassEnabled(op)) return;
        syncPlayerPermission(op);
        PaperAntiXrayStatus status = readPaperConfigStatus();
        if (!status.usePermission()) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (op.isOnline() && isBypassEnabled(op)) {
                    revealNearbyRealOresAsync(op, 2);
                }
            }, 6L);
        }
    }

    private void revealNearbyRealOresAsync(Player op, int chunkRadius) {
        if (op == null || !op.isOnline() || !isBypassEnabled(op)) return;

        World world = op.getWorld();
        Chunk center = op.getLocation().getChunk();
        int baseX = center.getX();
        int baseZ = center.getZ();
        int minY = world.getMinHeight();
        int maxY = Math.min(world.getMaxHeight(), world.getEnvironment() == World.Environment.NETHER ? 128 : 256);

        List<ChunkSnapshot> snapshots = new ArrayList<>();
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                if (world.isChunkLoaded(baseX + dx, baseZ + dz)) {
                    snapshots.add(world.getChunkAt(baseX + dx, baseZ + dz).getChunkSnapshot(false, false, false));
                }
            }
        }
        if (snapshots.isEmpty()) return;

        UUID opId = op.getUniqueId();
        String worldName = world.getName();

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<int[]> oreCoords = new ArrayList<>(512);
            for (ChunkSnapshot snap : snapshots) {
                int wxBase = snap.getX() << 4;
                int wzBase = snap.getZ() << 4;
                for (int y = minY; y < maxY; y++) {
                    for (int lx = 0; lx < 16; lx++) {
                        for (int lz = 0; lz < 16; lz++) {
                            Material mat = snap.getBlockType(lx, y, lz);
                            if (REVEAL_MATERIALS.contains(mat)) {
                                oreCoords.add(new int[]{wxBase + lx, y, wzBase + lz});
                            }
                        }
                    }
                }
            }

            if (oreCoords.isEmpty()) return;

            Bukkit.getScheduler().runTask(plugin, () -> {
                Player onlineOp = Bukkit.getPlayer(opId);
                if (onlineOp == null || !onlineOp.isOnline() || !isBypassEnabled(onlineOp)) return;
                if (!onlineOp.getWorld().getName().equals(worldName)) return;

                World liveWorld = onlineOp.getWorld();
                List<BlockState> states = new ArrayList<>(oreCoords.size());
                for (int[] c : oreCoords) {
                    if (liveWorld.isChunkLoaded(c[0] >> 4, c[2] >> 4)) {
                        states.add(liveWorld.getBlockAt(c[0], c[1], c[2]).getState());
                    }
                }
                if (!states.isEmpty()) {
                    onlineOp.sendBlockChanges(states);
                }
            });
        });
    }

    // --- Paper config/paper-world-defaults.yml 상태 확인 및 use-permission 자동 활성화 ---

    public File getPaperWorldDefaultsFile() {
        return new File(Bukkit.getWorldContainer(), "config/paper-world-defaults.yml");
    }

    public PaperAntiXrayStatus readPaperConfigStatus() {
        File f = getPaperWorldDefaultsFile();
        if (!f.exists()) {
            return new PaperAntiXrayStatus(false, false, false, 1);
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(f);
        boolean enabled = yml.getBoolean("anticheat.anti-xray.enabled", false);
        boolean usePerm = yml.getBoolean("anticheat.anti-xray.use-permission", false);
        int engineMode = yml.getInt("anticheat.anti-xray.engine-mode", 1);
        return new PaperAntiXrayStatus(true, enabled, usePerm, engineMode);
    }

    /**
     * config/paper-world-defaults.yml 의 주석과 포맷을 보존하면서
     * anticheat.anti-xray.use-permission: false -> true 로 안전하게 변경
     */
    public boolean enablePaperUsePermissionInConfig() {
        File f = getPaperWorldDefaultsFile();
        if (!f.exists()) return false;

        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            boolean inAntiXray = false;
            int antiXrayIndent = -1;
            boolean changed = false;

            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;

                int indent = countLeadingSpaces(line);
                if (!inAntiXray) {
                    if (trimmed.equals("anti-xray:")) {
                        inAntiXray = true;
                        antiXrayIndent = indent;
                    }
                } else {
                    if (indent <= antiXrayIndent) {
                        inAntiXray = false;
                    } else if (trimmed.startsWith("use-permission:")) {
                        String prefix = line.substring(0, indent);
                        lines.set(i, prefix + "use-permission: true");
                        changed = true;
                        break;
                    }
                }
            }

            if (changed) {
                Files.write(f.toPath(), lines, StandardCharsets.UTF_8);
            }
            // 월드별 개별 paper-world.yml 에 use-permission: false 가 덮어써져 있는 경우도 함께 갱신
            for (World world : Bukkit.getWorlds()) {
                File perWorld = new File(world.getWorldFolder(), "paper-world.yml");
                if (perWorld.exists()) {
                    enableUsePermissionInSingleFile(perWorld);
                }
            }
            return changed || readPaperConfigStatus().usePermission();
        } catch (IOException e) {
            plugin.getLogger().warning("paper-world-defaults.yml 수정 실패: " + e.getMessage());
            return false;
        }
    }


    private void enableUsePermissionInSingleFile(File f) {
        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            boolean inAntiXray = false;
            int antiXrayIndent = -1;
            boolean changed = false;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int indent = countLeadingSpaces(line);
                if (!inAntiXray) {
                    if (trimmed.equals("anti-xray:")) {
                        inAntiXray = true;
                        antiXrayIndent = indent;
                    }
                } else {
                    if (indent <= antiXrayIndent) {
                        inAntiXray = false;
                    } else if (trimmed.startsWith("use-permission:") && !trimmed.contains("true")) {
                        lines.set(i, line.substring(0, indent) + "use-permission: true");
                        changed = true;
                        break;
                    }
                }
            }
            if (changed) {
                Files.write(f.toPath(), lines, StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
        }
    }

    private int countLeadingSpaces(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') i++;
        return i;
    }

    public void sendStatusFeedback(Player op, boolean nowEnabled) {
        PaperAntiXrayStatus status = readPaperConfigStatus();
        op.sendMessage(plugin.getTeamManager().prefix().append(Component.text(
                nowEnabled
                        ? "⛏ [OP] Anti-Xray 해제(OP 전용): ON (일반 유저에게는 Anti-Xray 그대로 유지됨)"
                        : "⛏ [OP] Anti-Xray 해제(OP 전용): OFF (OP도 Anti-Xray 정상 적용)",
                nowEnabled ? NamedTextColor.GREEN : NamedTextColor.YELLOW)));

        if (nowEnabled && status.configExists() && !status.usePermission()) {
            op.sendMessage(plugin.getTeamManager().prefix().append(Component.text(
                    "ℹ 현재 주변 실제 광물을 임시 표시했습니다. 전체 시야에서 완벽히 해제(모드 2 포함)하려면 OP 패널에서 [⚙ Paper 권한 우회 자동 설정]을 누른 뒤 서버를 1회 재시작하세요!",
                    NamedTextColor.AQUA)));
        }
    }
}
