package com.cyecize.ioc.services;

import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.exceptions.AlreadyInitializedException;
import com.cyecize.ioc.models.ServiceBeanDetails;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.utils.DependencyParamUtils;
import com.cyecize.ioc.utils.ObjectInstantiationUtils;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Container for all services and beans.
 */
public class DependencyContainerInternal implements DependencyContainer {

    private static final String ALREADY_INITIALIZED_MSG = "Dependency container already initialized.";

    private static final String SERVICE_NOT_FOUND_FORMAT = "Service \"%s\" was not found.";

    private volatile boolean isInit;

    private Collection<Class<?>> allLocatedClasses;

    private Collection<ServiceDetails> servicesAndBeans;

    public DependencyContainerInternal() {
        this.isInit = false;
    }

    protected void init(Collection<Class<?>> locatedClasses,
                        Collection<ServiceDetails> servicesAndBeans) throws AlreadyInitializedException {
        if (this.isInit) {
            throw new AlreadyInitializedException(ALREADY_INITIALIZED_MSG);
        }

        this.allLocatedClasses = Collections.unmodifiableCollection(new ArrayList<>(locatedClasses));
        this.servicesAndBeans = Collections.unmodifiableCollection(new ArrayList<>(servicesAndBeans));
        this.isInit = true;
    }

    @Override
    public void reload(ServiceDetails serviceDetails) {
        final Object newInstance = this.createFreshInstance(serviceDetails);
        final Object oldInstance;
        synchronized (serviceDetails) {
            oldInstance = serviceDetails.getActualInstance();
            serviceDetails.setInstance(newInstance);
        }
        if (oldInstance != null && oldInstance != newInstance) {
            ObjectInstantiationUtils.invokePreDestroy(serviceDetails, oldInstance);
        }
    }

    @Override
    public void reload(Class<?> serviceType) {
        final ServiceDetails serviceDetails = this.findServiceDetails(serviceType, null);
        if (serviceDetails == null) {
            throw new IllegalArgumentException(String.format(SERVICE_NOT_FOUND_FORMAT, serviceType));
        }

        this.reload(serviceDetails);
    }

    @Override
    public void update(Object service) {
        this.update(service.getClass(), service);
    }

    @Override
    public void update(Class<?> serviceType, Object serviceInstance) {
        this.update(serviceType, serviceInstance, true);
    }

    @Override
    public void update(Class<?> serviceType, Object serviceInstance, boolean destroyOldInstance) {
        final ServiceDetails serviceDetails = this.findServiceDetails(serviceType, null);
        if (serviceDetails == null) {
            throw new IllegalArgumentException(String.format(SERVICE_NOT_FOUND_FORMAT, serviceType.getName()));
        }

        final Object oldInstance;
        synchronized (serviceDetails) {
            oldInstance = serviceDetails.getActualInstance();
            serviceDetails.setInstance(serviceInstance);
        }

        if (destroyOldInstance && oldInstance != null && oldInstance != serviceInstance) {
            ObjectInstantiationUtils.invokePreDestroy(serviceDetails, oldInstance);
        }
    }

    @Override
    public <T> T getService(Class<T> serviceType) {
        return this.getService(serviceType, null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getService(Class<?> serviceType, String instanceName) {
        final ServiceDetails serviceDetails = this.getServiceDetails(serviceType, instanceName);

        if (serviceDetails != null) {
            return (T) serviceDetails.getInstance();
        }

        if (serviceType.isAssignableFrom(this.getClass())) {
            return (T) this;
        }

        return null;
    }

    @Override
    public <T> T getNewInstance(Class<?> serviceType) {
        return this.getNewInstance(serviceType, null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getNewInstance(Class<?> serviceType, String instanceName) {
        final ServiceDetails serviceDetails = this.findServiceDetails(serviceType, instanceName);

        if (serviceDetails == null) {
            throw new IllegalArgumentException(String.format(SERVICE_NOT_FOUND_FORMAT, serviceType.getName()));
        }

        return (T) this.createFreshInstance(serviceDetails);
    }

    private Object createFreshInstance(ServiceDetails serviceDetails) {
        if (serviceDetails instanceof ServiceBeanDetails serviceBeanDetails) {
            return ObjectInstantiationUtils.createNewInstance(serviceBeanDetails);
        }
        return ObjectInstantiationUtils.createNewInstance(serviceDetails);
    }

    @Override
    public ServiceDetails getServiceDetails(Class<?> serviceType) {
        return this.getServiceDetails(serviceType, null);
    }

    @Override
    public ServiceDetails getServiceDetails(Class<?> serviceType, String instanceName) {
        return this.findServiceDetails(serviceType, instanceName);
    }

    private ServiceDetails findServiceDetails(Class<?> serviceType, String instanceName) {
        ServiceDetails fallback = null;
        for (ServiceDetails sd : this.servicesAndBeans) {
            if (DependencyParamUtils.isServiceCompatible(sd, serviceType, instanceName)) {
                if (sd.isPrimary()) {
                    return sd;
                }
                if (fallback == null) {
                    fallback = sd;
                }
            }
        }
        return fallback;
    }

    @Override
    public Collection<Class<?>> getAllScannedClasses() {
        return this.allLocatedClasses;
    }

    @Override
    public Collection<ServiceDetails> getImplementations(Class<?> serviceType) {
        return this.servicesAndBeans.stream()
                .filter(sd -> serviceType.isAssignableFrom(sd.getServiceType()))
                .collect(Collectors.toUnmodifiableList());
    }

    @Override
    public Collection<ServiceDetails> getServicesByAnnotation(Class<? extends Annotation> annotationType) {
        return this.servicesAndBeans.stream()
                .filter(sd -> sd.getAnnotation() != null && sd.getAnnotation().annotationType() == annotationType)
                .collect(Collectors.toUnmodifiableList());
    }

    @Override
    public Collection<ServiceDetails> getAllServices() {
        return this.servicesAndBeans;
    }

    @Override
    public void close() {
        if (this.servicesAndBeans == null) {
            return;
        }
        final List<ServiceDetails> reversed = new ArrayList<>(this.servicesAndBeans);
        Collections.reverse(reversed);
        for (ServiceDetails serviceDetails : reversed) {
            if (serviceDetails.getScopeType() != ScopeType.PROTOTYPE && serviceDetails.getActualInstance() != null) {
                try {
                    ObjectInstantiationUtils.destroyInstance(serviceDetails);
                } catch (Exception ignored) {
                    // Continue destroying remaining services during shutdown
                }
            }
        }
    }
}
