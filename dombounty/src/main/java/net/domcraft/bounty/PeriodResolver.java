package net.domcraft.bounty;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Half-open periods; all business boundaries are 05:00 Asia/Tokyo. */
public final class PeriodResolver {
    public enum Type { DAILY, WEEKLY, MONTHLY }
    public record Window(Type type, Instant start, Instant end) {
        public UUID id() { return UUID.nameUUIDFromBytes(("bounty:v1:"+type+":"+start).getBytes(StandardCharsets.UTF_8)); }
        public boolean contains(Instant instant) { return !instant.isBefore(start) && instant.isBefore(end); }
        public boolean claimable(Instant instant) { return instant.isBefore(end.plus(Duration.ofHours(24))); }
    }
    public static Window current(Type type, Instant now) {
        var shifted = now.atZone(ZoneId.of("Asia/Tokyo")).minusHours(5);
        LocalDate date = shifted.toLocalDate();
        date = switch(type) {
            case DAILY -> date;
            case WEEKLY -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case MONTHLY -> date.withDayOfMonth(1);
        };
        LocalDate next = switch(type) { case DAILY -> date.plusDays(1); case WEEKLY -> date.plusWeeks(1); case MONTHLY -> date.plusMonths(1); };
        var zone=ZoneId.of("Asia/Tokyo");
        return new Window(type,date.atTime(5,0).atZone(zone).toInstant(),next.atTime(5,0).atZone(zone).toInstant());
    }
    private PeriodResolver() {}
}
