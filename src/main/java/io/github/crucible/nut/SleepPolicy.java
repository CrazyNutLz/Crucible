package io.github.crucible.nut;

import java.util.HashSet;
import java.util.Set;

/** Pure policy. "all-private" still requires an exact provider and save-folder match. */
final class SleepPolicy {
    final boolean all;
    final Set<Integer> ids, excluded;
    private final long spacing;
    private boolean throttled;
    private long last;

    SleepPolicy(String scope, String list, String exclude, int seconds) {
        if (!"all-private".equals(scope) && !"listed".equals(scope)) throw new IllegalArgumentException();
        all="all-private".equals(scope);
        ids=parse(list);
        excluded=parse(exclude);
        if (seconds<30 || seconds>3600) throw new IllegalArgumentException();
        spacing=1000000000L*seconds;
    }
    private static Set<Integer> parse(String values) {
        Set<Integer> out=new HashSet<>();
        if (!values.trim().isEmpty()) for (String value:values.split(",",-1)) {
            if (!value.trim().matches("[1-9][0-9]{0,8}")) throw new IllegalArgumentException();
            int id=Integer.parseInt(value.trim());
            if (id<=1) throw new IllegalArgumentException();
            out.add(id);
        }
        return out;
    }
    boolean accepts(int id) { return id>1 && (all || ids.contains(id)); }
    boolean canPause(int id) { return accepts(id) && !excluded.contains(id); }
    boolean available(long now) { return !throttled || now-last>=spacing; }
    void completed(long now) { last=now; throttled=true; }
}