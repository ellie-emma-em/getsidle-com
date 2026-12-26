package com.sidle.protocol.test;

/** Tiny dependency-free test harness; every check runs on a stock JDK. */
public final class Harness {
    @FunctionalInterface
    public interface CheckedRunnable {
        void run() throws Exception;
    }

    private static int passed;
    private static int failed;

    private Harness() {
    }

    public static void test(String name, CheckedRunnable body) {
        try {
            body.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Throwable failure) {
            failed++;
            System.err.println("FAIL " + name + ": " + failure);
            failure.printStackTrace(System.err);
        }
    }

    public static void assertTrue(boolean condition) {
        if (!condition) {
            throw new AssertionError("Expected true");
        }
    }

    public static void assertFalse(boolean condition) {
        if (condition) {
            throw new AssertionError("Expected false");
        }
    }

    public static void assertEquals(Object expected, Object actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("Expected <" + expected + "> but was <" + actual + ">");
        }
    }

    /**
     * The same assertions with a sentence for the failure. Worth having: a failing test that says only
     * "expected false" sends whoever reads it back to the source to find out which of five things broke.
     */
    public static void assertTrue(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError("Expected true: " + what);
        }
    }

    public static void assertFalse(boolean condition, String what) {
        if (condition) {
            throw new AssertionError("Expected false: " + what);
        }
    }

    public static void assertEquals(Object expected, Object actual, String what) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("Expected <" + expected + "> but was <" + actual + ">: " + what);
        }
    }

    public static void assertNull(Object actual) {
        if (actual != null) {
            throw new AssertionError("Expected null but was <" + actual + ">");
        }
    }

    public static void assertSame(Object expected, Object actual) {
        if (expected != actual) {
            throw new AssertionError("Expected the same instance");
        }
    }

    public static void assertSame(Object expected, Object actual, String what) {
        if (expected != actual) {
            throw new AssertionError("Expected the same instance: " + what);
        }
    }

    public static void assertNotSame(Object unexpected, Object actual) {
        if (unexpected == actual) {
            throw new AssertionError("Expected different instances");
        }
    }

    public static void assertNotSame(Object unexpected, Object actual, String what) {
        if (unexpected == actual) {
            throw new AssertionError("Expected different instances: " + what);
        }
    }

    public static <T extends Throwable> T assertThrows(Class<T> expected, CheckedRunnable body) {
        try {
            body.run();
        } catch (Throwable actual) {
            if (expected.isInstance(actual)) {
                return expected.cast(actual);
            }
            throw new AssertionError("Expected " + expected.getName() + " but caught " + actual, actual);
        }
        throw new AssertionError("Expected " + expected.getName() + " but nothing was thrown");
    }

    public static void finish() {
        System.out.println("\nTest result: " + passed + " passed, " + failed + " failed");
        if (failed != 0) {
            throw new AssertionError(failed + " test(s) failed");
        }
    }
}
