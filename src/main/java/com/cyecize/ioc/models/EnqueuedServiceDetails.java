package com.cyecize.ioc.models;

import com.cyecize.ioc.annotations.Autowired;
import com.cyecize.ioc.annotations.Qualifier;
import com.cyecize.ioc.utils.AliasFinder;
import com.cyecize.ioc.utils.AnnotationUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.LinkedList;

/**
 * Holds a service and its unresolved/resolved constructor, field, or bean method dependencies.
 */
public class EnqueuedServiceDetails {

    private final ServiceDetails serviceDetails;

    private final LinkedList<DependencyParam> constructorParams;

    private Object[] constructorInstances;

    private final LinkedList<DependencyParam> fieldDependencies;

    private Object[] fieldInstances;

    public EnqueuedServiceDetails(ServiceDetails serviceDetails) {
        this.serviceDetails = serviceDetails;
        this.constructorParams = new LinkedList<>();
        this.fieldDependencies = new LinkedList<>();
        this.fillConstructorParams();
        this.fillFieldDependencyTypes();
    }

    public ServiceDetails getServiceDetails() {
        return this.serviceDetails;
    }

    public LinkedList<DependencyParam> getConstructorParams() {
        return this.constructorParams;
    }

    public Object[] getConstructorInstances() {
        if (this.constructorInstances == null) {
            this.constructorInstances = this.constructorParams.stream()
                    .map(DependencyParam::getInstance)
                    .toArray(Object[]::new);
        }

        return this.constructorInstances;
    }

    public LinkedList<DependencyParam> getFieldDependencies() {
        return this.fieldDependencies;
    }

    public Object[] getFieldInstances() {
        if (this.fieldInstances == null) {
            this.fieldInstances = this.fieldDependencies.stream()
                    .map(DependencyParam::getInstance)
                    .toArray(Object[]::new);
        }

        return this.fieldInstances;
    }

    private void fillConstructorParams() {
        if (this.serviceDetails.getTargetConstructor() == null) {
            return;
        }
        for (Parameter parameter : this.serviceDetails.getTargetConstructor().getParameters()) {
            this.constructorParams.add(createDependencyParam(
                    parameter.getType(),
                    getInstanceName(parameter.getDeclaredAnnotations()),
                    parameter.getDeclaredAnnotations(),
                    parameter.getParameterizedType()
            ));
        }
    }

    private void fillFieldDependencyTypes() {
        if (this.serviceDetails.getAutowireAnnotatedFields() == null) {
            return;
        }
        for (Field autowireAnnotatedField : this.serviceDetails.getAutowireAnnotatedFields()) {
            this.fieldDependencies.add(createDependencyParam(
                    autowireAnnotatedField.getType(),
                    getInstanceName(autowireAnnotatedField.getDeclaredAnnotations()),
                    autowireAnnotatedField.getDeclaredAnnotations(),
                    autowireAnnotatedField.getGenericType()
            ));
        }
    }

    public static DependencyParam createDependencyParam(Class<?> type,
                                                        String instanceName,
                                                        Annotation[] annotations,
                                                        Type parameterizedType) {
        if (Collection.class.isAssignableFrom(type) && parameterizedType instanceof ParameterizedType pt) {
            return new DependencyParamCollection(pt, type, instanceName, annotations);
        }
        return new DependencyParam(type, instanceName, annotations);
    }

    public static String getInstanceName(Annotation[] annotations) {
        final Annotation annotation = AliasFinder.getAnnotation(annotations, Qualifier.class);

        if (annotation != null) {
            final Object val = AnnotationUtils.getAnnotationValue(annotation);
            return val != null ? val.toString() : null;
        }

        return null;
    }

    @Override
    public String toString() {
        return this.serviceDetails.getServiceType().getName();
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof EnqueuedServiceDetails otherEnqueued)) {
            return false;
        }

        return this.serviceDetails.equals(otherEnqueued.getServiceDetails());
    }

    @Override
    public int hashCode() {
        return this.serviceDetails.hashCode();
    }
}
