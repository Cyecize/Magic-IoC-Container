package com.cyecize.ioc.services;

import com.cyecize.ioc.annotations.Nullable;
import com.cyecize.ioc.annotations.Qualifier;
import com.cyecize.ioc.config.configurations.InstantiationConfiguration;
import com.cyecize.ioc.exceptions.CircularDependencyException;
import com.cyecize.ioc.exceptions.ServiceInstantiationException;
import com.cyecize.ioc.handlers.DependencyResolver;
import com.cyecize.ioc.models.DependencyParam;
import com.cyecize.ioc.models.DependencyParamCollection;
import com.cyecize.ioc.models.EnqueuedServiceDetails;
import com.cyecize.ioc.models.MethodAspectHandlerDto;
import com.cyecize.ioc.models.ResolvedServiceDto;
import com.cyecize.ioc.models.ServiceBeanDetails;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.utils.AliasFinder;
import com.cyecize.ioc.utils.DependencyParamUtils;

import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class DependencyResolveServiceImpl implements DependencyResolveService {
    private final InstantiationConfiguration configuration;
    private final ServiceDetails selfContainerService;

    public DependencyResolveServiceImpl(InstantiationConfiguration configuration) {
        this(configuration, null);
    }

    public DependencyResolveServiceImpl(InstantiationConfiguration configuration, ServiceDetails selfContainerService) {
        this.configuration = configuration;
        this.selfContainerService = selfContainerService;
    }

    @Override
    public List<EnqueuedServiceDetails> resolveDependencies(Collection<ServiceDetails> serviceDetails) {
        final List<EnqueuedServiceDetails> resolvedDependencies = new ArrayList<>();
        final Set<ServiceDetails> visited = new HashSet<>();

        final List<ServiceDetails> allAvailableServices = new ArrayList<>(serviceDetails);
        allAvailableServices.addAll(this.configuration.getProvidedServices());

        for (ServiceDetails service : allAvailableServices) {
            this.resolveDependency(service, resolvedDependencies, visited, allAvailableServices, new LinkedList<>());
        }

        return resolvedDependencies;
    }

    private void resolveDependency(ServiceDetails service,
                                   List<EnqueuedServiceDetails> resolvedDependencies,
                                   Set<ServiceDetails> visited,
                                   List<ServiceDetails> allAvailableServices,
                                   LinkedList<ServiceDetails> serviceTrace) {
        this.checkForCyclicDependency(service, serviceTrace);
        if (visited.contains(service)) {
            return;
        }

        final EnqueuedServiceDetails enqueuedServiceDetails = new EnqueuedServiceDetails(service);

        serviceTrace.addFirst(service);
        final Set<MethodAspectHandlerDto> aspects = service.getMethodAspectHandlers()
                .values().stream()
                .flatMap(Collection::stream)
                .collect(Collectors.toSet());

        for (MethodAspectHandlerDto aspect : aspects) {
            this.resolveDependency(aspect.getServiceDetails(), resolvedDependencies, visited, allAvailableServices, serviceTrace);
        }

        final List<DependencyParam> dependencyParams = new ArrayList<>();
        dependencyParams.addAll(enqueuedServiceDetails.getConstructorParams());
        dependencyParams.addAll(enqueuedServiceDetails.getFieldDependencies());

        for (DependencyParam dependencyParam : dependencyParams) {
            final List<ServiceDetails> servicesToResolve;
            try {
                servicesToResolve = this.resolveParameter(dependencyParam, allAvailableServices);
            } catch (Exception ex) {
                throw new ServiceInstantiationException(String.format(
                        "Error while resolving dependencies for service '%s'.", service.getServiceType()
                ), ex);
            }

            for (ServiceDetails serviceToResolve : servicesToResolve) {
                this.resolveDependency(serviceToResolve, resolvedDependencies, visited, allAvailableServices, serviceTrace);
            }
        }

        // Also resolve parameters on any @Bean methods declared by this service
        if (service.getBeans() != null) {
            for (ServiceBeanDetails bean : service.getBeans()) {
                final LinkedList<DependencyParam> beanParams = new LinkedList<>();
                for (Parameter p : bean.getOriginMethod().getParameters()) {
                    final DependencyParam dp = EnqueuedServiceDetails.createDependencyParam(
                            p.getType(),
                            EnqueuedServiceDetails.getInstanceName(p.getDeclaredAnnotations()),
                            p.getDeclaredAnnotations(),
                            p.getParameterizedType()
                    );
                    beanParams.add(dp);
                    final List<ServiceDetails> depServices;
                    try {
                        depServices = this.resolveParameter(dp, allAvailableServices);
                    } catch (Exception ex) {
                        throw new ServiceInstantiationException(String.format(
                                "Error while resolving @Bean method '%s.%s' dependencies.",
                                service.getServiceType().getName(),
                                bean.getOriginMethod().getName()
                        ), ex);
                    }
                    for (ServiceDetails depService : depServices) {
                        if (!depService.equals(service)) {
                            this.resolveDependency(depService, resolvedDependencies, visited, allAvailableServices, serviceTrace);
                        }
                    }
                }
                bean.setResolvedBeanParams(beanParams);
            }
        }

        serviceTrace.removeFirst();
        visited.add(service);
        resolvedDependencies.add(enqueuedServiceDetails);
    }

    private List<ServiceDetails> resolveParameter(DependencyParam dependencyParam,
                                                  List<ServiceDetails> allAvailableServices) {
        final Class<?> dependencyType = dependencyParam.getDependencyType();

        if (AliasFinder.isAnnotationPresent(dependencyParam.getAnnotations(), Nullable.class)) {
            dependencyParam.setRequired(false);
        }

        if (dependencyParam.getInstanceName() != null) {
            final ResolvedServiceDto resolvedNamedService = DependencyParamUtils.getNamedInstanceService(
                    dependencyType,
                    dependencyParam.getInstanceName(),
                    allAvailableServices
            );

            if (resolvedNamedService != null) {
                dependencyParam.setServiceDetails(resolvedNamedService.getActualService());
                return List.of(resolvedNamedService.getProducerService());
            }

            if (dependencyParam.isRequired()) {
                throw new ServiceInstantiationException(String.format(
                        "Could not create instance of '%s'. Qualifier '%s' was not found.",
                        dependencyType,
                        dependencyParam.getInstanceName()
                ));
            }
            // @Nullable with explicit missing @Qualifier -> intentionally null / empty collection (do not fall through!)
            return List.of();
        }

        if (this.selfContainerService != null
                && dependencyParam.getInstanceName() == null
                && dependencyType.isAssignableFrom(DependencyContainer.class)
                && dependencyType != Object.class) {
            dependencyParam.setServiceDetails(this.selfContainerService);
            return List.of();
        }

        final List<ServiceDetails> resolvedServices;
        if (dependencyParam instanceof DependencyParamCollection collectionParam) {
            resolvedServices = this.loadCompatibleServiceDetails(collectionParam, allAvailableServices);
            if (!resolvedServices.isEmpty()) {
                return resolvedServices;
            }
            // Allow custom DependencyResolver for collection types; otherwise inject empty collection cleanly!
            final DependencyResolver resolver = this.getDependencyResolver(dependencyParam);
            if (resolver != null) {
                dependencyParam.setInstance(resolver.resolve(dependencyParam));
                dependencyParam.setDependencyResolver(resolver);
            }
            return List.of();
        } else {
            resolvedServices = this.loadCompatibleServiceDetails(dependencyParam, allAvailableServices);
        }

        if (!resolvedServices.isEmpty()) {
            return resolvedServices;
        }

        final DependencyResolver dependencyResolver = this.getDependencyResolver(dependencyParam);
        if (dependencyResolver != null) {
            dependencyParam.setInstance(dependencyResolver.resolve(dependencyParam));
            dependencyParam.setDependencyResolver(dependencyResolver);
            return List.of();
        }

        if (dependencyParam.isRequired()) {
            throw new ServiceInstantiationException(
                    String.format("Could not create instance of '%s'. Parameter '%s' implementation was not found",
                            dependencyType,
                            dependencyType.getName()
                    )
            );
        }

        return List.of();
    }

    private List<ServiceDetails> loadCompatibleServiceDetails(DependencyParam dependencyParam,
                                                              List<ServiceDetails> allAvailableServices) {
        final List<ResolvedServiceDto> compatibleServices = DependencyParamUtils.findAllCompatibleServices(
                dependencyParam, allAvailableServices
        );

        if (compatibleServices.size() > 1) {
            final List<ResolvedServiceDto> primaries = compatibleServices.stream()
                    .filter(dto -> dto.getActualService().isPrimary())
                    .collect(Collectors.toList());
            if (primaries.size() == 1) {
                dependencyParam.setServiceDetails(primaries.get(0).getActualService());
                return List.of(primaries.get(0).getProducerService());
            }

            throw new ServiceInstantiationException(String.format(
                    "Could not create instance of '%s'. "
                            + "There are more than one compatible services: (%s). "
                            + "Please consider using '%s' or @Primary annotation.",
                    dependencyParam.getDependencyType(),
                    compatibleServices.stream().map(ResolvedServiceDto::getActualService).collect(Collectors.toList()),
                    Qualifier.class.getName()
            ));
        }

        if (compatibleServices.isEmpty()) {
            return List.of();
        }

        dependencyParam.setServiceDetails(compatibleServices.get(0).getActualService());
        return List.of(compatibleServices.get(0).getProducerService());
    }

    private List<ServiceDetails> loadCompatibleServiceDetails(DependencyParamCollection dependencyParam,
                                                              List<ServiceDetails> allAvailableServices) {
        final List<ResolvedServiceDto> compatibleServices = DependencyParamUtils.findAllCompatibleServices(
                dependencyParam, allAvailableServices
        );

        dependencyParam.setServiceDetails(compatibleServices.stream()
                .map(ResolvedServiceDto::getActualService)
                .collect(Collectors.toList())
        );

        return compatibleServices.stream()
                .map(ResolvedServiceDto::getProducerService)
                .distinct()
                .collect(Collectors.toList());
    }

    private DependencyResolver getDependencyResolver(DependencyParam dependencyParam) {
        return this.configuration.getDependencyResolvers().stream()
                .filter(dr -> dr.canResolve(dependencyParam))
                .findFirst().orElse(null);
    }

    private void checkForCyclicDependency(ServiceDetails service, LinkedList<ServiceDetails> serviceTrace) {
        if (serviceTrace.isEmpty() || !serviceTrace.contains(service)) {
            return;
        }

        char arrowDown = '\u2193';
        char arrowUp = '\u2191';

        final StringBuilder sb = new StringBuilder();
        sb.append("Circular dependency found!");
        sb.append(String.format("\n%s<----%s", arrowDown, arrowUp));
        sb.append(String.format("\n%s     %s %s", arrowDown, arrowUp, service.getServiceType()));

        for (ServiceDetails trace : serviceTrace) {
            if (service.equals(trace)) {
                break;
            }
            sb.append(String.format("\n%s     %s %s", arrowDown, arrowUp, trace.getServiceType()));
        }

        sb.append(String.format("\n%s---->%s", arrowDown, arrowUp));

        throw new CircularDependencyException(sb.toString());
    }
}
