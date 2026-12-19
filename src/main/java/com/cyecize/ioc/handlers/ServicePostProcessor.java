package com.cyecize.ioc.handlers;

import com.cyecize.ioc.models.ServiceDetails;

/**
 * Lifecycle hook invoked around service/bean instantiation, allowing plugins to inspect,
 * wrap, or register initialized beans (e.g. {@code @Scheduled} method registration).
 */
public interface ServicePostProcessor {

    default Object postProcessBeforeInitialization(Object instance, ServiceDetails serviceDetails) {
        return instance;
    }

    default Object postProcessAfterInitialization(Object instance, ServiceDetails serviceDetails) {
        return instance;
    }
}
