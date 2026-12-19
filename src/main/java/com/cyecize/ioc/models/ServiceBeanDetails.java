package com.cyecize.ioc.models;

import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.handlers.ScopeProvider;
import com.cyecize.ioc.utils.ObjectInstantiationUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.Objects;

/**
 * Descendant of {@link ServiceDetails} representing a {@code @Bean}-annotated factory method.
 */
public class ServiceBeanDetails extends ServiceDetails {

    private final Method originMethod;

    private final ServiceDetails rootService;

    private LinkedList<DependencyParam> resolvedBeanParams = new LinkedList<>();

    public ServiceBeanDetails(Class<?> beanType, Method originMethod,
                              ServiceDetails rootService, Annotation annotation,
                              ScopeType scopeType,
                              String instanceName) {
        super.setServiceType(beanType);
        super.setBeans(new ArrayList<>(0));
        this.originMethod = originMethod;
        this.rootService = rootService;
        super.setAnnotation(annotation);
        super.setScopeType(scopeType);
        super.setInstanceName(instanceName);
    }

    public Method getOriginMethod() {
        return this.originMethod;
    }

    public ServiceDetails getRootService() {
        return this.rootService;
    }

    public LinkedList<DependencyParam> getResolvedBeanParams() {
        return this.resolvedBeanParams;
    }

    public void setResolvedBeanParams(LinkedList<DependencyParam> resolvedBeanParams) {
        this.resolvedBeanParams = resolvedBeanParams != null ? resolvedBeanParams : new LinkedList<>();
    }

    @Override
    public Object resolveTargetInstance() {
        final ScopeProvider provider = super.getScopeProvider();
        if (provider != null) {
            return provider.get(this, () -> ObjectInstantiationUtils.createNewInstance(this));
        }
        return super.getActualInstance();
    }

    @Override
    public Object getInstance() {
        if (super.getScopeProvider() != null) {
            if (super.getProxyInstance() != null) {
                return super.getProxyInstance();
            }
            return this.resolveTargetInstance();
        }

        if (super.getScopeType() == ScopeType.PROTOTYPE) {
            if (super.instanceRequested.compareAndSet(false, true)) {
                final Object initial = super.getActualInstance();
                super.setInstance(null);
                if (initial == null) {
                    super.instanceRequested.set(false);
                    return null;
                }
                return initial;
            }

            return ObjectInstantiationUtils.createNewInstance(this);
        }

        return super.getInstance();
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.getServiceType(), this.originMethod, super.getInstanceName());
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ServiceBeanDetails otherBean)) {
            return false;
        }
        return Objects.equals(this.originMethod, otherBean.originMethod)
                && Objects.equals(this.rootService, otherBean.rootService)
                && super.equals(otherBean);
    }
}
