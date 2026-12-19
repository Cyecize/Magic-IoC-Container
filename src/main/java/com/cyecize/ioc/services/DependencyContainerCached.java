package com.cyecize.ioc.services;

import com.cyecize.ioc.models.ServiceDetails;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class DependencyContainerCached extends DependencyContainerInternal {

    private record ServiceKey(Class<?> serviceType, String normalizedInstanceName) {
        static ServiceKey of(Class<?> type, String name) {
            return new ServiceKey(type, name == null ? "" : name.toLowerCase(Locale.ROOT));
        }
    }

    private final Map<ServiceKey, Optional<ServiceDetails>> cachedServices;

    private final Map<Class<?>, Collection<ServiceDetails>> cachedImplementations;

    private final Map<Class<? extends Annotation>, Collection<ServiceDetails>> cachedServicesByAnnotation;

    public DependencyContainerCached(Set<Class<?>> locatedClasses, List<ServiceDetails> serviceDetails) {
        this.cachedServices = new ConcurrentHashMap<>();
        this.cachedImplementations = new ConcurrentHashMap<>();
        this.cachedServicesByAnnotation = new ConcurrentHashMap<>();
        this.init(locatedClasses, serviceDetails);
    }

    @Override
    public ServiceDetails getServiceDetails(Class<?> serviceType) {
        return this.getServiceDetails(serviceType, null);
    }

    @Override
    public ServiceDetails getServiceDetails(Class<?> serviceType, String instanceName) {
        final ServiceKey key = ServiceKey.of(serviceType, instanceName);
        return this.cachedServices
                .computeIfAbsent(key, k -> Optional.ofNullable(super.getServiceDetails(serviceType, instanceName)))
                .orElse(null);
    }

    @Override
    public Collection<ServiceDetails> getImplementations(Class<?> serviceType) {
        return this.cachedImplementations.computeIfAbsent(serviceType, super::getImplementations);
    }

    @Override
    public Collection<ServiceDetails> getServicesByAnnotation(Class<? extends Annotation> annotationType) {
        return this.cachedServicesByAnnotation.computeIfAbsent(annotationType, super::getServicesByAnnotation);
    }
}
