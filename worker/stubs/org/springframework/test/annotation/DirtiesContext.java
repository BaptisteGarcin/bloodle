package org.springframework.test.annotation;
public @interface DirtiesContext {
    enum HierarchyMode { EXHAUSTIVE, CURRENT_LEVEL }
}
