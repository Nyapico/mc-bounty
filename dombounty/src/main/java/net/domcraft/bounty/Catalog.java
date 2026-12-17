package net.domcraft.bounty;

import java.util.*;

/** Initial catalog is deliberately restricted to the approved level-one candidates. */
public final class Catalog {
    public static final List<String> MINING = List.of("minecraft:plains","minecraft:forest","minecraft:taiga","minecraft:desert");
    public static final List<String> WATER = List.of("minecraft:river","minecraft:ocean");
    public static final Set<String> FISH = Set.of("cod","iwashi","aji","saba","kisu","karei","wakasagi");
    public static final String REVISION = Success.digest("bounty:v1|"+MINING+"|"+WATER+"|cod,iwashi,aji,saba,kisu,karei,wakasagi|3000,15000,50000|3,5,10|05:00-JST");
    public record Objective(PeriodResolver.Window window, String kind, List<String> biomes, int target, long reward) {
        public Objective { biomes=List.copyOf(biomes); }
    }
    public static boolean accepts(Success s) {
        return s.kind().equals("GEM") ? s.item().equals("gem1") && MINING.contains(s.biome())
                : s.kind().equals("NORMAL_FISH") && FISH.contains(s.item()) && WATER.contains(s.biome());
    }
    public static Objective choose(PeriodResolver.Window w) {
        var random=new Random(w.start().getEpochSecond() ^ (w.type().ordinal()*0x9E3779B97F4A7C15L));
        if(w.type()==PeriodResolver.Type.DAILY && random.nextBoolean())
            return new Objective(w,"NORMAL_FISH",List.of(WATER.get(random.nextInt(WATER.size()))),5,3000);
        var biomes=new ArrayList<>(MINING); Collections.shuffle(biomes,random);
        int count=switch(w.type()) { case DAILY->1;case WEEKLY->3;case MONTHLY->4; };
        return new Objective(w,"GEM",biomes.subList(0,count),switch(w.type()){case DAILY->3;case WEEKLY->5;case MONTHLY->10;},switch(w.type()){case DAILY->3000;case WEEKLY->15000;case MONTHLY->50000;});
    }
    private Catalog() {}
}
