package com.cyecize.ioc.services;

import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.models.EnqueuedServiceDetails;
import com.cyecize.ioc.models.ServiceBeanDetails;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.utils.ObjectInstantiationUtils;
import com.cyecize.ioc.utils.ProxyUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * {@link ServicesInstantiationService} implementation.
 */
public class ServicesInstantiationServiceImpl implements ServicesInstantiationService {

    private final DependencyResolveService dependencyResolveService;

    public ServicesInstantiationServiceImpl(DependencyResolveService dependencyResolveService) {
        this.dependencyResolveService = dependencyResolveService;
    }

    @Override
    public Collection<ServiceDetails> instantiateServicesAndBeans(Set<ServiceDetails> mappedServices) {
        final List<EnqueuedServiceDetails> enqueuedServiceDetails = this.dependencyResolveService
                .resolveDependencies(mappedServices);

        final Set<ServiceDetails> allServicesAndBeans = new LinkedHashSet<>();

        for (EnqueuedServiceDetails service : enqueuedServiceDetails) {
            this.instantiateService(service);
            final ServiceDetails sd = service.getServiceDetails();
            allServicesAndBeans.add(sd);
            if (sd.getBeans() != null) {
                allServicesAndBeans.addAll(sd.getBeans());
            }
        }

        return new ArrayList<>(allServicesAndBeans);
    }

    private void instantiateService(EnqueuedServiceDetails enqueuedServiceDetails) {
        final ServiceDetails serviceDetails = enqueuedServiceDetails.getServiceDetails();
        this.registerResolvedDependencies(enqueuedServiceDetails);

        final boolean alreadyProvided = serviceDetails.getActualInstance() != null;

        // If backed by a custom ScopeProvider (e.g. REQUEST/SESSION), create the proxy eagerly
        // without instantiating a bogus startup target outside any active request/session!
        if (serviceDetails.getScopeProvider() != null) {
            if (!serviceDetails.hasProxyInstance()) {
                ProxyUtils.createProxyInstance(serviceDetails);
            }
        } else {
            if (!alreadyProvided) {
                ObjectInstantiationUtils.createInstance(
                        serviceDetails,
                        enqueuedServiceDetails.getConstructorInstances(),
                        enqueuedServiceDetails.getFieldInstances()
                );
            }

            if (serviceDetails.getScopeType() == ScopeType.PROXY && !serviceDetails.hasProxyInstance()) {
                ProxyUtils.createProxyInstance(serviceDetails);
            }
        }

        this.registerBeans(serviceDetails);
    }

    private void registerBeans(ServiceDetails serviceDetails) {
        if (serviceDetails.getBeans() == null) {
            return;
        }

        for (ServiceBeanDetails beanDetails : serviceDetails.getBeans()) {
            if (beanDetails.getScopeProvider() != null) {
                if (!beanDetails.hasProxyInstance()) {
                    ProxyUtils.createBeanProxyInstance(beanDetails);
                }
                continue;
            }

            if (beanDetails.getActualInstance() == null) {
                ObjectInstantiationUtils.createBeanInstance(beanDetails);
            }
            if (beanDetails.getScopeType() == ScopeType.PROXY && !beanDetails.hasProxyInstance()) {
                ProxyUtils.createBeanProxyInstance(beanDetails);
            }
        }
    }

    private void registerResolvedDependencies(EnqueuedServiceDetails enqueuedServiceDetails) {
        final ServiceDetails serviceDetails = enqueuedServiceDetails.getServiceDetails();
        serviceDetails.setResolvedConstructorParams(enqueuedServiceDetails.getConstructorParams());
        serviceDetails.setResolvedFields(enqueuedServiceDetails.getFieldDependencies());
    }
}
