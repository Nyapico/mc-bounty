package net.domcraft.bounty;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
/** A fault suppresses fresh source DB attempts for 30 seconds. No receipts are replayed. */
final class SourceCircuit {
    private final LongSupplier clock; private long resumeAt; private boolean paused;
    SourceCircuit(){this(System::nanoTime);}
    SourceCircuit(LongSupplier clock){this.clock=clock;}
    synchronized void recordFault(){resumeAt=clock.getAsLong()+TimeUnit.SECONDS.toNanos(30);paused=true;}
    synchronized boolean blocked(){
        if(!paused)return false;
        if(clock.getAsLong()-resumeAt<0)return true;
        paused=false;return false;
    }
}
