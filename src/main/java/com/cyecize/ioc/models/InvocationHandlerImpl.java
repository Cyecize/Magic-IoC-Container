package com.cyecize.ioc.models;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;

public class InvocationHandlerImpl implements InvocationHandler {

    private final MethodInvocationHandlerImpl delegate;

    public InvocationHandlerImpl(ServiceDetails serviceDetails) {
        this.delegate = new MethodInvocationHandlerImpl(serviceDetails);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        return this.delegate.invoke(method, args == null ? new Object[0] : args);
    }
}
