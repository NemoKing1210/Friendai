package dev.friendai.agent.autonomy;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded observed maintenance opportunities at the established base: known dark spots, crop plots short of seeds,
 * full storage containers with a permitted alternative and working furnaces low on fuel. Unknown or unapproved areas
 * produce no site, so free time never starts a speculative repair outside what it actually inspected.
 */
public record MaintenanceFacts(
        List<Site> darkSites,
        List<Site> farmSites,
        List<Site> storageSites,
        List<Site> fuelSites,
        boolean homeKnown,
        boolean estateInspected) {
    public enum Kind {
        LIGHT,
        FARM,
        STORAGE,
        FUEL
    }

    /** One known site to restore, with its exact world position and a short diagnostic label. */
    public record Site(
            Kind kind,
            int x,
            int y,
            int z,
            String detail,
            String item,
            int count,
            int targetX,
            int targetY,
            int targetZ,
            String place) {
        public Site {
            kind = kind == null ? Kind.LIGHT : kind;
            detail = detail == null ? "" : detail.strip();
            item = item == null ? "" : item.strip();
            count = Math.max(0, count);
            place = place == null ? "" : place.strip();
        }

        public Site(Kind kind, int x, int y, int z, String detail) {
            this(kind, x, y, z, detail, "", 0, 0, 0, 0, "");
        }
    }

    public static final MaintenanceFacts NONE = new MaintenanceFacts(List.of(), false, false);

    /** The original dark-site shape, kept for callers and fixtures that predate the other observed maintenance. */
    public MaintenanceFacts(List<Site> darkSites, boolean homeKnown, boolean estateInspected) {
        this(darkSites, List.of(), List.of(), List.of(), homeKnown, estateInspected);
    }

    public MaintenanceFacts {
        darkSites = keep(darkSites, Kind.LIGHT);
        farmSites = keep(farmSites, Kind.FARM);
        storageSites = keep(storageSites, Kind.STORAGE);
        fuelSites = keep(fuelSites, Kind.FUEL);
    }

    private static List<Site> keep(List<Site> sites, Kind kind) {
        List<Site> kept = new ArrayList<>();
        if (sites != null) {
            for (Site site : sites) {
                if (site != null && site.kind() == kind && kept.size() < 4) kept.add(site);
            }
        }
        return List.copyOf(kept);
    }

    public boolean hasDarkSite() {
        return !darkSites.isEmpty();
    }

    public Site firstDarkSite() {
        return darkSites.isEmpty() ? null : darkSites.getFirst();
    }

    public boolean hasFarmSite() {
        return !farmSites.isEmpty();
    }

    public Site firstFarmSite() {
        return farmSites.isEmpty() ? null : farmSites.getFirst();
    }

    public boolean hasStorageSite() {
        return !storageSites.isEmpty();
    }

    public Site firstStorageSite() {
        return storageSites.isEmpty() ? null : storageSites.getFirst();
    }

    public boolean hasFuelSite() {
        return !fuelSites.isEmpty();
    }

    public Site firstFuelSite() {
        return fuelSites.isEmpty() ? null : fuelSites.getFirst();
    }
}
