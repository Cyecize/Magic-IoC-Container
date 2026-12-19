package com.cyecize.ioc.models;

import com.cyecize.ioc.utils.CollectionUtils;
import com.cyecize.ioc.utils.GenericsUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.ParameterizedType;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

public class DependencyParamCollection extends DependencyParam {
    private final Class<?> collectionType;

    private List<ServiceDetails> collectionServiceDetails = Collections.emptyList();

    public DependencyParamCollection(ParameterizedType parameterizedType,
                                     Class<?> dependencyType,
                                     String instanceName,
                                     Annotation[] annotations) {
        super(parameterizedType != null ? GenericsUtils.getRawType(parameterizedType) : Object.class,
                instanceName, annotations);
        this.collectionType = dependencyType;
    }

    public List<ServiceDetails> getCollectionServiceDetails() {
        return this.collectionServiceDetails;
    }

    public void setServiceDetails(List<ServiceDetails> serviceDetails) {
        this.collectionServiceDetails = serviceDetails != null ? serviceDetails : Collections.emptyList();
    }

    @Override
    public void setServiceDetails(ServiceDetails serviceDetails) {
        super.setServiceDetails(serviceDetails);
        this.collectionServiceDetails = serviceDetails != null ? List.of(serviceDetails) : Collections.emptyList();
    }

    @Override
    public Object getInstance() {
        if (super.getDependencyResolver() != null) {
            return super.getInstance();
        }

        final Collection<Object> collection = CollectionUtils.createInstanceOfCollection(this.collectionType);
        collection.addAll(this.collectionServiceDetails.stream()
                .sorted(Comparator.comparingInt(ServiceDetails::getOrder))
                .map(ServiceDetails::getInstance)
                .collect(Collectors.toList()));

        return collection;
    }
}
