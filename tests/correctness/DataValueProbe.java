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
