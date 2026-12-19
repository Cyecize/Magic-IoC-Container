package com.cyecize.ioc.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Imports one or more configuration classes, service classes, or {@link com.cyecize.ioc.handlers.ServiceRegistrar}
 * implementations into the Magic IoC container. Can also be placed as a meta-annotation on custom
 * {@code @Enable*} annotations.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
public @interface Import {
    Class<?>[] value();
}
