import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import sprig.compiler.sem.JavaTypes;
import sprig.compiler.types.JavaType;
import sprig.compiler.types.NativeType;
import sprig.runtime.SprigList;
import sprig.runtime.jvm.HostCollections;

/** Equal reflective variables can be distinct on concurrent first use (including listCopy in @std/jvm). */
public class ReflectionBindings {
    static class Parent<T> {}
    static class Child<T> extends Parent<T> {}
    record Lookup(TypeVariable<?> child, TypeVariable<?> parent,
                  TypeVariable<?> method, java.lang.reflect.Type result) {}

    public static void main(String[] args) throws Exception {
        int workers = 8;
        var start = new CyclicBarrier(workers);
        var reads = new ArrayList<Future<Lookup>>();
        try (var pool = Executors.newFixedThreadPool(workers)) {
            for (int n = 0; n < workers; n++) {
                reads.add(pool.submit(() -> {
                    var method = HostCollections.class.getMethod("listCopy", SprigList.class);
                    start.await(20, TimeUnit.SECONDS);
                    var child = Child.class.getTypeParameters()[0];
                    var parent = Parent.class.getTypeParameters()[0];
                    var variable = method.getTypeParameters()[0];
                    return new Lookup(child, parent, variable, method.getGenericReturnType());
                }));
            }
        }
        var hierarchy = JavaTypes.hierarchyBindings(Child.class, List.of(NativeType.STRING));
        var bindings = hierarchy.get(Child.class);
        bindings.put(reads.getFirst().get().method(), NativeType.INT);
        var want = new JavaType(ArrayList.class, List.of(NativeType.INT), true);
        for (var read : reads) {
            var lookup = read.get();
            if (bindings.get(lookup.child()) != NativeType.STRING
                    || hierarchy.get(Parent.class).get(lookup.parent()) != NativeType.STRING) {
                throw new AssertionError("Lost the class argument across reflection lookups");
            }
            // The class and the method both declare a T. They must not share an argument.
            var got = JavaTypes.mapValue(lookup.result(), ArrayList.class, bindings);
            if (bindings.get(lookup.method()) != NativeType.INT || !want.equals(got)) {
                throw new AssertionError("Expected " + want + ", got " + got);
            }
        }
    }
}
