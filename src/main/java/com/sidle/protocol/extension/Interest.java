package com.sidle.protocol.extension;

import java.util.Set;

/** Local interest-storage seam. */
public interface Interest {
    void set(String key);

    void remove(String key);

    Set<String> all();

    boolean contains(String key);
}
