package net.domcraft.bounty;

import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

public record Success(UUID occurrence, UUID player, String kind, String item, int quantity,
                      UUID server, UUID world, String biome, int x, int y, int z, Instant occurred) {
    public Success {
        Objects.requireNonNull(occurrence); Objects.requireNonNull(player); Objects.requireNonNull(server);
        Objects.requireNonNull(world); Objects.requireNonNull(occurred);
        if (!Set.of("GEM", "NORMAL_FISH", "LAVA_FISH").contains(kind)) throw new IllegalArgumentException("sourceKind");
        if (item==null || !item.matches("[a-z0-9_]{1,64}") || quantity!=1) throw new IllegalArgumentException("item/quantity");
        if (biome==null || !biome.matches("minecraft:[a-z0-9_]{1,64}")) throw new IllegalArgumentException("biome");
        if (Math.abs((long)x)>30_000_000 || Math.abs((long)z)>30_000_000 || y< -64 || y>319) throw new IllegalArgumentException("position");
    }
    public String hash() {
        return digest(String.join("|",occurrence.toString(),player.toString(),kind,item,Integer.toString(quantity),server.toString(),world.toString(),biome,Integer.toString(x),Integer.toString(y),Integer.toString(z),occurred.toString()));
    }
    static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
