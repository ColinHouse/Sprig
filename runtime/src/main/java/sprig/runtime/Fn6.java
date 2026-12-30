package sprig.runtime;

@FunctionalInterface
public interface Fn6<A, B, C, D, E, F, R> {
    R apply(A a, B b, C c, D d, E e, F f);
}
