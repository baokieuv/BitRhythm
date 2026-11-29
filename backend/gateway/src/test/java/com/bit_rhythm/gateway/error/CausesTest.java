package com.bit_rhythm.gateway.error;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class CausesTest {

    /** Builds a chain of {@code wrappers} RuntimeExceptions around {@code root}. */
    private static Throwable wrap(Throwable root, int wrappers) {
        Throwable current = root;
        for (int i = 0; i < wrappers; i++) {
            current = new RuntimeException("wrapper-" + i, current);
        }
        return current;
    }

    @Test
    void nullThrowableMatchesNothing() {
        assertFalse(Causes.has(null, Exception.class));
        assertFalse(Causes.hasClassNamed(null, "java.lang.Exception"));
    }

    @Test
    void matchesTheThrowableItself() {
        assertTrue(Causes.has(new SocketTimeoutException(), SocketTimeoutException.class));
    }

    @Test
    void matchesSubclassesByInstanceOf() {
        // ConnectException extends SocketException extends IOException
        assertTrue(Causes.has(new ConnectException("refused"), IOException.class));
    }

    @Test
    void doesNotMatchASiblingType() {
        assertFalse(Causes.has(new SocketTimeoutException(), ConnectException.class));
    }

    @Test
    void findsACauseDeepInsideWrappers() {
        assertTrue(Causes.has(wrap(new ConnectException(), 5), ConnectException.class));
    }

    @Test
    void matchAtDepth14IsFoundButDepth15IsNot() {
        // MAX_DEPTH = 15 -> the 15 outermost throwables (depth 0..14) are inspected.
        assertTrue(Causes.has(wrap(new ConnectException(), 14), ConnectException.class));
        assertFalse(Causes.has(wrap(new ConnectException(), 15), ConnectException.class));
    }

    @Test
    void circularCauseChainTerminates() {
        Exception a = new Exception("a");
        Exception b = new Exception("b", a);
        a.initCause(b);                       // a -> b -> a -> ...

        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> {
            assertFalse(Causes.has(a, ConnectException.class));
            assertFalse(Causes.hasClassNamed(a, "does.not.Exist"));
        });
    }

    @Test
    void hasClassNamedMatchesTheExactClassOnly() {
        Throwable chain = wrap(new ConnectException(), 2);

        assertTrue(Causes.hasClassNamed(chain, "java.net.ConnectException"));
        assertTrue(Causes.hasClassNamed(chain, "java.lang.RuntimeException"));
        // superclass names do not match: matching is on the concrete class
        assertFalse(Causes.hasClassNamed(chain, "java.io.IOException"));
        assertFalse(Causes.hasClassNamed(chain, "ConnectException"));
    }

    @Test
    void hasClassNamedRespectsTheDepthLimit() {
        assertTrue(Causes.hasClassNamed(wrap(new ConnectException(), 14), "java.net.ConnectException"));
        assertFalse(Causes.hasClassNamed(wrap(new ConnectException(), 15), "java.net.ConnectException"));
    }
}
