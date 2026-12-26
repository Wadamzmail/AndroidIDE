package openjdk.tools.javac.model;

import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.annotation.IncompleteAnnotationException;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Implements an annotation from a map of its element values, as the JDK's internal
 * sun.reflect.annotation package does. Android does not have that package.
 */
final class AnnotationInvocationHandler implements InvocationHandler {

    private final Class<? extends Annotation> type;
    private final Map<String, Object> values;

    private AnnotationInvocationHandler(Class<? extends Annotation> type, Map<String, Object> values) {
        this.type = type;
        this.values = values;
    }

    static Annotation newProxy(Class<? extends Annotation> type, Map<String, Object> values) {
        return (Annotation) Proxy.newProxyInstance(
            type.getClassLoader(), new Class<?>[] {type}, new AnnotationInvocationHandler(type, values));
    }

    /** The class of the value that a method returning {@code type} has in the map. */
    static Class<?> boxed(Class<?> type) {
        return type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0).getClass() : type;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if (method.getParameterCount() == 1) {
            return equalTo(proxy, args[0]);
        }
        switch (name) {
            case "toString":
                return describe();
            case "hashCode":
                return hash();
            case "annotationType":
                return type;
        }

        Object value = values.get(name);
        if (value == null) {
            throw new IncompleteAnnotationException(type, name);
        }
        if (value instanceof ExceptionProxy) {
            throw ((ExceptionProxy) value).generateException();
        }
        return value.getClass().isArray() ? copyOf(value) : value;
    }

    /** As {@link Annotation#equals} defines it. */
    private boolean equalTo(Object proxy, Object other) throws IllegalAccessException {
        if (proxy == other) {
            return true;
        }
        if (!type.isInstance(other)) {
            return false;
        }
        for (Method element : type.getDeclaredMethods()) {
            if (element.getParameterCount() != 0 || element.isSynthetic()) {
                continue;
            }
            Object theirs;
            try {
                element.setAccessible(true);
                theirs = element.invoke(other);
            } catch (InvocationTargetException e) {
                return false;
            }
            if (!Arrays.deepEquals(new Object[] {values.get(element.getName())}, new Object[] {theirs})) {
                return false;
            }
        }
        return true;
    }

    /** As {@link Annotation#hashCode} defines it. */
    private int hash() {
        int hash = 0;
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Object value = e.getValue();
            // The hash of a one-element array is 31 plus the hash of the element.
            int valueHash = Arrays.deepHashCode(new Object[] {value}) - 31;
            hash += (127 * e.getKey().hashCode()) ^ valueHash;
        }
        return hash;
    }

    private String describe() {
        return values.entrySet().stream()
            .map(e -> e.getKey() + "=" + describe(e.getValue()))
            .collect(Collectors.joining(", ", "@" + type.getCanonicalName() + "(", ")"));
    }

    private static String describe(Object value) {
        if (value.getClass().isArray()) {
            return IntStream.range(0, Array.getLength(value))
                .mapToObj(i -> describe(Array.get(value, i)))
                .collect(Collectors.joining(", ", "{", "}"));
        }
        return value instanceof String ? '"' + (String) value + '"' : value.toString();
    }

    private static Object copyOf(Object array) {
        int length = Array.getLength(array);
        Object copy = Array.newInstance(array.getClass().getComponentType(), length);
        System.arraycopy(array, 0, copy, 0, length);
        return copy;
    }

    /** Stands in for a value that cannot be produced: reading the element throws. */
    abstract static class ExceptionProxy implements Serializable {
        private static final long serialVersionUID = 1;

        protected abstract RuntimeException generateException();
    }

    static final class EnumConstantNotPresentExceptionProxy extends ExceptionProxy {
        private static final long serialVersionUID = 1;

        private final Class<? extends Enum<?>> enumType;
        private final String constName;

        EnumConstantNotPresentExceptionProxy(Class<? extends Enum<?>> enumType, String constName) {
            this.enumType = enumType;
            this.constName = constName;
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        protected RuntimeException generateException() {
            return new EnumConstantNotPresentException((Class) enumType, constName);
        }

        @Override
        public String toString() {
            return constName + " /* Warning: constant not present! */";
        }
    }
}
