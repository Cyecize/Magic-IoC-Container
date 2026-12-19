package com.cyecize.ioc.services;

import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.exceptions.BeanInstantiationException;
import com.cyecize.ioc.handlers.ServicePostProcessor;
import com.cyecize.ioc.models.DependencyParam;
import com.cyecize.ioc.models.DependencyParamCollection;
import com.cyecize.ioc.models.EnqueuedServiceDetails;
import com.cyecize.ioc.models.ServiceBeanDetails;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.utils.ObjectInstantiationUtils;
import com.cyecize.ioc.utils.ProxyUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * {@link ServicesInstantiationService} implementation with {@link ServicePostProcessor} lifecycle support.
 */
public class ServicesInstantiationServiceImpl implements ServicesInstantiationService {

    private final DependencyResolveService dependencyResolveService;
    private final List<ServicePostProcessor> configuredPostProcessors;

    public ServicesInstantiationServiceImpl(DependencyResolveService dependencyResolveService) {
        this(dependencyResolveService, Collections.emptyList());
    }

    public ServicesInstantiationServiceImpl(DependencyResolveService dependencyResolveService,
                                            List<ServicePostProcessor> configuredPostProcessors) {
        this.dependencyResolveService = dependencyResolveService;
        this.configuredPostProcessors = configuredPostProcessors != null
                ? new ArrayList<>(configuredPostProcessors) : new ArrayList<>();
    }

    @Override
    public Collection<ServiceDetails> instantiateServicesAndBeans(Set<ServiceDetails> mappedServices) {
        final List<EnqueuedServiceDetails> enqueuedServiceDetails = this.dependencyResolveService
                .resolveDependencies(mappedServices);

        final Set<ServiceDetails> allServicesAndBeans = new LinkedHashSet<>();
        final List<ServicePostProcessor> activeProcessors = new ArrayList<>(this.configuredPostProcessors);

        for (EnqueuedServiceDetails service : enqueuedServiceDetails) {
            this.instantiateService(service, activeProcessors);
            final ServiceDetails sd = service.getServiceDetails();
            allServicesAndBeans.add(sd);
            if (sd.getActualInstance() instanceof ServicePostProcessor discovered
                    && !activeProcessors.contains(discovered)) {
                activeProcessors.add(discovered);
            }
            if (sd.getBeans() != null) {
                for (ServiceBeanDetails bean : sd.getBeans()) {
                    allServicesAndBeans.add(bean);
                    if (bean.getActualInstance() instanceof ServicePostProcessor discovered
                            && !activeProcessors.contains(discovered)) {
                        activeProcessors.add(discovered);
                    }
                }
            }
        }

        // Invoke postProcessAfterInitialization across all managed services once all processors are active
        if (!activeProcessors.isEmpty()) {
            for (ServiceDetails sd : allServicesAndBeans) {
                if (sd.getScopeProvider() != null || sd.getActualInstance() == null) {
                    continue;
                }
                if (sd.getActualInstance() instanceof ServicePostProcessor) {
                    continue;
                }
                Object current = sd.getActualInstance();
                for (ServicePostProcessor processor : activeProcessors) {
                    current = processor.postProcessAfterInitialization(current, sd);
                }
                if (current != sd.getActualInstance()) {
                    sd.setInstance(current);
                }
            }
        }

        return new ArrayList<>(allServicesAndBeans);
    }

    private void instantiateService(EnqueuedServiceDetails enqueuedServiceDetails,
                                    List<ServicePostProcessor> postProcessors) {
        final ServiceDetails serviceDetails = enqueuedServiceDetails.getServiceDetails();
        this.registerResolvedDependencies(enqueuedServiceDetails);

        final boolean alreadyProvided = serviceDetails.getActualInstance() != null;

        if (serviceDetails.getScopeProvider() != null) {
            if (!serviceDetails.hasProxyInstance()) {
                ProxyUtils.createProxyInstance(serviceDetails);
            }
        } else {
            if (!alreadyProvided) {
                Object instance = ObjectInstantiationUtils.createNewInstance(
                        serviceDetails,
                        enqueuedServiceDetails.getConstructorInstances(),
                        enqueuedServiceDetails.getFieldInstances()
                );
                if (!(instance instanceof ServicePostProcessor)) {
                    for (ServicePostProcessor processor : postProcessors) {
                        instance = processor.postProcessBeforeInitialization(instance, serviceDetails);
                    }
                }
                serviceDetails.setInstance(instance);
            }

            if (serviceDetails.getScopeType() == ScopeType.PROXY && !serviceDetails.hasProxyInstance()) {
                ProxyUtils.createProxyInstance(serviceDetails);
            }
        }

        this.registerBeans(serviceDetails, postProcessors);
    }

    private void registerBeans(ServiceDetails serviceDetails, List<ServicePostProcessor> postProcessors) {
        if (serviceDetails.getBeans() == null || serviceDetails.getBeans().isEmpty()) {
            return;
        }

        final Set<ServiceBeanDetails> siblingBeans = Collections.newSetFromMap(new IdentityHashMap<>());
        siblingBeans.addAll(serviceDetails.getBeans());
        final Set<ServiceBeanDetails> instantiated = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<ServiceBeanDetails> visiting = Collections.newSetFromMap(new IdentityHashMap<>());

        for (ServiceBeanDetails beanDetails : serviceDetails.getBeans()) {
            this.instantiateBeanTopologically(beanDetails, siblingBeans, visiting, instantiated, postProcessors);
        }
    }

    private void instantiateBeanTopologically(ServiceBeanDetails beanDetails,
                                              Set<ServiceBeanDetails> siblingBeans,
                                              Set<ServiceBeanDetails> visiting,
                                              Set<ServiceBeanDetails> instantiated,
                                              List<ServicePostProcessor> postProcessors) {
        if (instantiated.contains(beanDetails)) {
            return;
        }
        if (!visiting.add(beanDetails)) {
            throw new BeanInstantiationException(String.format(
                    "Circular @Bean dependency detected within '%s' involving method '%s'.",
                    beanDetails.getRootService().getServiceType().getName(),
                    beanDetails.getOriginMethod().getName()
            ));
        }

        if (beanDetails.getResolvedBeanParams() != null) {
            for (DependencyParam param : beanDetails.getResolvedBeanParams()) {
                if (param instanceof DependencyParamCollection collectionParam) {
                    for (ServiceDetails dep : collectionParam.getCollectionServiceDetails()) {
                        if (dep instanceof ServiceBeanDetails sibling && siblingBeans.contains(sibling)) {
                            this.instantiateBeanTopologically(sibling, siblingBeans, visiting, instantiated, postProcessors);
                        }
                    }
                } else if (param.getServiceDetails() instanceof ServiceBeanDetails sibling
                        && siblingBeans.contains(sibling)) {
                    this.instantiateBeanTopologically(sibling, siblingBeans, visiting, instantiated, postProcessors);
                }
            }
        }

        if (beanDetails.getScopeProvider() != null) {
            if (!beanDetails.hasProxyInstance()) {
                ProxyUtils.createBeanProxyInstance(beanDetails);
            }
        } else {
            if (beanDetails.getActualInstance() == null) {
                Object instance = ObjectInstantiationUtils.createNewInstance(beanDetails);
                if (instance != null && !(instance instanceof ServicePostProcessor)) {
                    for (ServicePostProcessor processor : postProcessors) {
                        instance = processor.postProcessBeforeInitialization(instance, beanDetails);
                    }
                }
                beanDetails.setInstance(instance);
            }
            if (beanDetails.getScopeType() == ScopeType.PROXY && !beanDetails.hasProxyInstance()) {
                ProxyUtils.createBeanProxyInstance(beanDetails);
            }
        }

        visiting.remove(beanDetails);
        instantiated.add(beanDetails);
    }

    private void registerResolvedDependencies(EnqueuedServiceDetails enqueuedServiceDetails) {
        final ServiceDetails serviceDetails = enqueuedServiceDetails.getServiceDetails();
        serviceDetails.setResolvedConstructorParams(enqueuedServiceDetails.getConstructorParams());
        serviceDetails.setResolvedFields(enqueuedServiceDetails.getFieldDependencies());
    }
}
