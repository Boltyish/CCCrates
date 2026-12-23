package cc.votes;

import java.util.List;

/**
 * One server list. {@code services} are the service names its votes arrive with (compared without case), {@code hours} is how long the same
 * name must wait on this site before another vote counts, {@code reward} is false for a list whose rules forbid vote rewards.
 */
public record Site(String id, String name, String url, List<String> services, int hours, boolean reward, String icon, String note) {
    public boolean sends(String service) { return services.stream().anyMatch(s -> s.equalsIgnoreCase(service)); }
}
