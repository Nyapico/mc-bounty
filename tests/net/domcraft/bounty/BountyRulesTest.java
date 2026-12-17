package net.domcraft.bounty;
import java.time.*;import java.util.*;
public final class BountyRulesTest {
 static int checks;
 static void check(boolean ok,String label){checks++;if(!ok)throw new AssertionError(label);}
 static Instant at(String s){return ZonedDateTime.parse(s+"+09:00[Asia/Tokyo]").toInstant();}
 public static void main(String[] args){
  Instant before=at("2026-10-09T04:59:59.999"),boundary=at("2026-10-09T05:00:00");
  var old=PeriodResolver.current(PeriodResolver.Type.DAILY,before);var next=PeriodResolver.current(PeriodResolver.Type.DAILY,boundary);
  check(old.end().equals(boundary),"daily boundary");check(!old.contains(boundary)&&next.contains(boundary),"half-open");
  check(!old.id().equals(next.id()),"period UUID changes");
  check(old.claimable(boundary.plus(Duration.ofHours(24)).minusNanos(1)),"24h minus 1ns");check(!old.claimable(boundary.plus(Duration.ofHours(24))),"24h exact expires");
  var week=PeriodResolver.current(PeriodResolver.Type.WEEKLY,at("2026-06-01T05:00:00"));
  var month=PeriodResolver.current(PeriodResolver.Type.MONTHLY,at("2026-06-01T05:00:00"));
  check(week.start().equals(month.start()),"Monday and month start coincide");check(!week.id().equals(month.id()),"types disambiguate equal starts");
  check(PeriodResolver.current(PeriodResolver.Type.WEEKLY,at("2026-06-01T04:59:59")).start().equals(at("2026-05-25T05:00:00")),"week before 05");
  check(PeriodResolver.current(PeriodResolver.Type.MONTHLY,at("2028-02-29T23:59:00")).end().equals(at("2028-03-01T05:00:00")),"leap February");
  check(PeriodResolver.current(PeriodResolver.Type.MONTHLY,at("2027-03-01T04:59:59")).start().equals(at("2027-02-01T05:00:00")),"nonleap February");
  for(var type:PeriodResolver.Type.values()){
   var w=PeriodResolver.current(type,boundary);var objective=Catalog.choose(w);
   check(objective.equals(Catalog.choose(w)),"shared deterministic objective "+type);
   check(new HashSet<>(objective.biomes()).size()==objective.biomes().size(),"distinct biomes "+type);
   check(objective.reward()==switch(type){case DAILY->3000;case WEEKLY->15000;case MONTHLY->50000;},"approved reward "+type);
   check(objective.biomes().size()==switch(type){case DAILY->1;case WEEKLY->3;case MONTHLY->4;},"approved dimensions "+type);
  }
  UUID id=UUID.randomUUID(),player=UUID.randomUUID(),server=UUID.randomUUID(),world=UUID.randomUUID();
  for(String fish:Catalog.FISH)check(Catalog.accepts(new Success(id,player,"NORMAL_FISH",fish,1,server,world,"minecraft:river",0,64,0,boundary)),"allowed fish "+fish);
  for(String fish:List.of("tire","boots","wakame","lava_fish","salmon"))check(!Catalog.accepts(new Success(id,player,"NORMAL_FISH",fish,1,server,world,"minecraft:river",0,64,0,boundary)),"excluded fish "+fish);
  check(!Catalog.accepts(new Success(id,player,"LAVA_FISH","cod",1,server,world,"minecraft:river",0,64,0,boundary)),"lava excluded regardless of ID");
  check(!Catalog.accepts(new Success(id,player,"GEM","gem2",1,server,world,"minecraft:plains",0,64,0,boundary)),"high-level gem excluded");
  check(!Catalog.accepts(new Success(id,player,"GEM","gem1",1,server,world,"minecraft:lush_caves",0,0,0,boundary)),"3D cave biome excluded");
  var fact=new Success(id,player,"GEM","gem1",1,server,world,"minecraft:plains",0,64,0,boundary);
  check(fact.hash().equals(fact.hash()),"replay hash stable");
  check(!fact.hash().equals(new Success(id,player,"GEM","gem1",1,server,world,"minecraft:forest",0,64,0,boundary).hash()),"same occurrence differing payload detected");
  boolean rejected=false;try{new Success(id,player,"GEM","gem1",2,server,world,"minecraft:plains",0,64,0,boundary);}catch(IllegalArgumentException e){rejected=true;}check(rejected,"unapproved batch quantities rejected");
  var nanos=new java.util.concurrent.atomic.AtomicLong();var circuit=new SourceCircuit(nanos::get);
  check(!circuit.blocked(),"initial source circuit open");circuit.recordFault();check(circuit.blocked(),"DB failure closes source attempts");
  nanos.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(30)-1);check(circuit.blocked(),"30s minus1ns blocked");
  nanos.incrementAndGet();check(!circuit.blocked(),"30s allows next source probe");circuit.recordFault();check(circuit.blocked(),"probe fault blocks again without replay");
  System.out.println("PASS BountyRulesTest "+checks+" assertions");
 }
}
