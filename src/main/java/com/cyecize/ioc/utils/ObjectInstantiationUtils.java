package com.cyecize.ioc.utils;

import com.cyecize.ioc.annotations.Autowired;
import com.cyecize.ioc.exceptions.BeanInstantiationException;
import com.cyecize.ioc.exceptions.PostConstructException;
import com.cyecize.ioc.exceptions.PreDestroyExecutionException;
import com.cyecize.ioc.exceptions.ServiceInstantiationException;
import com.cyecize.ioc.models.DependencyParam;
import com.cyecize.ioc.models.ServiceBeanDetails;
import com.cyecize.ioc.models.ServiceDetails;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

public class ObjectInstantiationUtils {
    private static final String INVALID_PARAMETERS_COUNT_MSG = "Invalid parameters count for '%s'.";

    public static void createInstance(ServiceDetails serviceDetails) {
        serviceDetails.setInstance(createNewInstance(serviceDetails));
    }

    public static void createInstance(ServiceDetails serviceDetails,
                                      Object[] constructorParams,
                                      Object[] autowiredFieldInstances) {
        serviceDetails.setInstance(createNewInstance(serviceDetails, constructorParams, autowiredFieldInstances));
    }

    public static Object createNewInstance(ServiceDetails serviceDetails) {
        final List<DependencyParam> ctorDeps = serviceDetails.getResolvedConstructorParams();
        final Object[] constructorParams = ctorDeps == null ? new Object[0] : ctorDeps.stream()
                .map(DependencyParam::getInstance)
                .toArray(Object[]::new);

        final List<DependencyParam> fieldDeps = serviceDetails.getResolvedFields();
        final Object[] fieldParams = fieldDeps == null ? new Object[0] : fieldDeps.stream()
                .map(DependencyParam::getInstance)
                .toArray(Object[]::new);

        return createNewInstance(serviceDetails, constructorParams, fieldParams);
    }

    /**
     * Creates a fresh instance for a service without mutating serviceDetails.instance.
     * Injects @Autowired fields and invokes @PostConstruct.
     */
    public static Object createNewInstance(ServiceDetails serviceDetails,
                                           Object[] constructorParams,
                                           Object[] autowiredFieldInstances) throws ServiceInstantiationException {
        if (serviceDetails.getInstanceFactory() != null) {
            final Object created = serviceDetails.getInstanceFactory().get();
            if (autowiredFieldInstances != null && autowiredFieldInstances.length > 0) {
                try {
                    setAutowiredFieldInstances(serviceDetails, autowiredFieldInstances, created);
                } catch (IllegalAccessException e) {
                    throw new ServiceInstantiationException(e.getMessage(), e);
                }
            }
            invokePostConstruct(serviceDetails, created);
            return created;
        }

        final Constructor<?> targetConstructor = serviceDetails.getTargetConstructor();
        if (targetConstructor == null) {
            throw new ServiceInstantiationException(String.format(
                    "No target constructor available for service '%s'.",
                    serviceDetails.getServiceType().getName()
            ));
        }

        if (constructorParams.length != targetConstructor.getParameterCount()) {
            throw new ServiceInstantiationException(String.format(
                    INVALID_PARAMETERS_COUNT_MSG,
                    serviceDetails.getServiceType().getName()
            ));
        }

        try {
            final Object instance = targetConstructor.newInstance(constructorParams);
            setAutowiredFieldInstances(serviceDetails, autowiredFieldInstances, instance);
            invokePostConstruct(serviceDetails, instance);
            return instance;
        } catch (IllegalAccessException | InvocationTargetException | InstantiationException e) {
            throw new ServiceInstantiationException(e.getMessage(), e);
        }
    }

    private static void setAutowiredFieldInstances(ServiceDetails serviceDetails,
                                                   Object[] autowiredFieldInstances,
                                                   Object instance) throws IllegalAccessException {
        final Field[] autowireAnnotatedFields = serviceDetails.getAutowireAnnotatedFields();
        if (autowireAnnotatedFields == null) {
            return;
        }

        for (int i = 0; i < autowireAnnotatedFields.length; i++) {
            autowireAnnotatedFields[i].set(instance, autowiredFieldInstances[i]);
        }
    }

    private static void invokePostConstruct(ServiceDetails serviceDetails,
                                            Object instance) throws PostConstructException {
        if (serviceDetails.getPostConstructMethod() == null) {
            return;
        }

        try {
            serviceDetails.getPostConstructMethod().invoke(instance);
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new PostConstructException(e.getMessage(), e);
        }
    }

    public static void createBeanInstance(ServiceBeanDetails serviceBeanDetails) throws BeanInstantiationException {
        serviceBeanDetails.setInstance(createNewInstance(serviceBeanDetails));
    }

    public static Object createNewInstance(ServiceBeanDetails serviceBeanDetails) {
        final Method originMethod = serviceBeanDetails.getOriginMethod();
        final Object rootInstance = serviceBeanDetails.getRootService().getActualInstance();

        final List<DependencyParam> beanParams = serviceBeanDetails.getResolvedBeanParams();
        final Object[] args = beanParams == null ? new Object[0] : beanParams.stream()
                .map(DependencyParam::getInstance)
                .toArray(Object[]::new);

        try {
            return originMethod.invoke(rootInstance, args);
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new BeanInstantiationException(e.getMessage(), e);
        }
    }

    public static void destroyInstance(ServiceDetails serviceDetails) throws PreDestroyExecutionException {
        final Object actualInstance;
        synchronized (serviceDetails) {
            actualInstance = serviceDetails.getActualInstance();
            serviceDetails.setInstance(null);
        }
        invokePreDestroy(serviceDetails, actualInstance);
    }

    public static void invokePreDestroy(ServiceDetails serviceDetails, Object instanceToDestroy)
            throws PreDestroyExecutionException {
        if (serviceDetails.getPreDestroyMethod() != null && instanceToDestroy != null) {
            try {
                serviceDetails.getPreDestroyMethod().invoke(instanceToDestroy);
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw new PreDestroyExecutionException(e.getMessage(), e);
            }
        }
    }
}
