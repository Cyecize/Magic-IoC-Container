package com.cyecize.ioc.utils;

import com.cyecize.ioc.annotations.AliasFor;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Discovers annotations directly, via recursive {@link AliasFor} meta-annotations,
 * direct meta-annotation composition, or programmatic alias mappings.
 */
public class AliasFinder {

    private static final ThreadLocal<Map<Class<? extends Annotation>, Set<Class<? extends Annotation>>>> ACTIVE_ALIASES =
            ThreadLocal.withInitial(Collections::emptyMap);

    public static <T> T withAliases(Map<Class<? extends Annotation>, Set<Class<? extends Annotation>>> aliases,
                                    Supplier<T> action) {
        final Map<Class<? extends Annotation>, Set<Class<? extends Annotation>>> previous = ACTIVE_ALIASES.get();
        ACTIVE_ALIASES.set(aliases != null ? aliases : Collections.emptyMap());
        try {
            return action.get();
        } finally {
            if (previous == null || previous.isEmpty()) {
                ACTIVE_ALIASES.remove();
            } else {
                ACTIVE_ALIASES.set(previous);
            }
        }
    }

    public static Class<? extends Annotation> getAliasAnnotation(Annotation declaredAnnotation,
                                                                 Class<? extends Annotation> requiredAnnotation) {
        if (declaredAnnotation == null || requiredAnnotation == null) {
            return null;
        }
        return matchesRecursive(declaredAnnotation.annotationType(), requiredAnnotation, new HashSet<>())
                ? requiredAnnotation : null;
    }

    public static Annotation getAnnotation(Annotation[] annotations, Class<? extends Annotation> requiredAnnotation) {
        if (annotations == null || requiredAnnotation == null) {
            return null;
        }
        for (Annotation annotation : annotations) {
            if (annotation.annotationType() == requiredAnnotation) {
                return annotation;
            }
        }
        for (Annotation annotation : annotations) {
            if (getAliasAnnotation(annotation, requiredAnnotation) != null) {
                return annotation;
            }
        }
        return null;
    }

    public static boolean isAnnotationPresent(Annotation[] annotations, Class<? extends Annotation> requiredAnnotation) {
        return getAnnotation(annotations, requiredAnnotation) != null;
    }

    /**
     * Finds all occurrences of {@code targetAnnotation} directly or recursively as meta-annotations
     * on the given element's annotations (used e.g. to collect {@code @Import} from {@code @Enable*} annotations).
     */
    public static <A extends Annotation> List<A> findAllMetaAnnotations(Annotation[] annotations,
                                                                        Class<A> targetAnnotation) {
        final List<A> result = new ArrayList<>();
        if (annotations == null || targetAnnotation == null) {
            return result;
        }
        final Set<Class<? extends Annotation>> visited = new HashSet<>();
        for (Annotation annotation : annotations) {
            collectMetaAnnotations(annotation, targetAnnotation, visited, result);
        }
        return result;
    }

    private static <A extends Annotation> void collectMetaAnnotations(Annotation current,
                                                                      Class<A> targetAnnotation,
                                                                      Set<Class<? extends Annotation>> visited,
                                                                      List<A> result) {
        final Class<? extends Annotation> type = current.annotationType();
        if (type == targetAnnotation) {
            result.add(targetAnnotation.cast(current));
            return;
        }
        if (isJavaLangAnnotation(type) || !visited.add(type)) {
            return;
        }
        for (Annotation meta : type.getDeclaredAnnotations()) {
            collectMetaAnnotations(meta, targetAnnotation, visited, result);
        }
    }

    private static boolean matchesRecursive(Class<? extends Annotation> candidate,
                                            Class<? extends Annotation> required,
                                            Set<Class<? extends Annotation>> visited) {
        if (candidate == required) {
            return true;
        }
        if (isJavaLangAnnotation(candidate) || !visited.add(candidate)) {
            return false;
        }

        // 1. Check programmatic aliases registered in ScanningConfiguration (e.g. jakarta.inject.Inject -> Autowired)
        final Set<Class<? extends Annotation>> mappedTargets = ACTIVE_ALIASES.get().get(candidate);
        if (mappedTargets != null) {
            for (Class<? extends Annotation> target : mappedTargets) {
                if (matchesRecursive(target, required, visited)) {
                    return true;
                }
            }
        }

        // 2. Check @AliasFor meta-annotation
        final AliasFor aliasFor = candidate.getAnnotation(AliasFor.class);
        if (aliasFor != null && matchesRecursive(aliasFor.value(), required, visited)) {
            return true;
        }

        // 3. Check direct meta-annotation composition (e.g. @RestController annotated with @Controller / @Service)
        for (Annotation meta : candidate.getDeclaredAnnotations()) {
            if (!isJavaLangAnnotation(meta.annotationType())
                    && matchesRecursive(meta.annotationType(), required, visited)) {
                return true;
            }
        }

        return false;
    }

    private static boolean isJavaLangAnnotation(Class<? extends Annotation> type) {
        final String name = type.getName();
        return name.startsWith("java.lang.annotation.");
    }
}
