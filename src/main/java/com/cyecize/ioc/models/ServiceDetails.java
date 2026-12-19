package com.cyecize.ioc.models;

import com.cyecize.ioc.annotations.Autowired;
import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.handlers.ScopeProvider;
import com.cyecize.ioc.utils.ObjectInstantiationUtils;
import com.cyecize.ioc.utils.ProxyUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Metadata and instance holder for a managed service or bean.
 */
public class ServiceDetails {

    private static final String PROXY_ALREADY_CREATED_MSG = "Proxy instance already created.";

    private Class<?> serviceType;

    private Annotation annotation;

    private Constructor<?> targetConstructor;

    private String instanceName;

    private volatile Object instance;

    protected final AtomicBoolean instanceRequested = new AtomicBoolean(false);

    private volatile Object proxyInstance;

    private Method postConstructMethod;

    private Method preDestroyMethod;

    private ScopeType scopeType;

    private volatile ScopeProvider scopeProvider;

    private Collection<ServiceBeanDetails> beans = new ArrayList<>();

    private Field[] autowireAnnotatedFields = new Field[0];

    private LinkedList<DependencyParam> resolvedConstructorParams = new LinkedList<>();

    private LinkedList<DependencyParam> resolvedFields = new LinkedList<>();

    private final Map<Method, List<MethodAspectHandlerDto>> methodAspectHandlers = new HashMap<>();

    private boolean primary;

    private int order = Integer.MAX_VALUE;

    private Supplier<Object> instanceFactory;

    protected ServiceDetails() {
    }

    public ServiceDetails(Class<?> serviceType,
                          Annotation annotation, Constructor<?> targetConstructor,
                          String instanceName,
                          Method postConstructMethod, Method preDestroyMethod,
                          ScopeType scopeType,
                          Field[] autowireAnnotatedFields) {
        this();
        this.setServiceType(serviceType);
        this.setAnnotation(annotation);
        this.setTargetConstructor(targetConstructor);
        this.setInstanceName(instanceName);
        this.setPostConstructMethod(postConstructMethod);
        this.setPreDestroyMethod(preDestroyMethod);
        this.setScopeType(scopeType);
        this.setAutowireAnnotatedFields(autowireAnnotatedFields != null ? autowireAnnotatedFields : new Field[0]);
    }

    public Class<?> getServiceType() {
        return this.serviceType;
    }

    protected void setServiceType(Class<?> serviceType) {
        this.serviceType = serviceType;
    }

    public Annotation getAnnotation() {
        return this.annotation;
    }

    public void setAnnotation(Annotation annotation) {
        this.annotation = annotation;
    }

    public Constructor<?> getTargetConstructor() {
        return this.targetConstructor;
    }

    public void setTargetConstructor(Constructor<?> targetConstructor) {
        this.targetConstructor = targetConstructor;
    }

    public String getInstanceName() {
        return this.instanceName;
    }

    public void setInstanceName(String instanceName) {
        this.instanceName = instanceName;
    }

    public Object getActualInstance() {
        return this.instance;
    }

    /**
     * Resolves the backing target instance for proxy invocations.
     * Delegates to a registered {@link ScopeProvider} if present; otherwise returns {@link #instance}.
     */
    public Object resolveTargetInstance() {
        final ScopeProvider provider = this.scopeProvider;
        if (provider != null) {
            return provider.get(this, () -> ObjectInstantiationUtils.createNewInstance(this));
        }
        return this.instance;
    }

    public Object getInstance() {
        if (this.scopeProvider != null) {
            if (this.proxyInstance != null) {
                return this.proxyInstance;
            }
            return this.resolveTargetInstance();
        }

        if (this.getScopeType() == ScopeType.PROTOTYPE) {
            final Object target;
            if (this.instanceRequested.compareAndSet(false, true)) {
                target = this.instance;
                this.instance = null; // Release initial instance once handed off so it is never retained forever
                if (target == null) {
                    this.instanceRequested.set(false);
                    return null;
                }
            } else {
                target = ObjectInstantiationUtils.createNewInstance(this);
            }

            if (!this.methodAspectHandlers.isEmpty()) {
                return createAspectWrappedPrototype(target);
            }
            return target;
        }

        if (this.proxyInstance != null) {
            return this.proxyInstance;
        }

        return this.instance;
    }

    private Object createAspectWrappedPrototype(Object targetInstance) {
        final ServiceDetails wrapper = new ServiceDetails();
        wrapper.setServiceType(this.serviceType);
        wrapper.setInstance(targetInstance);
        wrapper.setMethodAspectHandlers(this.methodAspectHandlers);
        ProxyUtils.createProxyInstance(wrapper);
        return wrapper.getProxyInstance();
    }

    public void setInstance(Object instance) {
        this.instance = instance;
    }

    public Object getProxyInstance() {
        return this.proxyInstance;
    }

    public void setProxyInstance(Object proxyInstance) {
        if (this.proxyInstance != null) {
            throw new IllegalArgumentException(PROXY_ALREADY_CREATED_MSG);
        }

        this.proxyInstance = proxyInstance;
    }

    public boolean hasProxyInstance() {
        return this.proxyInstance != null;
    }

    public Method getPostConstructMethod() {
        return this.postConstructMethod;
    }

    public void setPostConstructMethod(Method postConstructMethod) {
        this.postConstructMethod = postConstructMethod;
    }

    public Method getPreDestroyMethod() {
        return this.preDestroyMethod;
    }

    public void setPreDestroyMethod(Method preDestroyMethod) {
        this.preDestroyMethod = preDestroyMethod;
    }

    public ScopeType getScopeType() {
        return this.scopeType;
    }

    public void setScopeType(ScopeType scopeType) {
        this.scopeType = scopeType;
    }

    public ScopeProvider getScopeProvider() {
        return this.scopeProvider;
    }

    public void setScopeProvider(ScopeProvider scopeProvider) {
        this.scopeProvider = scopeProvider;
    }

    public Collection<ServiceBeanDetails> getBeans() {
        return this.beans;
    }

    public void setBeans(Collection<ServiceBeanDetails> beans) {
        this.beans = beans != null ? beans : new ArrayList<>();
    }

    public Field[] getAutowireAnnotatedFields() {
        return this.autowireAnnotatedFields;
    }

    public void setAutowireAnnotatedFields(Field[] autowireAnnotatedFields) {
        this.autowireAnnotatedFields = autowireAnnotatedFields != null ? autowireAnnotatedFields : new Field[0];
    }

    public LinkedList<DependencyParam> getResolvedConstructorParams() {
        return this.resolvedConstructorParams;
    }

    public void setResolvedConstructorParams(LinkedList<DependencyParam> resolvedConstructorParams) {
        this.resolvedConstructorParams = resolvedConstructorParams != null ? resolvedConstructorParams : new LinkedList<>();
    }

    public LinkedList<DependencyParam> getResolvedFields() {
        return this.resolvedFields;
    }

    public void setResolvedFields(LinkedList<DependencyParam> resolvedFields) {
        this.resolvedFields = resolvedFields != null ? resolvedFields : new LinkedList<>();
    }

    public Map<Method, List<MethodAspectHandlerDto>> getMethodAspectHandlers() {
        return this.methodAspectHandlers;
    }

    public void setMethodAspectHandlers(Map<Method, List<MethodAspectHandlerDto>> methodAspectHandlers) {
        this.methodAspectHandlers.putAll(methodAspectHandlers);
    }

    public boolean isPrimary() {
        return this.primary;
    }

    public void setPrimary(boolean primary) {
        this.primary = primary;
    }

    public int getOrder() {
        return this.order;
    }

    public void setOrder(int order) {
        this.order = order;
    }

    public Supplier<Object> getInstanceFactory() {
        return this.instanceFactory;
    }

    public void setInstanceFactory(Supplier<Object> instanceFactory) {
        this.instanceFactory = instanceFactory;
    }

    @Override
    public int hashCode() {
        if (this.serviceType == null) {
            return super.hashCode();
        }
        return Objects.hash(this.serviceType, this.instanceName);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ServiceDetails otherService)) {
            return false;
        }
        if (this.serviceType == null) {
            return false;
        }
        return Objects.equals(otherService.getInstanceName(), this.getInstanceName())
                && Objects.equals(otherService.getAnnotation(), this.getAnnotation())
                && Objects.equals(otherService.getServiceType(), this.getServiceType())
                && Objects.equals(otherService.getScopeType(), this.getScopeType());
    }

    @Override
    public String toString() {
        if (this.serviceType == null) {
            return super.toString();
        }
        return this.serviceType.getName();
    }
}
