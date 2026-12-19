package com.cyecize.ioc.models;

import com.cyecize.ioc.handlers.MethodInvocationChain;
import com.cyecize.ioc.handlers.ServiceMethodAspectHandler;
import net.bytebuddy.implementation.bind.annotation.AllArguments;
import net.bytebuddy.implementation.bind.annotation.Origin;
import net.bytebuddy.implementation.bind.annotation.RuntimeType;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class MethodInvocationHandlerImpl {

    private final ServiceDetails serviceDetails;

    public MethodInvocationHandlerImpl(ServiceDetails serviceDetails) {
        this.serviceDetails = serviceDetails;
    }

    @RuntimeType
    @SuppressWarnings("unchecked")
    public Object invoke(@Origin Method thisMethod, @AllArguments Object[] args) throws Throwable {
        final Object target = this.serviceDetails.resolveTargetInstance();
        final List<MethodAspectHandlerDto> aspectHandlers = this.findAspectHandlers(thisMethod);

        if (aspectHandlers == null || aspectHandlers.isEmpty()) {
            return invokeUnwrapped(thisMethod, target, args);
        }

        final AtomicReference<MethodInvocationChain> invocationChain = new AtomicReference<>(
                () -> invokeUnwrapped(thisMethod, target, args)
        );

        for (MethodAspectHandlerDto serviceAspectHandler : aspectHandlers) {
            final ServiceMethodAspectHandler<Annotation> aspectHandler = (ServiceMethodAspectHandler<Annotation>)
                    serviceAspectHandler.getServiceDetails().getInstance();

            final MethodInvocationChain next = invocationChain.get();
            final Annotation aspectAnnotation = findMethodAnnotation(thisMethod, target, serviceAspectHandler.getAnnotation());
            invocationChain.set(() -> aspectHandler.proceed(
                    aspectAnnotation,
                    thisMethod,
                    args,
                    next
            ));
        }

        return invocationChain.get().proceed();
    }

    private List<MethodAspectHandlerDto> findAspectHandlers(Method invokedMethod) {
        final List<MethodAspectHandlerDto> direct = this.serviceDetails.getMethodAspectHandlers().get(invokedMethod);
        if (direct != null) {
            return direct;
        }
        // Fallback for interface/overridden bridge methods matching by name + parameter types
        for (var entry : this.serviceDetails.getMethodAspectHandlers().entrySet()) {
            final Method candidate = entry.getKey();
            if (candidate.getName().equals(invokedMethod.getName())
                    && java.util.Arrays.equals(candidate.getParameterTypes(), invokedMethod.getParameterTypes())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Annotation findMethodAnnotation(Method invokedMethod, Object target, Class<? extends Annotation> annotationType) {
        Annotation ann = invokedMethod.getAnnotation(annotationType);
        if (ann != null || target == null) {
            return ann;
        }
        try {
            final Method implMethod = target.getClass().getMethod(invokedMethod.getName(), invokedMethod.getParameterTypes());
            return implMethod.getAnnotation(annotationType);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    static Object invokeUnwrapped(Method method, Object target, Object[] args) throws Exception {
        if (!method.canAccess(target)) {
            method.setAccessible(true);
        }
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            final Throwable targetEx = ex.getTargetException();
            if (targetEx instanceof Exception exception) {
                throw exception;
            }
            if (targetEx instanceof Error error) {
                throw error;
            }
            throw new RuntimeException(targetEx);
        }
    }
}
