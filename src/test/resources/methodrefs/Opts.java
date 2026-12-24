import java.util.ArrayList;
import java.util.Collection;

class Opts {
    private final Collection<Group> groups = new ArrayList<>();

    Collection<Group> getGroups() {
        return groups;
    }

    Opts addGroup(Group group) {
        groups.add(group);
        return this;
    }

    Opts addAll(Opts other) {
        other.getGroups().forEach(this::addGroup);
        return this;
    }
}
