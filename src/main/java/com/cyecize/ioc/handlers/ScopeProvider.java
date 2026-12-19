package com.cyecize.ioc.handlers;

import com.cyecize.ioc.models.ServiceDetails;

import java.util.function.Supplier;

/**
 * Pluggable scope provider SPI for backing scoped proxies (e.g. thread-local REQUEST or SESSION scopes)
 * without mutating a global {@link ServiceDetails#getActualInstance()} field.
 */
@FunctionalInterface
public interface ScopeProvider {

    /**
     * Returns the scoped instance for the given service, invoking {@code objectFactory}
     * if no instance exists yet in the current scope context.
     */
    Object get(ServiceDetails serviceDetails, Supplier<Object> objectFactory);
}
