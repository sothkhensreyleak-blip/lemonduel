package com.example.lemonduel;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class LemonduelPlugin extends JavaPlugin implements Listener, TabCompleter {

    private static final int MAX_ARENAS = 3;

    private final ArenaSlot[] arenas = new ArenaSlot[MAX_ARENAS];
    private final Map<UUID, DuelInvite> pendingInvites = new HashMap<>();
    private final Queue<QueuedPair> waitingQueue = new LinkedList<>();
    private final Set<UUID> busyPlayers = new HashSet<>();

    private File messageFile;
    private FileConfiguration messageConfig;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveDefaultMessageConfig();
        loadArenas();

        Objects.requireNonNull(getCommand("duel")).setExecutor(this);
        Objects.requireNonNull(getCommand("duel")).setTabCompleter(this);
        Bukkit.getPluginManager().registerEvents(this, this);

        getLogger().info(formatText("lemonduel v1.6.0 enabled"));
    }

    @Override
    public void onDisable() {
        pendingInvites.clear();
        waitingQueue.clear();
        busyPlayers.clear();
        for (int i = 0; i < MAX_ARENAS; i++) {
            if (arenas[i] != null) {
                arenas[i].clearMatchState();
            }
        }
    }

    private void saveDefaultMessageConfig() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().warning("Could not create Lemonduel plugin folder");
        }
        messageFile = new File(getDataFolder(), "message.yml");
        if (!messageFile.exists()) {
            saveResource("message.yml", false);
        }
        reloadMessageConfig();
    }

    private void reloadMessageConfig() {
        if (messageFile == null) {
            messageFile = new File(getDataFolder(), "message.yml");
        }
        messageConfig = YamlConfiguration.loadConfiguration(messageFile);
        InputStream defStream = getResource("message.yml");
        if (defStream != null) {
            YamlConfiguration defConfig = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(defStream, StandardCharsets.UTF_8));
            messageConfig.setDefaults(defConfig);
        }
    }

    public static String toSmallCaps(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            sb.append(switch (Character.toLowerCase(c)) {
                case 'a' -> 'ᴀ';
                case 'b' -> 'ʙ';
                case 'c' -> 'ᴄ';
                case 'd' -> 'ᴅ';
                case 'e' -> 'ᴇ';
                case 'f' -> 'ꜰ';
                case 'g' -> 'ɢ';
                case 'h' -> 'ʜ';
                case 'i' -> 'ɪ';
                case 'j' -> 'ᴊ';
                case 'k' -> 'ᴋ';
                case 'l' -> 'ʟ';
                case 'm' -> 'ᴍ';
                case 'n' -> 'ɴ';
                case 'o' -> 'ᴏ';
                case 'p' -> 'ᴘ';
                case 'q' -> 'ǫ';
                case 'r' -> 'ʀ';
                case 's' -> 'ꜱ';
                case 't' -> 'ᴛ';
                case 'u' -> 'ᴜ';
                case 'v' -> 'ᴠ';
                case 'w' -> 'ᴡ';
                case 'x' -> 'x';
                case 'y' -> 'ʏ';
                case 'z' -> 'ᴢ';
                default -> c;
            });
        }
        return sb.toString();
    }

    private String formatText(String raw) {
        if (raw == null) return "";
        String colored = ChatColor.translateAlternateColorCodes('&', raw);
        StringBuilder out = new StringBuilder(colored.length());
        boolean nextIsColorCode = false;
        for (int i = 0; i < colored.length(); i++) {
            char ch = colored.charAt(i);
            if (ch == '§') {
                nextIsColorCode = true;
                out.append(ch);
                continue;
            }
            if (nextIsColorCode) {
                nextIsColorCode = false;
                out.append(ch);
                continue;
            }
            out.append(toSmallCaps(String.valueOf(ch)));
        }
        return out.toString();
    }

    private String applyPlaceholders(String text, Map<String, String> placeholders) {
        if (text == null) return "";
        String out = text;
        if (placeholders != null) {
            for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                out = out.replace("{" + entry.getKey() + "}", entry.getValue());
            }
        }
        return out;
    }

    private String msg(String path, Map<String, String> placeholders) {
        String raw = messageConfig != null
                ? messageConfig.getString("messages." + path, path)
                : path;
        return formatText(applyPlaceholders(raw, placeholders));
    }

    private String helpMsg(String path) {
        String raw = messageConfig != null
                ? messageConfig.getString("help." + path, path)
                : path;
        return formatText(raw);
    }

    private void sendActionBar(Player player, String formattedText) {
        if (player == null || !player.isOnline()) return;
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(formattedText));
    }

    private void sendPostFightLiveCountdown(ArenaSlot slot, int secondsLeft) {
        if (messageConfig == null) return;
        if (!messageConfig.getBoolean("post-fight-screen-countdown.enabled", true)) return;

        Map<String, String> ph = Map.of(
                "area", String.valueOf(slot.number),
                "seconds", String.valueOf(secondsLeft)
        );

        String barRaw = messageConfig.getString("post-fight-screen-countdown.actionbar",
                "&6&l[area #{area}] &fspawn tp in &e&l{seconds}s &7- &apick up items now!");
        String formattedBar = formatText(applyPlaceholders(barRaw, ph));

        int urgentThreshold = messageConfig.getInt("post-fight-screen-countdown.urgent-seconds", 10);
        boolean isUrgent = secondsLeft > 0 && secondsLeft <= urgentThreshold;
        String urgentTitle = formatText(applyPlaceholders(
                messageConfig.getString("post-fight-screen-countdown.urgent-title", "&c&l{seconds}s"), ph));
        String urgentSub = formatText(applyPlaceholders(
                messageConfig.getString("post-fight-screen-countdown.urgent-subtitle", "&fpick up items before tp to spawn!"), ph));
        int fadeIn = messageConfig.getInt("post-fight-screen-countdown.fade-in", 2);
        int stay = messageConfig.getInt("post-fight-screen-countdown.stay", 22);
        int fadeOut = messageConfig.getInt("post-fight-screen-countdown.fade-out", 4);

        List<UUID> ids = new ArrayList<>();
        if (slot.playerA != null) ids.add(slot.playerA);
        if (slot.playerB != null) ids.add(slot.playerB);

        for (UUID id : ids) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                sendActionBar(p, formattedBar);
                if (isUrgent) {
                    p.sendTitle(urgentTitle, urgentSub, fadeIn, stay, fadeOut);
                }
            }
        }
    }

    private void sendConfiguredTitle(Player player, String key, Map<String, String> placeholders) {
        if (player == null || !player.isOnline() || messageConfig == null) return;
        String base = "titles." + key;
        if (!messageConfig.getBoolean(base + ".enabled", true)) return;

        String title = applyPlaceholders(messageConfig.getString(base + ".title", ""), placeholders);
        String subtitle = applyPlaceholders(messageConfig.getString(base + ".subtitle", ""), placeholders);
        int fadeIn = messageConfig.getInt(base + ".fade-in", 10);
        int stay = messageConfig.getInt(base + ".stay", 35);
        int fadeOut = messageConfig.getInt(base + ".fade-out", 10);
        player.sendTitle(formatText(title), formatText(subtitle), fadeIn, stay, fadeOut);
    }

    private void sendTitlePair(Player p1, Player p2, String key, Map<String, String> placeholders) {
        sendConfiguredTitle(p1, key, placeholders);
        sendConfiguredTitle(p2, key, placeholders);
    }

    private void playConfiguredSound(Player player, String key) {
        if (player == null || !player.isOnline() || messageConfig == null) return;
        String base = "sounds." + key;
        if (!messageConfig.getBoolean(base + ".enabled", true)) return;

        String soundName = messageConfig.getString(base + ".sound", "UI_BUTTON_CLICK");
        float volume = (float) messageConfig.getDouble(base + ".volume", 1.0);
        float pitch = (float) messageConfig.getDouble(base + ".pitch", 1.0);
        try {
            Sound sound = Sound.valueOf(soundName.toUpperCase(Locale.ROOT));
            player.playSound(player.getLocation(), sound, volume, pitch);
        } catch (IllegalArgumentException ignored) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, volume, pitch);
        }
    }

    private void loadArenas() {
        for (int i = 0; i < MAX_ARENAS; i++) {
            int slotNum = i + 1;
            Location p1 = readLocation("arenas." + slotNum + ".pos1");
            Location p2 = readLocation("arenas." + slotNum + ".pos2");
            arenas[i] = new ArenaSlot(slotNum, p1, p2);
        }
    }

    private Location readLocation(String path) {
        ConfigurationSection sec = getConfig().getConfigurationSection(path);
        if (sec == null) return null;
        String worldName = sec.getString("world");
        if (worldName == null) return null;
        World world = Bukkit.getWorld(worldName);
        if (world == null) return null;

        return new Location(
                world,
                sec.getDouble("x"),
                sec.getDouble("y"),
                sec.getDouble("z"),
                (float) sec.getDouble("yaw"),
                (float) sec.getDouble("pitch")
        );
    }

    private void saveLocation(String path, Location loc) {
        getConfig().set(path + ".world", loc.getWorld().getName());
        getConfig().set(path + ".x", loc.getX());
        getConfig().set(path + ".y", loc.getY());
        getConfig().set(path + ".z", loc.getZ());
        getConfig().set(path + ".yaw", loc.getYaw());
        getConfig().set(path + ".pitch", loc.getPitch());
        saveConfig();
    }

    private Location getSpawnKickLocation(ArenaSlot slot, Player player) {
        if (getConfig().getBoolean("spawn-location.enabled", false)) {
            Location configuredSpawn = readLocation("spawn-location");
            if (configuredSpawn != null && configuredSpawn.getWorld() != null) {
                return configuredSpawn;
            }
        }
        World defaultWorld = Bukkit.getWorlds().isEmpty() ? player.getWorld() : Bukkit.getWorlds().get(0);
        if (defaultWorld != null) {
            return defaultWorld.getSpawnLocation();
        }
        return slot.pos1 != null && slot.pos1.getWorld() != null
                ? slot.pos1.getWorld().getSpawnLocation()
                : player.getLocation();
    }

    private int clearDroppedItemsInArea(ArenaSlot slot) {
        if (slot.pos1 == null || slot.pos2 == null || slot.pos1.getWorld() == null) {
            return 0;
        }
        World world = slot.pos1.getWorld();
        double minX = Math.min(slot.pos1.getX(), slot.pos2.getX());
        double maxX = Math.max(slot.pos1.getX(), slot.pos2.getX());
        double minY = Math.min(slot.pos1.getY(), slot.pos2.getY());
        double maxY = Math.max(slot.pos1.getY(), slot.pos2.getY());
        double minZ = Math.min(slot.pos1.getZ(), slot.pos2.getZ());
        double maxZ = Math.max(slot.pos1.getZ(), slot.pos2.getZ());

        double pad = Math.max(10.0, getConfig().getDouble("clear-radius-around-area", 45.0));
        minX -= pad;
        maxX += pad;
        minY = Math.max(world.getMinHeight(), minY - 25.0);
        maxY = Math.min(world.getMaxHeight(), maxY + 35.0);
        minZ -= pad;
        maxZ += pad;

        int removed = 0;
        for (Entity entity : world.getEntities()) {
            if (!(entity instanceof Item itemEntity)) continue;
            Location loc = itemEntity.getLocation();
            if (loc.getX() >= minX && loc.getX() <= maxX
                    && loc.getY() >= minY && loc.getY() <= maxY
                    && loc.getZ() >= minZ && loc.getZ() <= maxZ) {
                itemEntity.remove();
                removed++;
            }
        }
        return removed;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);

        if (sub.equals("reload")) {
            if (!isAdmin(sender)) {
                sender.sendMessage(msg("no-permission", null));
                return true;
            }
            reloadConfig();
            reloadMessageConfig();
            loadArenas();
            sender.sendMessage(msg("reloaded", null));
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage(msg("players-only", null));
            return true;
        }

        switch (sub) {
            case "setspawn" -> {
                if (!isAdmin(player)) {
                    player.sendMessage(msg("admin-only", null));
                    return true;
                }
                Location loc = player.getLocation().clone();
                getConfig().set("spawn-location.enabled", true);
                saveLocation("spawn-location", loc);
                player.sendMessage(msg("saved-spawn", null));
                playConfiguredSound(player, "setspawn");
            }
            case "setarea" -> {
                if (!isAdmin(player)) {
                    player.sendMessage(msg("admin-only", null));
                    return true;
                }
                if (args.length < 3) {
                    player.sendMessage(msg("usage-setarea", null));
                    return true;
                }
                int areaNum;
                try {
                    areaNum = Integer.parseInt(args[1]);
                } catch (NumberFormatException ex) {
                    player.sendMessage(msg("area-must-be-1-to-3", null));
                    return true;
                }
                if (areaNum < 1 || areaNum > MAX_ARENAS) {
                    player.sendMessage(msg("area-must-be-1-to-3", null));
                    return true;
                }
                String posKey = args[2].toLowerCase(Locale.ROOT);
                if (!posKey.equals("pos1") && !posKey.equals("pos2")) {
                    player.sendMessage(msg("use-pos1-or-pos2", null));
                    return true;
                }
                Location loc = player.getLocation().clone();
                saveLocation("arenas." + areaNum + "." + posKey, loc);
                if (posKey.equals("pos1")) {
                    arenas[areaNum - 1].pos1 = loc;
                } else {
                    arenas[areaNum - 1].pos2 = loc;
                }
                player.sendMessage(msg("saved-area", Map.of(
                        "area", String.valueOf(areaNum),
                        "pos", posKey
                )));
                playConfiguredSound(player, "setarea");
            }
            case "invite" -> {
                if (args.length < 2) {
                    player.sendMessage(msg("usage-invite", null));
                    return true;
                }
                handleInvite(player, args[1]);
            }
            case "accept" -> {
                if (!player.hasPermission("lemonduel.accept")) {
                    player.sendMessage(msg("no-permission-accept", null));
                    return true;
                }
                Player target = args.length >= 2 ? Bukkit.getPlayerExact(args[1]) : null;
                handleAccept(player, target);
            }
            case "deny" -> {
                if (!player.hasPermission("lemonduel.deny")) {
                    player.sendMessage(msg("no-permission-deny", null));
                    return true;
                }
                Player target = args.length >= 2 ? Bukkit.getPlayerExact(args[1]) : null;
                handleDeny(player, target);
            }
            case "cancel" -> handleCancel(player);
            case "delete" -> {
                if (args.length < 2) {
                    player.sendMessage(msg("usage-delete", null));
                    return true;
                }
                handleDelete(player, args[1]);
            }
            default -> sendHelp(sender);
        }
        return true;
    }

    private boolean isAdmin(CommandSender sender) {
        return sender.isOp() || sender.hasPermission("lemonduel.admin");
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(helpMsg("header"));
        sender.sendMessage(helpMsg("invite"));
        sender.sendMessage(helpMsg("accept"));
        sender.sendMessage(helpMsg("deny"));
        sender.sendMessage(helpMsg("cancel"));
        sender.sendMessage(helpMsg("delete"));
        if (isAdmin(sender)) {
            sender.sendMessage(helpMsg("setarea"));
            sender.sendMessage(helpMsg("setspawn"));
            sender.sendMessage(helpMsg("reload"));
        }
    }

    private void handleInvite(Player sender, String targetName) {
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null || !target.isOnline()) {
            sender.sendMessage(msg("player-not-found", Map.of("player", targetName)));
            return;
        }
        if (target.getUniqueId().equals(sender.getUniqueId())) {
            sender.sendMessage(msg("cannot-duel-yourself", null));
            return;
        }
        if (busyPlayers.contains(sender.getUniqueId()) || busyPlayers.contains(target.getUniqueId())) {
            sender.sendMessage(msg("player-busy", null));
            return;
        }
        if (pendingInvites.containsKey(target.getUniqueId())) {
            sender.sendMessage(msg("target-has-pending-invite", null));
            return;
        }

        int expireSec = getConfig().getInt("invite-expire-seconds", 60);
        pendingInvites.put(target.getUniqueId(),
                new DuelInvite(sender.getUniqueId(), target.getUniqueId(), System.currentTimeMillis() + expireSec * 1000L));

        sender.sendMessage(msg("invite-sent", Map.of("target", target.getName())));
        playConfiguredSound(sender, "invite-sent");

        Map<String, String> ph = Map.of("player", sender.getName());
        target.sendMessage(msg("invite-received-line1", ph));
        target.sendMessage(msg("invite-received-line2", ph));
        sendConfiguredTitle(target, "invite", ph);
        playConfiguredSound(target, "invite-received");
    }

    private void handleAccept(Player accepter, Player specificSender) {
        DuelInvite invite = pendingInvites.get(accepter.getUniqueId());
        if (invite == null || System.currentTimeMillis() > invite.expireAt) {
            pendingInvites.remove(accepter.getUniqueId());
            accepter.sendMessage(msg("no-valid-invite", null));
            return;
        }
        if (specificSender != null && !invite.senderId.equals(specificSender.getUniqueId())) {
            accepter.sendMessage(msg("no-invite-from", Map.of("player", specificSender.getName())));
            return;
        }

        Player challenger = Bukkit.getPlayer(invite.senderId);
        if (challenger == null || !challenger.isOnline()) {
            pendingInvites.remove(accepter.getUniqueId());
            accepter.sendMessage(msg("challenger-offline", null));
            return;
        }

        pendingInvites.remove(accepter.getUniqueId());
        busyPlayers.add(challenger.getUniqueId());
        busyPlayers.add(accepter.getUniqueId());

        ArenaSlot freeSlot = findFreeConfiguredArena();
        if (freeSlot != null) {
            assignAndCountdown(challenger.getUniqueId(), accepter.getUniqueId(), freeSlot);
        } else {
            waitingQueue.add(new QueuedPair(challenger.getUniqueId(), accepter.getUniqueId()));
            String queuePos = String.valueOf(waitingQueue.size());
            Map<String, String> ph = Map.of("queue", queuePos);
            String qMsg = msg("queued-chat", ph);
            challenger.sendMessage(qMsg);
            accepter.sendMessage(qMsg);
            sendTitlePair(challenger, accepter, "queued", ph);
            playConfiguredSound(challenger, "queued");
            playConfiguredSound(accepter, "queued");
        }
    }

    private void handleDeny(Player target, Player specificSender) {
        DuelInvite invite = pendingInvites.get(target.getUniqueId());
        if (invite == null) {
            target.sendMessage(msg("no-invite-to-deny", null));
            return;
        }
        if (specificSender != null && !invite.senderId.equals(specificSender.getUniqueId())) {
            target.sendMessage(msg("no-invite-from", Map.of("player", specificSender.getName())));
            return;
        }
        pendingInvites.remove(target.getUniqueId());
        target.sendMessage(msg("duel-denied-self", null));
        playConfiguredSound(target, "deny-self");

        Player challenger = Bukkit.getPlayer(invite.senderId);
        if (challenger != null && challenger.isOnline()) {
            challenger.sendMessage(msg("duel-denied-other", Map.of("player", target.getName())));
            playConfiguredSound(challenger, "deny-other");
        }
    }

    private void handleCancel(Player sender) {
        UUID targetKey = null;
        for (Map.Entry<UUID, DuelInvite> entry : pendingInvites.entrySet()) {
            if (entry.getValue().senderId.equals(sender.getUniqueId())) {
                targetKey = entry.getKey();
                break;
            }
        }
        if (targetKey == null) {
            sender.sendMessage(msg("no-pending-invite-cancel", null));
            return;
        }
        pendingInvites.remove(targetKey);
        sender.sendMessage(msg("invite-cancelled-self", null));
        Player target = Bukkit.getPlayer(targetKey);
        if (target != null && target.isOnline()) {
            target.sendMessage(msg("invite-cancelled-other", Map.of("player", sender.getName())));
        }
    }

    private void handleDelete(Player actor, String targetName) {
        Player target = Bukkit.getPlayerExact(targetName);
        UUID targetId = target != null ? target.getUniqueId() : null;
        boolean changed = false;

        Iterator<Map.Entry<UUID, DuelInvite>> invIt = pendingInvites.entrySet().iterator();
        while (invIt.hasNext()) {
            DuelInvite inv = invIt.next().getValue();
            boolean actorIn = inv.senderId.equals(actor.getUniqueId()) || inv.targetId.equals(actor.getUniqueId());
            boolean targetIn = (targetId != null && (inv.senderId.equals(targetId) || inv.targetId.equals(targetId)))
                    || Objects.equals(Bukkit.getOfflinePlayer(inv.targetId).getName(), targetName);
            if ((actorIn && targetIn) || (isAdmin(actor) && targetIn)) {
                invIt.remove();
                changed = true;
            }
        }

        Iterator<QueuedPair> qIt = waitingQueue.iterator();
        while (qIt.hasNext()) {
            QueuedPair qp = qIt.next();
            boolean actorIn = qp.playerA.equals(actor.getUniqueId()) || qp.playerB.equals(actor.getUniqueId());
            boolean targetIn = targetId != null && (qp.playerA.equals(targetId) || qp.playerB.equals(targetId));
            if ((actorIn && targetIn) || (isAdmin(actor) && targetIn)) {
                qIt.remove();
                busyPlayers.remove(qp.playerA);
                busyPlayers.remove(qp.playerB);
                changed = true;
            }
        }

        for (ArenaSlot slot : arenas) {
            if (!slot.hasActiveMatch()) continue;
            boolean actorIn = actor.getUniqueId().equals(slot.playerA) || actor.getUniqueId().equals(slot.playerB);
            boolean targetIn = targetId != null && (targetId.equals(slot.playerA) || targetId.equals(slot.playerB));
            if ((actorIn && targetIn) || (isAdmin(actor) && targetIn)) {
                forceEndMatch(slot);
                changed = true;
            }
        }

        if (changed) {
            actor.sendMessage(msg("deleted-success", Map.of("player", targetName)));
        } else {
            actor.sendMessage(msg("deleted-nothing", Map.of("player", targetName)));
        }
    }

    private ArenaSlot findFreeConfiguredArena() {
        for (ArenaSlot slot : arenas) {
            if (!slot.occupied && slot.isReady()) {
                return slot;
            }
        }
        return null;
    }

    private void assignAndCountdown(UUID p1Id, UUID p2Id, ArenaSlot slot) {
        slot.occupied = true;
        slot.fighting = false;
        slot.postFightGrace = false;
        slot.playerA = p1Id;
        slot.playerB = p2Id;

        int seconds = Math.max(1, getConfig().getInt("countdown-seconds", 5));
        Random random = new Random();
        boolean p1GetsPos1 = random.nextBoolean();
        Location loc1 = (p1GetsPos1 ? slot.pos1 : slot.pos2).clone();
        Location loc2 = (p1GetsPos1 ? slot.pos2 : slot.pos1).clone();

        slot.countdownTask = new BukkitRunnable() {
            int remaining = seconds;

            @Override
            public void run() {
                Player p1 = Bukkit.getPlayer(p1Id);
                Player p2 = Bukkit.getPlayer(p2Id);

                if (p1 == null || !p1.isOnline() || p2 == null || !p2.isOnline() || !slot.occupied) {
                    forceEndMatch(slot);
                    cancel();
                    return;
                }

                Map<String, String> ph = Map.of(
                        "area", String.valueOf(slot.number),
                        "seconds", String.valueOf(remaining)
                );

                if (remaining > 0) {
                    String chatMsg = msg("countdown-chat", ph);
                    p1.sendMessage(chatMsg);
                    p2.sendMessage(chatMsg);
                    sendTitlePair(p1, p2, "countdown", ph);
                    playConfiguredSound(p1, "countdown");
                    playConfiguredSound(p2, "countdown");
                    remaining--;
                    return;
                }

                slot.allowInternalTeleport = true;
                p1.teleport(loc1);
                p2.teleport(loc2);
                slot.allowInternalTeleport = false;
                slot.fighting = true;

                Map<String, String> fightPh = Map.of("area", String.valueOf(slot.number));
                String fightMsg = msg("fight-chat", fightPh);
                p1.sendMessage(fightMsg);
                p2.sendMessage(fightMsg);
                sendTitlePair(p1, p2, "fight", fightPh);
                playConfiguredSound(p1, "fight");
                playConfiguredSound(p2, "fight");
                cancel();
            }
        }.runTaskTimer(this, 0L, 20L);
    }

    private void startPostFightGracePeriod(ArenaSlot slot, Player winner, Player loser) {
        slot.fighting = false;
        slot.postFightGrace = true;

        int graceSeconds = Math.max(10, getConfig().getInt("post-fight-kick-seconds", 90));
        Map<String, String> winPh = Map.of(
                "winner", winner.getName(),
                "loser", loser.getName(),
                "area", String.valueOf(slot.number),
                "seconds", String.valueOf(graceSeconds)
        );

        Bukkit.broadcastMessage(msg("broadcast-win", winPh));

        if (winner.isOnline()) {
            winner.sendMessage(msg("winner-pickup-chat", winPh));
            sendConfiguredTitle(winner, "win", winPh);
            playConfiguredSound(winner, "win");
        }

        // Send immediate live countdown on second 0 so player sees countdown right away
        sendPostFightLiveCountdown(slot, graceSeconds);

        slot.kickTask = new BukkitRunnable() {
            int left = graceSeconds - 1;

            @Override
            public void run() {
                if (!slot.occupied || !slot.postFightGrace) {
                    cancel();
                    return;
                }

                if (left <= 0) {
                    kickParticipantsAndClearArea(slot);
                    cancel();
                    return;
                }

                sendPostFightLiveCountdown(slot, left);

                Player w = slot.playerA != null ? Bukkit.getPlayer(slot.playerA) : null;
                Player l = slot.playerB != null ? Bukkit.getPlayer(slot.playerB) : null;

                if (left == 30 || left == 10 || left <= 5) {
                    String warn = msg("kick-warning-chat", Map.of(
                            "area", String.valueOf(slot.number),
                            "seconds", String.valueOf(left)
                    ));
                    if (w != null && w.isOnline()) {
                        w.sendMessage(warn);
                        playConfiguredSound(w, "kick-warning");
                    }
                    if (l != null && l.isOnline()) {
                        l.sendMessage(warn);
                    }
                }

                left--;
            }
        }.runTaskTimer(this, 20L, 20L);
    }

    private void kickParticipantsAndClearArea(ArenaSlot slot) {
        slot.cancelTasks();

        List<UUID> ids = new ArrayList<>();
        if (slot.playerA != null) ids.add(slot.playerA);
        if (slot.playerB != null) ids.add(slot.playerB);

        Map<String, String> ph = Map.of("area", String.valueOf(slot.number));

        slot.allowInternalTeleport = true;
        for (UUID id : ids) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                Location spawnDest = getSpawnKickLocation(slot, p);
                p.teleport(spawnDest);
                p.sendMessage(msg("kicked-to-spawn-chat", ph));
                sendConfiguredTitle(p, "kick", ph);
                playConfiguredSound(p, "kick-to-spawn");
            }
            busyPlayers.remove(id);
        }
        slot.allowInternalTeleport = false;

        int clearedItems = clearDroppedItemsInArea(slot);
        getLogger().info(formatText("area #" + slot.number + " cleared " + clearedItems + " dropped items after kick to spawn"));

        slot.clearMatchState();
        dispatchNextFromQueue(slot);
    }

    private void forceEndMatch(ArenaSlot slot) {
        slot.cancelTasks();
        if (slot.playerA != null) busyPlayers.remove(slot.playerA);
        if (slot.playerB != null) busyPlayers.remove(slot.playerB);
        clearDroppedItemsInArea(slot);
        slot.clearMatchState();
        dispatchNextFromQueue(slot);
    }

    private void dispatchNextFromQueue(ArenaSlot freeSlot) {
        if (freeSlot.occupied || !freeSlot.isReady()) return;

        while (!waitingQueue.isEmpty()) {
            QueuedPair nextPair = waitingQueue.poll();
            Player p1 = Bukkit.getPlayer(nextPair.playerA);
            Player p2 = Bukkit.getPlayer(nextPair.playerB);

            if (p1 != null && p1.isOnline() && p2 != null && p2.isOnline()) {
                busyPlayers.add(nextPair.playerA);
                busyPlayers.add(nextPair.playerB);
                Map<String, String> ph = Map.of("area", String.valueOf(freeSlot.number));
                String readyMsg = msg("queue-ready-chat", ph);
                p1.sendMessage(readyMsg);
                p2.sendMessage(readyMsg);
                sendTitlePair(p1, p2, "queue-ready", ph);
                playConfiguredSound(p1, "queue-ready");
                playConfiguredSound(p2, "queue-ready");
                assignAndCountdown(nextPair.playerA, nextPair.playerB, freeSlot);
                break;
            } else {
                busyPlayers.remove(nextPair.playerA);
                busyPlayers.remove(nextPair.playerB);
            }
        }
    }

    private ArenaSlot getSlotForPlayer(UUID playerId) {
        for (ArenaSlot slot : arenas) {
            if (slot.occupied && (playerId.equals(slot.playerA) || playerId.equals(slot.playerB))) {
                return slot;
            }
        }
        return null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (isAdmin(player)) return;

        ArenaSlot slot = getSlotForPlayer(player.getUniqueId());
        if (slot == null) return;

        if (!slot.fighting && !slot.postFightGrace) return;

        String raw = event.getMessage().trim();
        if (!raw.startsWith("/")) return;

        String withoutSlash = raw.substring(1).toLowerCase(Locale.ROOT);
        String baseCmd = withoutSlash.split("\s+")[0];
        if (baseCmd.contains(":")) {
            baseCmd = baseCmd.substring(baseCmd.indexOf(':') + 1);
        }

        List<String> blocked = getConfig().getStringList("blocked-commands-during-fight");
        for (String b : blocked) {
            String cleanBlocked = b.trim().toLowerCase(Locale.ROOT);
            if (baseCmd.equals(cleanBlocked) || withoutSlash.startsWith(cleanBlocked + " ")) {
                event.setCancelled(true);
                player.sendMessage(msg("blocked-tp-command", Map.of("area", String.valueOf(slot.number))));
                playConfiguredSound(player, "blocked-tp");
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (isAdmin(player)) return;

        ArenaSlot slot = getSlotForPlayer(player.getUniqueId());
        if (slot != null && !slot.allowInternalTeleport && (slot.fighting || slot.postFightGrace)) {
            if (event.getCause() == PlayerTeleportEvent.TeleportCause.COMMAND
                    || event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN) {
                event.setCancelled(true);
                player.sendMessage(msg("blocked-teleport", null));
            }
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player loser = event.getEntity();
        ArenaSlot slot = getSlotForPlayer(loser.getUniqueId());
        if (slot == null) return;

        UUID winnerId = loser.getUniqueId().equals(slot.playerA) ? slot.playerB : slot.playerA;
        Player winner = Bukkit.getPlayer(winnerId);

        if (winner != null && winner.isOnline()) {
            startPostFightGracePeriod(slot, winner, loser);
        } else {
            forceEndMatch(slot);
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        pendingInvites.remove(id);
        busyPlayers.remove(id);
        waitingQueue.removeIf(qp -> qp.playerA.equals(id) || qp.playerB.equals(id));

        ArenaSlot slot = getSlotForPlayer(id);
        if (slot != null) {
            UUID otherId = id.equals(slot.playerA) ? slot.playerB : slot.playerA;
            Player other = otherId != null ? Bukkit.getPlayer(otherId) : null;
            if (slot.fighting && other != null && other.isOnline()) {
                startPostFightGracePeriod(slot, other, event.getPlayer());
            } else {
                forceEndMatch(slot);
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("invite", "accept", "deny", "cancel", "delete"));
            if (isAdmin(sender)) {
                subs.add("setarea");
                subs.add("setspawn");
                subs.add("reload");
            }
            return subs.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("setarea") && isAdmin(sender)) {
            return List.of("1", "2", "3").stream()
                    .filter(s -> s.startsWith(args[1]))
                    .toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("setarea") && isAdmin(sender)) {
            return List.of("pos1", "pos2").stream()
                    .filter(s -> s.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("invite")
                || args[0].equalsIgnoreCase("accept")
                || args[0].equalsIgnoreCase("deny")
                || args[0].equalsIgnoreCase("delete"))) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }

    private static class ArenaSlot {
        final int number;
        Location pos1;
        Location pos2;
        boolean occupied;
        boolean fighting;
        boolean postFightGrace;
        boolean allowInternalTeleport;
        UUID playerA;
        UUID playerB;
        BukkitTask countdownTask;
        BukkitTask kickTask;

        ArenaSlot(int number, Location pos1, Location pos2) {
            this.number = number;
            this.pos1 = pos1;
            this.pos2 = pos2;
        }

        boolean isReady() {
            return pos1 != null && pos2 != null && pos1.getWorld() != null && pos2.getWorld() != null;
        }

        boolean hasActiveMatch() {
            return occupied && (playerA != null || playerB != null);
        }

        void cancelTasks() {
            if (countdownTask != null) {
                countdownTask.cancel();
                countdownTask = null;
            }
            if (kickTask != null) {
                kickTask.cancel();
                kickTask = null;
            }
        }

        void clearMatchState() {
            cancelTasks();
            occupied = false;
            fighting = false;
            postFightGrace = false;
            allowInternalTeleport = false;
            playerA = null;
            playerB = null;
        }
    }

    private record DuelInvite(UUID senderId, UUID targetId, long expireAt) {}
    private record QueuedPair(UUID playerA, UUID playerB) {}
}
