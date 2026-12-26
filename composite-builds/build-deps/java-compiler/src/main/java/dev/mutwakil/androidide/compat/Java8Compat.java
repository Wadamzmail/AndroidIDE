package dev.mutwakil.androidide.compat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Java 8 versions of the methods that later JDKs added and this copy of the JDK tools calls. The
 * Android versions the IDE runs on do not all have them.
 */
public final class Java8Compat {

    private Java8Compat() {}

    /** {@code List.of}, except that it accepts nulls. */
    @SafeVarargs
    public static <E> List<E> listOf(E... elements) {
        return Collections.unmodifiableList(Arrays.asList(elements));
    }

    /** {@code Set.of}, except that it accepts nulls and duplicates, and keeps no fixed order. */
    @SafeVarargs
    public static <E> Set<E> setOf(E... elements) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(elements)));
    }

    /** {@code Optional.stream}. */
    public static <T> Stream<T> stream(Optional<T> optional) {
        return optional.isPresent() ? Stream.of(optional.get()) : Stream.empty();
    }

    /** {@code String.isBlank}. */
    public static boolean isBlank(String s) {
        return firstNonWhitespace(s) == s.length();
    }

    /** {@code String.strip}. */
    public static String strip(String s) {
        return stripLeading(stripTrailing(s));
    }

    /** {@code String.stripLeading}. */
    public static String stripLeading(String s) {
        return s.substring(firstNonWhitespace(s));
    }

    /** {@code String.stripTrailing}. */
    public static String stripTrailing(String s) {
        int end = s.length();
        while (end > 0) {
            int c = s.codePointBefore(end);
            if (!Character.isWhitespace(c)) {
                break;
            }
            end -= Character.charCount(c);
        }
        return s.substring(0, end);
    }

    private static int firstNonWhitespace(String s) {
        int start = 0;
        while (start < s.length()) {
            int c = s.codePointAt(start);
            if (!Character.isWhitespace(c)) {
                break;
            }
            start += Character.charCount(c);
        }
        return start;
    }

    /** {@code Objects.checkFromIndexSize}. */
    public static int checkFromIndexSize(int fromIndex, int size, int length) {
        if ((length | fromIndex | size) < 0 || size > length - fromIndex) {
            throw new IndexOutOfBoundsException("Range [" + fromIndex + ", " + fromIndex + " + " + size
                + ") out of bounds for length " + length);
        }
        return fromIndex;
    }

    /** {@code InputStream.readNBytes}: fewer than {@code count} bytes only at the end of the stream. */
    public static byte[] readNBytes(InputStream in, int count) throws IOException {
        byte[] bytes = new byte[count];
        int read = 0;
        while (read < count) {
            int n = in.read(bytes, read, count - read);
            if (n < 0) {
                return Arrays.copyOf(bytes, read);
            }
            read += n;
        }
        return bytes;
    }
}
