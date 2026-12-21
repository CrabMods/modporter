package com.modporter.compat.forge1122;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/** Behavioral compatibility for the retired Iterable-to-list Cartesian API; no registry state. */
public final class LegacyCartesian {
    private LegacyCartesian() {}

    public static <T> Iterable<List<T>> tuples(Iterable<? extends Iterable<? extends T>> axes) {
        List<Iterable<? extends T>> sources = new ArrayList<>();
        for (Iterable<? extends T> axis : axes) sources.add(axis);
        if (sources.isEmpty()) return () -> Collections.<List<T>>singletonList(Arrays.asList()).iterator();
        return () -> new Traversal<>(sources);
    }

    private static final class Traversal<T> implements Iterator<List<T>> {
        private static final int BEFORE_FIRST_CHECK = -2;
        private static final int FINISHED = -1;
        private final List<Iterable<? extends T>> sources;
        private final Iterator<?>[] visits;
        private final Object[] pending;
        private int axis = BEFORE_FIRST_CHECK;

        private Traversal(List<Iterable<? extends T>> sources) {
            this.sources = sources;
            this.visits = new Iterator<?>[sources.size()];
            for (int i=0;i<visits.length;i++) visits[i] = sources.get(i).iterator();
            this.pending = new Object[sources.size()];
        }

        private void stop() {
            axis = FINISHED;
            Arrays.fill(visits, null);
            Arrays.fill(pending, null);
        }

        @Override
        public boolean hasNext() {
            if (axis == BEFORE_FIRST_CHECK) {
                axis = 0;
                for (Iterator<?> visit : visits) {
                    if (!visit.hasNext()) { stop(); break; }
                }
                // A genuine legacy first check reports true even if an empty axis ended traversal.
                return true;
            }
            if (axis < 0) return false;
            if (axis < visits.length) return true;
            for (axis = visits.length - 1; axis >= 0; axis--) {
                if (visits[axis].hasNext()) return true;
                if (axis == 0) { stop(); return false; }
                Iterator<?> reset = sources.get(axis).iterator();
                visits[axis] = reset;
                if (!reset.hasNext()) { stop(); return false; }
            }
            return false;
        }

        @Override
        @SuppressWarnings({"unchecked","rawtypes"})
        public List<T> next() {
            if (!hasNext()) throw new NoSuchElementException();
            while (axis < visits.length) {
                pending[axis] = visits[axis].next();
                axis++;
            }
            // Each row has a distinct mutable fixed-size list and retains payload identity.
            return (List)Arrays.asList(pending.clone());
        }

        @Override
        public void remove() { throw new UnsupportedOperationException(); }
    }
}
