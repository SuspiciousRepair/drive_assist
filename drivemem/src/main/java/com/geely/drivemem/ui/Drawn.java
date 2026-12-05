package com.geely.drivemem.ui;

import java.util.HashMap;
import java.util.Map;

/** What each part of a screen shows now, as the fingerprint of its data
 * (see {@link Fingerprint}). A screen asks {@link #changed} before it draws
 * a part, and draws it only on true: a part whose data did not change keeps
 * its views (docs/STYLE-GUIDE.md, "A screen changes only what changed").
 *
 * The fingerprint must cover everything the part's drawing reads: its data,
 * and any filter or time it uses. A part drawn again for another reason (a
 * tap) needs no call here: its data is the same, so the fingerprint is too. */
final class Drawn {
    private final Map<String, Long> sigs = new HashMap<>();

    /** True when the part must be drawn: it shows nothing yet, or other
     * data. The part then counts as drawn with this data. */
    boolean changed(String part, long sig) {
        Long old = sigs.put(part, sig);
        return old == null || old != sig;
    }

    /** No part shows known data any more: the next draw of each is real. */
    void forgetAll() { sigs.clear(); }

    boolean isEmpty() { return sigs.isEmpty(); }
}
