package io.devflow.ai.internal.ask;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Finds people by the way their names are used: "Bảo" or "Quốc Bảo" for Nguyễn Quốc Bảo, "John" for John Smith.
 * The end of a name always counts; its beginning only when the name is written without accents, because a Vietnamese
 * name begins with the family name.
 */
final class PeopleNames {
    private record Person(UUID id, List<Words.Folded> name, boolean western) {
    }

    private final List<Person> people = new ArrayList<>();
    /** Nobody types more words of a name than this. */
    private static final int MAX_WORDS = 8;
    private int longest;

    PeopleNames(Map<UUID, String> names) {
        names.forEach((id, name) -> {
            List<Words.Folded> words = Words.folded(name);
            if (!words.isEmpty()) {
                people.add(new Person(id, words, words.stream().noneMatch(Words.Folded::marked)));
                longest = Math.min(MAX_WORDS, Math.max(longest, words.size()));
            }
        });
    }

    int longest() {
        return longest;
    }

    /**
     * Everybody whom these typed words may mean. A complete name of several words means only the people called exactly
     * that.
     *
     * @param loose whether accents may also be missing in the name, for words that can hardly be anything but a name
     */
    Set<UUID> find(List<Words.Folded> typed, boolean loose) {
        var exact = new TreeSet<UUID>();
        var partly = new TreeSet<UUID>();
        for (Person person : people) {
            int more = person.name().size() - typed.size();
            if (more < 0) {
                continue;
            }
            if (same(typed, person.name().subList(more, person.name().size()), loose)
                    || person.western() && same(typed, person.name().subList(0, typed.size()), loose)) {
                (more == 0 && typed.size() > 1 ? exact : partly).add(person.id());
            }
        }
        return exact.isEmpty() ? partly : exact;
    }

    private static boolean same(List<Words.Folded> typed, List<Words.Folded> name, boolean loose) {
        for (int i = 0; i < typed.size(); i++) {
            Words.Folded word = typed.get(i);
            Words.Folded part = name.get(i);
            if (!Words.same(word, part, false)
                    && !(loose && Words.same(part, word, false))) {
                return false;
            }
        }
        return true;
    }
}
