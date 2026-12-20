package dev.friendai.features.animals.minecraft;

import dev.friendai.features.animals.HorseBond;
import dev.friendai.features.animals.HorseBondBook;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Owner-scoped companion horse bond access for tools and tasks; persistence lives in the bond book store. */
public final class HorseBondService {
    private final Function<UUID, HorseBondBook> books;

    public HorseBondService(Function<UUID, HorseBondBook> books) {
        this.books = Objects.requireNonNull(books, "books");
    }

    public HorseBondBook book(UUID owner) {
        return books.apply(owner);
    }

    public Optional<HorseBond.Bond> bond(UUID owner) {
        if (owner == null) return Optional.empty();
        return book(owner).bond();
    }

    /** Keeps at most one companion horse bond per owner; a new tame replaces the previous record. */
    public HorseBond.Bond record(UUID owner, HorseBond.Bond bond, long now) {
        if (owner == null || bond == null) throw new IllegalArgumentException("owner and bond are required");
        return book(owner).adopt(bond, now);
    }

    public boolean see(UUID owner, UUID entityUuid, String dimension, int x, int y, int z, boolean saddled, long now) {
        if (owner == null) return false;
        return book(owner).see(entityUuid, dimension, x, y, z, saddled, now);
    }
}
