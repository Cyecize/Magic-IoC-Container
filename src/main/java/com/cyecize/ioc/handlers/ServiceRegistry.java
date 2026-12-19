package com.cyecize.ioc.handlers;

import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.models.ServiceDetails;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.function.Supplier;

/**
 * Registry exposed to {@link ServiceRegistrar} implementations to programmatically register
 * services, factories, or pre-built instances before dependency resolution.
 */
public interface ServiceRegistry {

    ServiceDetails registerClass(Class<?> serviceType);

    ServiceDetails registerClass(Class<?> serviceType, Annotation annotation);

    <T> ServiceDetails registerInstance(Class<T> serviceType, T instance);

    <T> ServiceDetails registerInstance(Class<T> serviceType, String instanceName, T instance);

    <T> ServiceDetails registerFactory(Class<T> serviceType, Supplier<T> factory, ScopeType scopeType);

    void addServiceDetails(ServiceDetails serviceDetails);

    boolean containsServiceType(Class<?> serviceType);

    Collection<ServiceDetails> getRegisteredServices();
}
