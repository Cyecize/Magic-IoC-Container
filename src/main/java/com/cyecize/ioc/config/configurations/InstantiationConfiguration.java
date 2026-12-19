package com.cyecize.ioc.config.configurations;

import com.cyecize.ioc.config.BaseSubConfiguration;
import com.cyecize.ioc.config.MagicConfiguration;
import com.cyecize.ioc.handlers.DependencyResolver;
import com.cyecize.ioc.handlers.ServicePostProcessor;
import com.cyecize.ioc.models.ServiceDetails;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class InstantiationConfiguration extends BaseSubConfiguration {
    private final Collection<ServiceDetails> providedServices;

    private final Set<DependencyResolver> dependencyResolvers;

    private final List<ServicePostProcessor> servicePostProcessors;

    public InstantiationConfiguration(MagicConfiguration parentConfig) {
        super(parentConfig);
        this.providedServices = new ArrayList<>();
        this.dependencyResolvers = new LinkedHashSet<>();
        this.servicePostProcessors = new ArrayList<>();
    }

    public InstantiationConfiguration addProvidedServices(Collection<ServiceDetails> serviceDetails) {
        this.providedServices.addAll(serviceDetails);
        return this;
    }

    public InstantiationConfiguration addDependencyResolver(DependencyResolver dependencyResolver) {
        this.dependencyResolvers.add(dependencyResolver);
        return this;
    }

    public InstantiationConfiguration addServicePostProcessor(ServicePostProcessor postProcessor) {
        this.servicePostProcessors.add(postProcessor);
        return this;
    }

    public Collection<ServiceDetails> getProvidedServices() {
        return this.providedServices;
    }

    public Set<DependencyResolver> getDependencyResolvers() {
        return this.dependencyResolvers;
    }

    public List<ServicePostProcessor> getServicePostProcessors() {
        return this.servicePostProcessors;
    }
}
