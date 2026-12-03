package cc.crates.service;

import java.security.SecureRandom;

/** Injectable randomness so selection is testable; production uses SecureRandom. */
@FunctionalInterface
public interface RandomSource {
    /** @return uniform integer in [0, bound) */
    int nextInt(int bound);

    static RandomSource secure() {
        SecureRandom r = new SecureRandom();
        return r::nextInt;
    }
}
