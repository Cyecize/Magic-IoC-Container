package com.cyecize.ioc.utils;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;

public class GenericsUtils {

    /**
     * Finds the generic type arguments of a given class implementing/extending {@code genericClass},
     * traversing superclasses and super-interfaces safely.
     */
    public static Type[] getGenericTypeArguments(Class<?> cls, Class<?> genericClass) {
        if (cls == null || cls == Object.class) {
            return null;
        }

        for (Type genericInterface : cls.getGenericInterfaces()) {
            if (genericInterface instanceof ParameterizedType pt) {
                if (pt.getRawType() == genericClass) {
                    return pt.getActualTypeArguments();
                }
                if (pt.getRawType() instanceof Class<?> ifaceCls) {
                    final Type[] nested = getGenericTypeArguments(ifaceCls, genericClass);
                    if (nested != null) {
                        return nested;
                    }
                }
            } else if (genericInterface instanceof Class<?> ifaceCls) {
                final Type[] nested = getGenericTypeArguments(ifaceCls, genericClass);
                if (nested != null) {
                    return nested;
                }
            }
        }

        final Type genericSuper = cls.getGenericSuperclass();
        if (genericSuper instanceof ParameterizedType pt) {
            if (pt.getRawType() == genericClass) {
                return pt.getActualTypeArguments();
            }
            if (pt.getRawType() instanceof Class<?> superCls) {
                return getGenericTypeArguments(superCls, genericClass);
            }
        } else if (genericSuper instanceof Class<?> superCls && superCls != Object.class) {
            return getGenericTypeArguments(superCls, genericClass);
        }

        return null;
    }

    /**
     * Resolves the first generic element raw class of a parameterized collection type.
     * Examples:
     *   List&lt;String&gt; -&gt; String.class
     *   List&lt;Map&lt;String, Integer&gt;&gt; -&gt; Map.class
     *   List&lt;? extends Foo&gt; -&gt; Foo.class
     *   List&lt;?&gt; -&gt; Object.class
     */
    public static Class<?> getRawType(ParameterizedType type) {
        final Type[] args = type.getActualTypeArguments();
        if (args.length == 0) {
            return Object.class;
        }
        return resolveRawClass(args[0]);
    }

    public static Class<?> resolveRawClass(Type type) {
        if (type instanceof Class<?> cls) {
            return cls;
        }
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
            return raw;
        }
        if (type instanceof WildcardType wt) {
            final Type[] upperBounds = wt.getUpperBounds();
            if (upperBounds.length > 0) {
                return resolveRawClass(upperBounds[0]);
            }
            return Object.class;
        }
        if (type instanceof TypeVariable<?> tv) {
            final Type[] bounds = tv.getBounds();
            if (bounds.length > 0) {
                return resolveRawClass(bounds[0]);
            }
            return Object.class;
        }
        if (type instanceof GenericArrayType gat) {
            final Class<?> comp = resolveRawClass(gat.getGenericComponentType());
            return java.lang.reflect.Array.newInstance(comp, 0).getClass();
        }
        return Object.class;
    }
}
