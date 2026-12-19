package com.cyecize.ioc.utils;

import com.cyecize.ioc.models.InvocationHandlerImpl;
import com.cyecize.ioc.models.MethodInvocationHandlerImpl;
import com.cyecize.ioc.models.ServiceBeanDetails;
import com.cyecize.ioc.models.ServiceDetails;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.dynamic.loading.ClassLoadingStrategy;
import net.bytebuddy.implementation.MethodDelegation;
import net.bytebuddy.matcher.ElementMatchers;
import org.objenesis.Objenesis;
import org.objenesis.ObjenesisStd;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;

public class ProxyUtils {

    private static final Objenesis OBJENESIS = new ObjenesisStd(true);

    public static void createProxyInstance(ServiceDetails serviceDetails, Object[] constructorParams) {
        createProxyInstance(serviceDetails);
    }

    public static void createProxyInstance(ServiceDetails serviceDetails) {
        final Class<?> serviceType = serviceDetails.getServiceType();
        if (serviceType.isInterface()) {
            final Object proxyInstance = Proxy.newProxyInstance(
                    resolveClassLoader(serviceType),
                    new Class<?>[]{serviceType},
                    new InvocationHandlerImpl(serviceDetails)
            );
            serviceDetails.setProxyInstance(proxyInstance);
            return;
        }

        if (Modifier.isFinal(serviceType.getModifiers())) {
            throw new IllegalArgumentException(String.format(
                    "Cannot create proxy for final class '%s'. Make the class non-final or proxy via an interface.",
                    serviceType.getName()
            ));
        }

        final Object proxyInstance = createSubclassProxy(serviceType, new MethodInvocationHandlerImpl(serviceDetails));
        serviceDetails.setProxyInstance(proxyInstance);
    }

    public static void createBeanProxyInstance(ServiceBeanDetails serviceDetails) {
        final Class<?> beanType = serviceDetails.getServiceType();
        if (beanType.isInterface()) {
            final Object proxyInstance = Proxy.newProxyInstance(
                    resolveClassLoader(beanType),
                    new Class<?>[]{beanType},
                    new InvocationHandlerImpl(serviceDetails)
            );
            serviceDetails.setProxyInstance(proxyInstance);
            return;
        }

        if (Modifier.isFinal(beanType.getModifiers())) {
            return;
        }

        final Object proxyInstance = createSubclassProxy(beanType, new MethodInvocationHandlerImpl(serviceDetails));
        serviceDetails.setProxyInstance(proxyInstance);
    }

    private static Object createSubclassProxy(Class<?> targetType, MethodInvocationHandlerImpl interceptor) {
        final ClassLoader classLoader = resolveClassLoader(targetType);
        final ClassLoadingStrategy<ClassLoader> strategy = resolveLoadingStrategy(targetType);

        final Class<?> proxyClass = new ByteBuddy()
                .subclass(targetType)
                .method(ElementMatchers.any()
                        .and(ElementMatchers.not(ElementMatchers.isDeclaredBy(Object.class)
                                .and(ElementMatchers.named("finalize")))))
                .intercept(MethodDelegation.to(interceptor))
                .make()
                .load(classLoader, strategy)
                .getLoaded();

        // Objenesis allocates the proxy shell without executing targetType's real constructor a second time!
        return OBJENESIS.newInstance(proxyClass);
    }

    private static ClassLoader resolveClassLoader(Class<?> targetType) {
        if (targetType.getClassLoader() != null) {
            return targetType.getClassLoader();
        }
        return Thread.currentThread().getContextClassLoader();
    }

    private static ClassLoadingStrategy<ClassLoader> resolveLoadingStrategy(Class<?> targetType) {
        try {
            final MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(targetType, MethodHandles.lookup());
            return ClassLoadingStrategy.UsingLookup.of(lookup);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return ClassLoadingStrategy.Default.WRAPPER;
        }
    }
}
