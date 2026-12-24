package dev.friendai.agent.autonomy;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded observed maintenance opportunities at the established base: known dark spots inside the home estate that a
 * carried torch can light. Unknown or unapproved areas produce no site, so free time never starts a speculative
 * repair outside what it actually inspected.
 */
public record MaintenanceFacts(List<Site> darkSites, boolean homeKnown, boolean estateInspected) {
    public enum Kind {
        LIGHT
    }

    /** One known site to restore, with its exact world position and a short diagnostic label. */
    public record Site(Kind kind, int x, int y, int z, String detail) {
        public Site {
            kind = kind == null ? Kind.LIGHT : kind;
            detail = detail == null ? "" : detail.strip();
        }
    }

    public static final MaintenanceFacts NONE = new MaintenanceFacts(List.of(), false, false);

    public MaintenanceFacts {
        List<Site> kept = new ArrayList<>();
        if (darkSites != null) {
            for (Site site : darkSites) {
                if (site != null && kept.size() < 4) kept.add(site);
            }
        }
        darkSites = List.copyOf(kept);
    }

    public boolean hasDarkSite() {
        return !darkSites.isEmpty();
    }

    public Site firstDarkSite() {
        return darkSites.isEmpty() ? null : darkSites.getFirst();
    }
}
