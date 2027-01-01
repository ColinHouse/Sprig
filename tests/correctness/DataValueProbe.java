import sprig.runtime.TestDifference;
import sprig.runtime.SprigMutableList;
import sprig.runtime.SprigMutableMap;

public final class DataValueProbe {
    private static SprigMutableList<Object> loop(int label) {
        var items = new SprigMutableList<Object>();
        var map = new SprigMutableMap<String, Object>();
        map.set("back", items);
        items.append(map);
        items.append(label);
        return items;
    }

    public static void main(String[] args) {
        var key = SprigMutableList.ofItems(7L);
        var source = new java.util.LinkedHashMap<SprigMutableList<Long>, String>();
        source.put(key, "kept");
        var copy = sprig.runtime.jvm.HostCollections.mapSnapshot(source);
        var readOnly = new sprig.runtime.SprigMap<>(source);
        var writable = new SprigMutableMap<>(source);
        key.append(8L);
        if (!copy.containsKey(SprigMutableList.ofItems(7L))) throw new AssertionError("adapted key changed");
        if (!readOnly.containsKey(SprigMutableList.ofItems(7L))
                || !writable.containsKey(SprigMutableList.ofItems(7L))) {
            throw new AssertionError("map constructor retained a shared key");
        }
        sprig.runtime.jvm.HostCollections.mapCopy(copy).keySet().iterator().next().clear();
        if (!copy.containsKey(SprigMutableList.ofItems(7L))) throw new AssertionError("exported key escaped");

        var raw = SprigMutableList.ofItems(2L);
        var literal = sprig.runtime.SprigMap.<SprigMutableList<Long>, String>ofEntries(raw, "kept");
        var mutable = SprigMutableMap.<SprigMutableList<Long>, String>ofEntries(raw, "first");
        var inserted = new SprigMutableMap<SprigMutableList<Long>, String>();
        inserted.set(raw, "second");
        raw.clear();
        var saved = SprigMutableList.ofItems(2L);
        if (!literal.containsKey(saved) || !mutable.containsKey(saved) || !inserted.containsKey(saved)) {
            throw new AssertionError("Java caller changed a collection key");
        }

        var a = loop(1);
        var b = loop(1);
        var c = loop(2);
        if (!a.equals(b) || !b.equals(a) || a.equals(c)) throw new AssertionError("cyclic equality");
        if (a.hashCode() != b.hashCode()) throw new AssertionError("cyclic hash");
        String detail = TestDifference.detail(a, c);
        if (!detail.contains("cycle")) throw new AssertionError("unbounded test difference " + detail);
        b.set(1, 2);
        if (a.equals(b) || !b.equals(c)) throw new AssertionError("guard escaped the comparison");
        if (c.hashCode() != b.hashCode()) throw new AssertionError("guard escaped hashing");
    }
}
